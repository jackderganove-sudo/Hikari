package dev.emil.hikari.core.data.session

import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.api.AuthApi
import dev.emil.hikari.core.api.AuthSession
import dev.emil.hikari.core.api.CrunchyrollApi
import dev.emil.hikari.core.api.DeviceIdentity
import dev.emil.hikari.core.api.HikariJson
import dev.emil.hikari.core.api.Password
import dev.emil.hikari.core.api.RefreshToken
import dev.emil.hikari.core.api.SessionPersistence
import dev.emil.hikari.core.api.TokenManager
import dev.emil.hikari.core.data.cache.CatalogCache
import dev.emil.hikari.core.data.credentials.ClientProfileRepository
import dev.emil.hikari.core.data.platform.SecretStore
import dev.emil.hikari.core.data.prefs.HikariPreferences
import dev.emil.hikari.core.model.Profile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/** Data partition key. Every cached row and profile-scoped preference belongs to one owner. */
data class Owner(val accountId: String, val profileId: String) {
    val key: String get() = "$accountId:$profileId"
    val isDemo: Boolean get() = this == Demo

    companion object {
        val Demo = Owner("demo", "demo")
    }
}

enum class SignOutReason { SessionExpired, ClientChanged, UserLogout }

sealed interface SessionState {
    data object Restoring : SessionState
    data class SignedOut(val reason: SignOutReason? = null) : SessionState
    data class ChoosingProfile(val accountId: String, val profiles: List<Profile>) : SessionState

    /**
     * Full-screen PIN lock: nothing of the app is shown until the PIN of [profile] is confirmed.
     * [returnTo] is where "Abbrechen" leads (profile list / previous profile); null at cold start
     * and right after login, where the way out is another profile or logging out.
     */
    data class PinRequired(
        val accountId: String,
        val profile: Profile,
        val profiles: List<Profile>,
        val returnTo: SessionState? = null,
    ) : SessionState {
        val canCancel: Boolean get() = returnTo != null || profiles.size > 1
    }
    data class SignedIn(val owner: Owner, val profile: Profile?, val profiles: List<Profile>) : SessionState
    data object Demo : SessionState
}

val SessionState.owner: Owner?
    get() = when (this) {
        is SessionState.SignedIn -> owner
        SessionState.Demo -> Owner.Demo
        else -> null
    }

/** Encrypted at rest via [SecretStore]. Contains no access token and never the password. */
@Serializable
internal data class StoredSession(
    val refreshToken: String,
    val accountId: String,
    val profileId: String?,
    val clientId: String,
    val profileName: String? = null,
    /** Profile is PIN-protected → lock the app with the PIN pad on every cold start. */
    val pinProtected: Boolean = false,
)

/**
 * Sign-in, profile selection, restore and logout. The only class that writes the
 * encrypted session; implements [SessionPersistence] for rotated refresh tokens.
 */
