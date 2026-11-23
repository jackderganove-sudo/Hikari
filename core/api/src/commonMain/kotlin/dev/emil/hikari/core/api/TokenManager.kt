package dev.emil.hikari.core.api

import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** In-memory signed-in state. Access token never leaves memory. */
data class AuthSession(
    val accountId: String,
    val profileId: String?,
    val country: String?,
    val accessToken: AccessToken,
    val refreshToken: RefreshToken,
    val client: ClientProfile,
    /** Changes on sign-in, profile switch and sign-out; stays the same across refreshes. */
    val generation: Long,
    internal val expiresAt: TimeMark,
    /** `validation_hints` claim of the access token, e.g. `Provide-Pin`. Not secret. */
    val validationHints: List<String> = emptyList(),
) {
    val isExpired: Boolean get() = expiresAt.hasPassedNow()

    /** The profile is PIN-protected and the PIN has not been provided for this token. */
    val needsProfilePin: Boolean get() = validationHints.any { it.equals("Provide-Pin", ignoreCase = true) }
}

/** Decodes the (unverified) JWT payload of an access token; null if it isn't a JWT. */
internal fun jwtClaims(token: AccessToken): kotlinx.serialization.json.JsonObject? {
    val payload = token.reveal().split('.').getOrNull(1) ?: return null
    return runCatching {
        val bytes = kotlin.io.encoding.Base64.UrlSafe
            .withPadding(kotlin.io.encoding.Base64.PaddingOption.ABSENT_OPTIONAL).decode(payload)
        HikariJson.parseToJsonElement(bytes.decodeToString()) as kotlinx.serialization.json.JsonObject
    }.getOrNull()
}

private fun validationHintsOf(token: AccessToken): List<String> =
    (jwtClaims(token)?.get("validation_hints") as? kotlinx.serialization.json.JsonArray)
        ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { s -> s.length <= 40 } }
        .orEmpty()

/** Receives rotated refresh material so it can be stored encrypted. */
interface SessionPersistence {
    suspend fun store(session: AuthSession)
    suspend fun invalidate(reason: ApiException.SessionExpired.Reason)
}

/**
 * Owns the session and performs single-flight token refresh.
 * Requests are bound to the [AuthSession.generation] that started them, so a
 * 401 from a previous profile can never trigger a refresh for the new one.
 */
class TokenManager(
    private val auth: AuthApi,
    private val device: suspend () -> DeviceIdentity,
    private val persistence: SessionPersistence,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val mutex = Mutex()
    private val state = MutableStateFlow<AuthSession?>(null)
    private var generationCounter = 0L

    val session: StateFlow<AuthSession?> = state.asStateFlow()

    /** Installs a fresh grant (sign-in or restore) as a new generation. */
    suspend fun install(grant: TokenGrant, client: ClientProfile): AuthSession = mutex.withLock {
        val s = grant.toSession(client, ++generationCounter)
        state.value = s
        persistence.store(s)
        s
    }

    /** Restores a stored refresh token by exchanging it for a fresh access token. */
    suspend fun restore(client: ClientProfile, refreshToken: RefreshToken): AuthSession {
        val grant = runRefresh { auth.refresh(client, device(), refreshToken) }
        return install(grant, client)
    }

    /** Returns a session with a non-expired access token, refreshing if needed. */
    suspend fun validSession(): AuthSession {
        val current = state.value ?: throw ApiException.SessionExpired(ApiException.SessionExpired.Reason.Missing)
        if (!current.isExpired) return current
        return mutex.withLock {
            val latest = state.value ?: throw ApiException.SessionExpired(ApiException.SessionExpired.Reason.Missing)
            if (latest.generation != current.generation) throw ApiException.StaleSession()
            if (!latest.isExpired) latest else refreshLocked(latest)
        }
    }

    /** Called after a 401 for a request made with [used]. Refreshes at most once per token. */
    suspend fun afterUnauthorized(used: AuthSession): AuthSession = mutex.withLock {
        val latest = state.value ?: throw ApiException.SessionExpired(ApiException.SessionExpired.Reason.Missing)
        when {
            latest.generation != used.generation -> throw ApiException.StaleSession()
            latest.accessToken != used.accessToken -> latest // another caller already refreshed
            else -> refreshLocked(latest)
        }
    }

    /**
     * Binds the session to [profileId]. For PIN-protected profiles pass [pin]: it is exchanged
     * for a pass token first (one attempt) and wiped afterwards. Wrong PIN → [ApiException.WrongProfilePin]
     * and the current session stays untouched.
     */
    suspend fun switchProfile(profileId: String, pin: Password? = null, userAgent: String? = null): AuthSession {
        val current = validSession()
        val ua = userAgent ?: current.client.tvUserAgent
        val passToken = pin?.let { auth.profilePassToken(current.client, current.accessToken, profileId, it) }
        val grant = runRefresh { auth.switchProfile(current.client, device(), current.refreshToken, profileId, ua, passToken) }
        return install(grant, current.client)
    }

    /**
     * Debug only: claim *names* of the current access token (JWT payload), plus the values of a
     * few non-identifying claims. The token itself, IDs and the signature are never returned.
     */
    fun debugClaims(): List<String> {
        val token = state.value?.accessToken ?: return emptyList()
        val json = jwtClaims(token) ?: return listOf("(kein lesbares JWT)")
        // Only permission-like claims; "scopes" (contains account IDs) is listed by name only.
        val showValues = setOf("benefits", "oauth_scopes", "profile_type", "validation_hints", "client_tag")
        val safe = Regex("^[\\[\\]\"A-Za-z0-9_.,:/ -]*$")
        return json.entries.sortedBy { it.key }.map { (k, v) ->
            if (k !in showValues) return@map k
            val text = v.toString()
            val words = text.split(Regex("[^A-Za-z0-9_.-]+")).filter { it.isNotEmpty() }
            when {
                text.length > 400 || !safe.matches(text) -> "$k = (ausgeblendet)"
                words.any { PathNormalizer.looksLikeId(it) || it.length > 32 } -> "$k = (ausgeblendet)"
                else -> "$k = $text"
            }
        }
    }

    /** Drops the in-memory session (sign-out). Persistence is cleared by the caller. */
    suspend fun clear() = mutex.withLock {
        generationCounter++
        state.value = null
    }

    private suspend fun refreshLocked(current: AuthSession): AuthSession {
        val grant = runRefresh { auth.refresh(current.client, device(), current.refreshToken) }
        val s = grant.toSession(current.client, current.generation)
        state.value = s
        persistence.store(s)
        return s
    }

    private suspend fun runRefresh(block: suspend () -> TokenGrant): TokenGrant = try {
        block()
    } catch (e: ApiException.SessionExpired) {
        state.value = null
        generationCounter++
        persistence.invalidate(e.reason)
        throw e
    } catch (e: ApiException.ClientRejected) {
        state.value = null
        generationCounter++
        persistence.invalidate(ApiException.SessionExpired.Reason.ClientChanged)
        throw ApiException.SessionExpired(ApiException.SessionExpired.Reason.ClientChanged)
    }

    private fun TokenGrant.toSession(client: ClientProfile, generation: Long): AuthSession {
        // Refresh a little early so in-flight requests don't race the expiry.
        val lifetime = (expiresInSeconds - 30).coerceAtLeast(10).seconds
        return AuthSession(
            accountId = accountId,
            profileId = profileId,
            country = country,
            accessToken = accessToken,
            refreshToken = refreshToken,
            client = client,
            generation = generation,
            expiresAt = timeSource.markNow() + lifetime,
            validationHints = validationHintsOf(accessToken),
        )
    }
}
