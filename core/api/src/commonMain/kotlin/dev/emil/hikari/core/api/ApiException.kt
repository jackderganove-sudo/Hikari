package dev.emil.hikari.core.api

/**
 * All failures surfaced by :core:api. Messages are fixed strings; raw server
 * responses, headers or credentials never end up in a message.
 */
sealed class ApiException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** No connection or DNS failure. */
    class Offline(cause: Throwable? = null) : ApiException("offline", cause)
    class Timeout(cause: Throwable? = null) : ApiException("timeout", cause)

    /** Password grant rejected because e-mail or password is wrong. */
    class InvalidCredentials : ApiException("invalid credentials")

    /** The service rejected the client registration itself (outdated or revoked client). */
    class ClientRejected(val code: String?) : ApiException("client rejected: ${code ?: "-"}")

    /** Refresh token no longer valid, or session bound to a different client. */
    class SessionExpired(val reason: Reason) : ApiException("session expired: $reason") {
        enum class Reason { RefreshRejected, ClientChanged, Missing }
    }

    /** Profile is PIN-protected; the switch needs the profile PIN. */
    class ProfilePinRequired : ApiException("profile pin required")

    /** The entered profile PIN was rejected. */
    class WrongProfilePin(val code: String?) : ApiException("wrong profile pin: ${code ?: "-"}")

    /** Stream limit of the subscription reached (other devices are watching). */
    class TooManyStreams : ApiException("too many active streams")

    /** 40016 "Outdated Token": session and playback identity don't match – sign in again. */
    class OutdatedToken : ApiException("outdated token")

    /** The request belonged to an account/profile that is no longer active. */
    class StaleSession : ApiException("stale session")

    class Unauthorized : ApiException("unauthorized")
    class Forbidden(val code: String?) : ApiException("forbidden: ${code ?: "-"}")
    class NotFound : ApiException("not found")
    class RateLimited : ApiException("rate limited")
    class Server(val status: Int) : ApiException("server error $status")
    class Decoding(cause: Throwable? = null) : ApiException("unexpected response", cause)
    class Unexpected(val status: Int) : ApiException("unexpected status $status")
    class CredentialsUnavailable(cause: Throwable? = null) : ApiException("client credentials unavailable", cause)
}

/** Keeps only a bounded, harmless service error code like `auth.obtain_access_token.invalid_credentials`. */
internal fun sanitizeCode(raw: String?): String? =
    raw?.takeIf { it.length <= 96 && it.all { c -> c.isLetterOrDigit() || c == '.' || c == '_' || c == '-' } }
