package dev.emil.hikari.core.api

import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.parameters
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class PassTokenRequest(
    @SerialName("credential_type") val credentialType: String,
    @SerialName("profile_id") val profileId: String,
    @SerialName("value") val value: String,
)

@Serializable
internal data class PassTokenResponse(val code: String? = null)

@Serializable
internal data class TokenResponseDto(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("expires_in") val expiresIn: Long = 300,
    @SerialName("token_type") val tokenType: String = "Bearer",
    @SerialName("account_id") val accountId: String? = null,
    @SerialName("profile_id") val profileId: String? = null,
    @SerialName("country") val country: String? = null,
)

/** Result of a successful token request. */
data class TokenGrant(
    val accessToken: AccessToken,
    val refreshToken: RefreshToken,
    val expiresInSeconds: Long,
    val accountId: String,
    val profileId: String?,
    val country: String?,
)

/** OAuth token endpoint. Stateless; session state lives in [TokenManager]. */
class AuthApi(
    private val http: HttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
) {
    /** Sign-in with e-mail/password. Uses the dedicated login user agent. */
    suspend fun passwordGrant(
        client: ClientProfile,
        device: DeviceIdentity,
        username: String,
        password: Password,
    ): TokenGrant = try {
        token(client, client.loginUserAgent, device, isPasswordGrant = true) {
            append("grant_type", "password")
            append("username", username)
            append("password", password.reveal())
        }
    } finally {
        password.wipe()
    }

    suspend fun refresh(client: ClientProfile, device: DeviceIdentity, refreshToken: RefreshToken): TokenGrant =
        token(client, client.tvUserAgent, device, isPasswordGrant = false) {
            append("grant_type", "refresh_token")
            append("refresh_token", refreshToken.reveal())
        }

    suspend fun switchProfile(
        client: ClientProfile,
        device: DeviceIdentity,
        refreshToken: RefreshToken,
        profileId: String,
        userAgent: String = client.tvUserAgent,
        passToken: PassToken? = null,
    ): TokenGrant = try {
        token(client, userAgent, device, isPasswordGrant = false, passToken = passToken) {
            append("grant_type", "refresh_token_profile_id")
            append("refresh_token", refreshToken.reveal())
            append("profile_id", profileId)
        }
    } catch (e: ApiException.InvalidCredentials) {
        // observed for PIN-protected profiles (multiprofile: is_pin_protected)
        throw if (passToken == null) ApiException.ProfilePinRequired() else ApiException.WrongProfilePin(null)
    }

    /**
     * Exchanges the profile PIN for a short-lived pass token:
     * `POST /auth/v1/{profileId}/passtoken` with the current access token and
     * `{credential_type: "profile_pin", profile_id, value}`; the token is returned as `code`.
     * Exactly one attempt per call – no retries, so a wrong PIN can't lock the profile by itself.
     */
    suspend fun profilePassToken(
        client: ClientProfile,
        accessToken: AccessToken,
        profileId: String,
        pin: Password,
    ): PassToken = try {
        transport {
            val response = http.post("$baseUrl/auth/v1/${profileId.encodeURLPathPart()}/passtoken") {
                header(HttpHeaders.Authorization, "Bearer ${accessToken.reveal()}")
                header(HttpHeaders.UserAgent, client.tvUserAgent)
                contentType(ContentType.Application.Json)
                setBody(PassTokenRequest("profile_pin", profileId, pin.reveal()))
            }
            val text = response.textOrEmpty()
            val status = response.status.value
            if (status in 200..299) {
                val code = runCatching { decode<PassTokenResponse>(text).code }.getOrNull()
                PassToken(code?.takeIf { it.isNotBlank() } ?: throw ApiException.Decoding())
            } else {
                val err = parseServiceError(text)
                throw when {
                    status == 429 -> ApiException.RateLimited()
                    status in 500..599 -> ApiException.Server(status)
                    status == 400 || status == 401 || status == 403 -> ApiException.WrongProfilePin(err.code ?: err.error)
                    else -> ApiException.Unexpected(status)
                }
            }
        }
    } finally {
        pin.wipe()
    }

    private suspend fun token(
        client: ClientProfile,
        userAgent: String,
        device: DeviceIdentity,
        isPasswordGrant: Boolean,
        passToken: PassToken? = null,
        grant: io.ktor.http.ParametersBuilder.() -> Unit,
    ): TokenGrant = transport {
        val response = http.submitForm(
            url = "$baseUrl/auth/v1/token",
            formParameters = parameters {
                grant()
                append("scope", "offline_access")
                append("device_id", device.deviceId)
                append("device_type", client.deviceType)
                append("device_name", client.deviceName)
            },
        ) {
            header(HttpHeaders.Authorization, client.basicAuthorization)
            header(HttpHeaders.UserAgent, userAgent)
            passToken?.let { header("CrPassToken", it.reveal()) }
        }
        val text = response.textOrEmpty()
        val status = response.status.value
        if (status in 200..299) {
            val dto = decode<TokenResponseDto>(text)
            TokenGrant(
                accessToken = AccessToken(dto.accessToken),
                refreshToken = RefreshToken(dto.refreshToken ?: throw ApiException.Decoding()),
                expiresInSeconds = dto.expiresIn,
                accountId = dto.accountId ?: throw ApiException.Decoding(),
                profileId = dto.profileId,
                country = dto.country,
            )
        } else {
            throw mapAuthError(status, parseServiceError(text), isPasswordGrant)
        }
    }

    private fun mapAuthError(status: Int, err: ServiceError, isPasswordGrant: Boolean): ApiException {
        val code = err.code.orEmpty()
        return when {
            code.endsWith("invalid_credentials") -> ApiException.InvalidCredentials()
            err.error == "invalid_client" || err.error == "unauthorized_client" || code.contains("client") ->
                ApiException.ClientRejected(err.code ?: err.error)
            status == 429 -> ApiException.RateLimited()
            status == 403 -> ApiException.Forbidden(err.code)
            status in 500..599 -> ApiException.Server(status)
            !isPasswordGrant && (status == 400 || status == 401) ->
                ApiException.SessionExpired(ApiException.SessionExpired.Reason.RefreshRejected)
            isPasswordGrant && status == 401 -> ApiException.InvalidCredentials()
            else -> ApiException.Unexpected(status)
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://www.crunchyroll.com"
    }
}
