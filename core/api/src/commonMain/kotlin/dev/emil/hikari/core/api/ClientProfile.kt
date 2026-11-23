package dev.emil.hikari.core.api

import kotlin.io.encoding.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * API client registration of the official Android TV app, as published in
 * crunchy-labs/artifacts. Loaded at runtime; never committed to this repository.
 */
@Serializable
data class ClientCredentials(
    @SerialName("client_id") val clientId: String,
    @SerialName("client_secret") val clientSecret: String,
    @SerialName("version") val version: String,
    @SerialName("version_code") val versionCode: String,
) {
    val isComplete: Boolean
        get() = clientId.isNotBlank() && clientSecret.isNotBlank() && version.isNotBlank() && versionCode.isNotBlank()

    override fun toString(): String =
        "ClientCredentials(clientId=$clientId, clientSecret=***, version=$version, versionCode=$versionCode)"
}

/** Where a [ClientProfile]'s credentials came from (shown in debug settings). */
enum class CredentialSource { Network, Cache, LastWorking, Override }

/**
 * The single source of the client identity used against the service:
 * credentials, app version, device type and both user agents.
 *
 * Every request of a session — password grant, refresh, catalogue calls and
 * (phase 2) `/v3/{id}/tv/android_tv/play` — must use the same ClientProfile,
 * otherwise the service may answer with 40016 "Outdated Token".
 */
data class ClientProfile(
    val credentials: ClientCredentials,
    val source: CredentialSource,
    /** Commit of crunchy-labs/artifacts the credentials were read from, if known. */
    val commitSha: String?,
    val hikariVersion: String,
    val androidRelease: String = "14",
    val locale: String = "en-US",
) {
    val clientId: String get() = credentials.clientId

    /** Sessions are bound to this; a different value means a fresh sign-in is required. */
    val fingerprint: String get() = credentials.clientId

    val basicAuthorization: String
        get() = "Basic " + Base64.encode("${credentials.clientId}:${credentials.clientSecret}".encodeToByteArray())

    /** Used for refresh, catalogue requests and, later, playback. */
    val tvUserAgent: String
        get() = "Crunchyroll/ANDROIDTV/${credentials.version}_${credentials.versionCode} " +
            "(Android $androidRelease; $locale; Hikari/$hikariVersion unofficial client)"

    /** Used only for the password grant (the TV agent is rejected there). */
    val loginUserAgent: String
        get() = "Hikari/$hikariVersion (unofficial Crunchyroll client; Android $androidRelease)"

    val deviceType: String get() = "ANDROIDTV"
    val deviceName: String get() = "Hikari (inoffiziell)"

    override fun toString(): String =
        "ClientProfile(clientId=$clientId, version=${credentials.version}, source=$source, commit=${commitSha?.take(10)})"
}

/** Stable installation identity; generated once and kept across logout. */
data class DeviceIdentity(val deviceId: String)
