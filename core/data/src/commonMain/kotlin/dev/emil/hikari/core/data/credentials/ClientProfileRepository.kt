package dev.emil.hikari.core.data.credentials

import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.api.ClientCredentials
import dev.emil.hikari.core.api.ClientProfile
import dev.emil.hikari.core.api.CredentialSource
import dev.emil.hikari.core.api.CredentialsFetcher
import dev.emil.hikari.core.api.HikariJson
import dev.emil.hikari.core.data.platform.AppInfo
import dev.emil.hikari.core.data.platform.LocaleProvider
import dev.emil.hikari.core.data.platform.SecretStore
import dev.emil.hikari.core.data.prefs.HikariPreferences
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable
internal data class StoredCredentials(
    val commitSha: String?,
    val credentials: ClientCredentials,
    val fetchedAtMs: Long,
)

/** What the debug settings show about the client identity. */
data class CredentialStatus(
    val activeSource: CredentialSource?,
    val activeClientId: String?,
    val activeVersion: String?,
    val activeCommit: String?,
    val latestCommit: String?,
    val latestFetchedAtMs: Long?,
    val lastWorkingCommit: String?,
    val lastWorkingVersion: String?,
    val overrideActive: Boolean,
    val lastFetchError: String?,
)

/**
 * Resolves the [ClientProfile] to use:
 * 1. debug override (debug builds only, stored encrypted),
 * 2. the latest file from crunchy-labs/artifacts (re-fetched after 24 h),
 * 3. the last version that produced a successful token request.
 * The last working version is kept forever and used whenever fetching fails
 * or the newest version is rejected by the service.
 */