class SessionManager(
    private val auth: AuthApi,
    private val clientProfiles: ClientProfileRepository,
    private val secrets: SecretStore,
    private val prefs: HikariPreferences,
    private val cache: CatalogCache,
) : SessionPersistence {

    private val mutex = Mutex()
    private val _state = MutableStateFlow<SessionState>(SessionState.Restoring)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    /** Set after construction to break the TokenManager ↔ persistence cycle. */
    lateinit var tokens: TokenManager
    lateinit var api: CrunchyrollApi

    suspend fun device() = DeviceIdentity(prefs.deviceId())

    // ---- restore ----

    /**
     * Reads the stored session on app start. PIN-protected profiles start in [SessionState.PinRequired]
     * right away (no catalogue content before the PIN); others start signed in, also offline.
     */
    suspend fun restore() = mutex.withLock {
        val stored = readStored()
        if (stored == null) {
            _state.value = SessionState.SignedOut()
            return@withLock
        }
        val owner = Owner(stored.accountId, stored.profileId ?: stored.accountId)
        val profile = Profile(owner.profileId, stored.profileName ?: "", isSelected = true, isPinProtected = stored.pinProtected)
        _state.value = if (stored.pinProtected) {
            SessionState.PinRequired(stored.accountId, profile, listOf(profile))
        } else {
            SessionState.SignedIn(owner, profile, listOf(profile))
        }
        runCatching { ensureRemoteSessionLocked(stored) }
    }

    /** Makes sure the token manager holds a session; restores lazily after an offline start. */
    suspend fun ensureRemoteSession() {
        if (tokens.session.value != null) return
        mutex.withLock {
            if (tokens.session.value != null) return@withLock
            val stored = readStored() ?: throw ApiException.SessionExpired(ApiException.SessionExpired.Reason.Missing)
            ensureRemoteSessionLocked(stored)
        }
    }

    /** Exchanges the stored refresh token for a session without touching the UI state. */
    private suspend fun restoreTokensLocked(stored: StoredSession): AuthSession {
        val client = clientProfiles.forClientId(stored.clientId)
        if (client == null) {
            signOutLocked(SignOutReason.ClientChanged, clearData = false)
            throw ApiException.SessionExpired(ApiException.SessionExpired.Reason.ClientChanged)
        }
        return tokens.restore(client, RefreshToken(stored.refreshToken))
    }

    private suspend fun ensureRemoteSessionLocked(stored: StoredSession) {
        val session = restoreTokensLocked(stored)
        val profiles = runCatching { api.profiles() }.getOrNull()
        val current = profiles?.firstOrNull { it.id == session.profileId }
        val s = state.value
        when {
            s is SessionState.PinRequired ->
                _state.value = s.copy(profile = current?.copy(isSelected = true) ?: s.profile, profiles = profiles ?: s.profiles)
            session.needsProfilePin -> {
                val locked = (current ?: Profile(session.profileId ?: stored.accountId, stored.profileName ?: "")).copy(isPinProtected = true)
                _state.value = SessionState.PinRequired(session.accountId, locked, profiles ?: listOf(locked))
            }
            s is SessionState.SignedIn && profiles != null ->
                _state.value = s.copy(profile = current ?: s.profile, profiles = profiles)
        }
        current?.let { updateStoredProfile(it.name, it.isPinProtected) }
    }

    // ---- sign-in ----

    /**
     * Password grant with the best available client profile; on a rejected client the
     * next candidate (typically the last working one) is tried. The password is wiped
     * after each attempt and never stored.
     */
    suspend fun login(email: String, password: CharArray) = mutex.withLock {
        val candidates = clientProfiles.candidates()
        if (candidates.isEmpty()) throw ApiException.CredentialsUnavailable()
        var lastError: ApiException? = null
        for (client in candidates) {
            val secret = Password(password)
            try {
                val grant = auth.passwordGrant(client, device(), email.trim(), secret)
                clientProfiles.markWorking(client)
                tokens.install(grant, client)
                val session = tokens.session.value
                val profiles = runCatching { api.profiles() }.getOrDefault(emptyList())
                val current = profiles.firstOrNull { it.id == grant.profileId }
                val pinNeeded = session?.needsProfilePin == true || current?.isPinProtected == true
                _state.value = when {
                    profiles.size > 1 -> SessionState.ChoosingProfile(grant.accountId, profiles)
                    pinNeeded -> {
                        val locked = (current ?: Profile(grant.profileId ?: grant.accountId, "")).copy(isPinProtected = true, isSelected = true)
                        SessionState.PinRequired(grant.accountId, locked, profiles.ifEmpty { listOf(locked) })
                    }
                    else -> SessionState.SignedIn(Owner(grant.accountId, grant.profileId ?: grant.accountId), current, profiles)
                }
                current?.let { updateStoredProfile(it.name, it.isPinProtected) }
                return@withLock
            } catch (e: ApiException.ClientRejected) {
                lastError = e
            } finally {
                secret.wipe()
            }
        }
        throw lastError ?: ApiException.CredentialsUnavailable()
    }

    /**
     * Profile chosen after sign-in or switched in settings. PIN-protected profiles need [pin]
     * (else [ApiException.ProfilePinRequired]); the PIN is used for one pass-token request and
     * wiped. A wrong PIN throws [ApiException.WrongProfilePin] and leaves the state unchanged.
     */
    suspend fun selectProfile(profile: Profile, pin: CharArray? = null) = mutex.withLock {
        try {
            selectProfileLocked(profile, pin)
        } finally {
            pin?.fill('\u0000')
        }
    }

    /** Shows the PIN pad for [profile]; "Abbrechen" returns to the current state. */
    suspend fun requestPin(profile: Profile) = mutex.withLock {
        val s = state.value
        val (accountId, profiles) = when (s) {
            is SessionState.ChoosingProfile -> s.accountId to s.profiles
            is SessionState.SignedIn -> s.owner.accountId to s.profiles
            is SessionState.PinRequired -> s.accountId to s.profiles
            else -> return@withLock
        }
        val returnTo = if (s is SessionState.PinRequired) s.returnTo else s
        _state.value = SessionState.PinRequired(accountId, profile.copy(isPinProtected = true), profiles, returnTo)
    }

    /** Leaves the PIN pad: back to where it was opened from, else to the profile list. */
    suspend fun cancelPin() = mutex.withLock {
        val s = state.value as? SessionState.PinRequired ?: return@withLock
        _state.value = s.returnTo ?: if (s.profiles.size > 1) SessionState.ChoosingProfile(s.accountId, s.profiles) else s
    }

    private suspend fun selectProfileLocked(profile: Profile, pin: CharArray?) {
        if (tokens.session.value == null) {
            // PIN pad at cold start: the refresh may not have happened yet (or failed offline)
            restoreTokensLocked(readStored() ?: throw ApiException.SessionExpired(ApiException.SessionExpired.Reason.Missing))
        }
        val current = tokens.validSession()
        val sameProfile = current.profileId == profile.id
        val pinNeeded = profile.isPinProtected || (sameProfile && current.needsProfilePin)
        if (pinNeeded && (pin == null || pin.isEmpty())) throw ApiException.ProfilePinRequired()
        val session = when {
            pin != null && pin.isNotEmpty() -> tokens.switchProfile(profile.id, Password(pin))
            sameProfile -> current
            else -> tokens.switchProfile(profile.id)
        }
        if (session.needsProfilePin) throw ApiException.WrongProfilePin(null)
        val profiles = when (val s = state.value) {
            is SessionState.ChoosingProfile -> s.profiles
            is SessionState.SignedIn -> s.profiles
            is SessionState.PinRequired -> s.profiles
            else -> listOf(profile)
        }
        updateStoredProfile(profile.name, profile.isPinProtected || (pin != null && pin.isNotEmpty()))
        _state.value = SessionState.SignedIn(
            Owner(session.accountId, session.profileId ?: profile.id),
            profile.copy(isSelected = true),
            profiles.map { it.copy(isSelected = it.id == profile.id) },
        )
    }

    suspend fun refreshProfiles(): List<Profile> {
        ensureRemoteSession()
        val profiles = api.profiles()
        val s = state.value
        if (s is SessionState.SignedIn) {
            val current = profiles.firstOrNull { it.id == s.owner.profileId } ?: s.profile
            _state.value = s.copy(profile = current, profiles = profiles)
            current?.let { updateStoredProfile(it.name, it.isPinProtected) }
        }
        return profiles
    }

    private suspend fun refreshProfilesQuietly() {
        runCatching { refreshProfilesUnlocked() }
    }

    private suspend fun refreshProfilesUnlocked() {
        val profiles = api.profiles()
        val s = state.value as? SessionState.SignedIn ?: return
        val current = profiles.firstOrNull { it.id == s.owner.profileId } ?: s.profile
        _state.value = s.copy(profile = current, profiles = profiles)
        current?.let { updateStoredProfile(it.name, it.isPinProtected) }
    }

    // ---- demo / logout ----

    suspend fun startDemo() = mutex.withLock { _state.value = SessionState.Demo }

    suspend fun exitDemo() = mutex.withLock {
        cache.clearAccount(Owner.Demo.accountId)
        prefs.clearAccount(Owner.Demo.accountId)
        _state.value = SessionState.SignedOut()
    }

    /** Signs out and deletes all cached data of this account. */
    suspend fun logout() = mutex.withLock { signOutLocked(SignOutReason.UserLogout, clearData = true) }

    private suspend fun signOutLocked(reason: SignOutReason, clearData: Boolean) {
        val accountId = (state.value as? SessionState.SignedIn)?.owner?.accountId
            ?: (state.value as? SessionState.ChoosingProfile)?.accountId
            ?: (state.value as? SessionState.PinRequired)?.accountId
            ?: readStored()?.accountId
        tokens.clear()
        secrets.delete(SECRET_SESSION)
        if (clearData && accountId != null) {
            cache.clearAccount(accountId)
            prefs.clearAccount(accountId)
        }
        _state.value = SessionState.SignedOut(reason)
    }

    // ---- SessionPersistence ----

    override suspend fun store(session: AuthSession) {
        val previous = readStored()?.takeIf { it.profileId == session.profileId }
        val stored = StoredSession(
            refreshToken = session.refreshToken.reveal(),
            accountId = session.accountId,
            profileId = session.profileId,
            clientId = session.client.clientId,
            profileName = previous?.profileName,
            pinProtected = previous?.pinProtected ?: false,
        )
        secrets.write(SECRET_SESSION, HikariJson.encodeToString(StoredSession.serializer(), stored).encodeToByteArray())
    }

    override suspend fun invalidate(reason: ApiException.SessionExpired.Reason) {
        secrets.delete(SECRET_SESSION)
        _state.value = SessionState.SignedOut(
            if (reason == ApiException.SessionExpired.Reason.ClientChanged) SignOutReason.ClientChanged
            else SignOutReason.SessionExpired,
        )
    }

    private suspend fun updateStoredProfile(name: String, pinProtected: Boolean) {
        val stored = readStored() ?: return
        secrets.write(
            SECRET_SESSION,
            HikariJson.encodeToString(StoredSession.serializer(), stored.copy(profileName = name, pinProtected = pinProtected))
                .encodeToByteArray(),
        )
    }

    private suspend fun readStored(): StoredSession? = secrets.read(SECRET_SESSION)?.let {
        runCatching { HikariJson.decodeFromString(StoredSession.serializer(), it.decodeToString()) }.getOrNull()
    }

    private companion object {
        const val SECRET_SESSION = "session"
    }
}