class ClientProfileRepository(
    private val fetcher: CredentialsFetcher,
    private val prefs: HikariPreferences,
    private val secrets: SecretStore,
    private val app: AppInfo,
    private val locale: LocaleProvider,
    private val clock: Clock = Clock.System,
) {
    private val mutex = Mutex()
    private val _status = MutableStateFlow(emptyStatus())
    val status: StateFlow<CredentialStatus> = _status.asStateFlow()
    private var lastFetchError: String? = null

    /** Candidates for a fresh sign-in, best first. Empty list → credentials unavailable. */
    suspend fun candidates(forceRefresh: Boolean = false): List<ClientProfile> = mutex.withLock {
        override()?.let { return@withLock listOf(it).also { p -> publish(p.first()) } }
        val latest = latestFresh(forceRefresh)
        val working = read(KEY_WORKING)
        val list = buildList {
            latest?.let { add(it.toProfile(if (it.fetchedAtMs == fetchedNowMarker) CredentialSource.Network else CredentialSource.Cache)) }
            if (working != null && working.credentials != latest?.credentials) add(working.toProfile(CredentialSource.LastWorking))
        }
        list.firstOrNull()?.let { publish(it) } ?: publish(null)
        list
    }

    /** The profile a stored session was created with, or null if none matches any more. */
    suspend fun forClientId(clientId: String): ClientProfile? = mutex.withLock {
        override()?.let { return@withLock it.takeIf { p -> p.clientId == clientId } }
        val latest = read(KEY_LATEST)
        val working = read(KEY_WORKING)
        val match = listOfNotNull(
            latest?.takeIf { it.credentials.clientId == clientId }?.toProfile(CredentialSource.Cache),
            working?.takeIf { it.credentials.clientId == clientId }?.toProfile(CredentialSource.LastWorking),
        ).firstOrNull()
        match?.let { publish(it) }
        match
    }

    /** Called after a successful token request with [profile]. */
    suspend fun markWorking(profile: ClientProfile) = mutex.withLock {
        if (profile.source == CredentialSource.Override) return@withLock
        val stored = StoredCredentials(profile.commitSha, profile.credentials, clock.now().toEpochMilliseconds())
        write(KEY_WORKING, stored)
        publish(profile)
    }

    suspend fun setOverride(credentials: ClientCredentials?) = mutex.withLock {
        if (!app.isDebug) return@withLock
        if (credentials == null || !credentials.isComplete) {
            secrets.delete(SECRET_OVERRIDE)
        } else {
            secrets.write(SECRET_OVERRIDE, HikariJson.encodeToString(ClientCredentials.serializer(), credentials).encodeToByteArray())
        }
        publish(override())
    }

    suspend fun currentOverride(): ClientCredentials? = if (!app.isDebug) null else readOverride()

    /** Publishes the stored state without touching the network (debug screen). */
    suspend fun loadStatus() = mutex.withLock {
        publish(override() ?: read(KEY_WORKING)?.toProfile(CredentialSource.LastWorking) ?: read(KEY_LATEST)?.toProfile(CredentialSource.Cache))
    }

    /** Debug action: fetch now regardless of age. */
    suspend fun refreshNow(): Result<Unit> = runCatching { candidates(forceRefresh = true); Unit }

    // ---- internals ----

    private var fetchedNowMarker = -1L

    private suspend fun latestFresh(force: Boolean): StoredCredentials? {
        val cached = read(KEY_LATEST)
        val age = cached?.let { clock.now().toEpochMilliseconds() - it.fetchedAtMs }
        if (!force && cached != null && age != null && age in 0 until REFRESH_AFTER_MS) return cached
        return try {
            val fetched = fetcher.fetch()
            val now = clock.now().toEpochMilliseconds()
            val stored = StoredCredentials(fetched.commitSha, fetched.tv, now)
            write(KEY_LATEST, stored)
            fetchedNowMarker = now
            lastFetchError = null
            stored
        } catch (e: ApiException.CredentialsUnavailable) {
            lastFetchError = (e.cause as? ApiException)?.message ?: "unavailable"
            cached
        }
    }

    private suspend fun override(): ClientProfile? =
        readOverride()?.let { ClientProfile(it, CredentialSource.Override, null, app.versionName, app.androidRelease, locale.locale()) }

    private suspend fun readOverride(): ClientCredentials? {
        if (!app.isDebug) return null
        val bytes = secrets.read(SECRET_OVERRIDE) ?: return null
        return runCatching { HikariJson.decodeFromString(ClientCredentials.serializer(), bytes.decodeToString()) }
            .getOrNull()?.takeIf { it.isComplete }
    }

    private fun StoredCredentials.toProfile(source: CredentialSource) =
        ClientProfile(credentials, source, commitSha, app.versionName, app.androidRelease, locale.locale())

    private suspend fun read(key: String): StoredCredentials? =
        prefs.getString(key)?.let { runCatching { HikariJson.decodeFromString(StoredCredentials.serializer(), it) }.getOrNull() }

    private suspend fun write(key: String, value: StoredCredentials) =
        prefs.putString(key, HikariJson.encodeToString(StoredCredentials.serializer(), value))

    private suspend fun publish(active: ClientProfile?) {
        val latest = read(KEY_LATEST)
        val working = read(KEY_WORKING)
        _status.value = CredentialStatus(
            activeSource = active?.source,
            activeClientId = active?.clientId,
            activeVersion = active?.credentials?.let { "${it.version} (${it.versionCode})" },
            activeCommit = active?.commitSha,
            latestCommit = latest?.commitSha,
            latestFetchedAtMs = latest?.fetchedAtMs,
            lastWorkingCommit = working?.commitSha,
            lastWorkingVersion = working?.credentials?.let { "${it.version} (${it.versionCode})" },
            overrideActive = active?.source == CredentialSource.Override,
            lastFetchError = lastFetchError,
        )
    }

    private fun emptyStatus() = CredentialStatus(null, null, null, null, null, null, null, null, false, null)

    private companion object {
        const val KEY_LATEST = "cred_latest"
        const val KEY_WORKING = "cred_last_working"
        const val SECRET_OVERRIDE = "client_override"
        val REFRESH_AFTER_MS = 24.hours.inWholeMilliseconds
    }
}
