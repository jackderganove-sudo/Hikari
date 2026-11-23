package dev.emil.hikari.core.api

import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class AuthApiTest {
    private val server = MockServer()
    private val api = AuthApi(createHikariHttpClient(server.engine))

    @Test
    fun passwordGrantSendsFormBasicAuthAndLoginUserAgent() = runTest {
        server.onJson("/auth/v1/token", tokenJson())
        val password = Password("geheim-123".toCharArray())

        val grant = api.passwordGrant(testClient, testDevice, "user@example.invalid", password)

        val req = server.requests.single()
        val form = req.form()
        assertEquals("password", form["grant_type"])
        assertEquals("user@example.invalid", form["username"])
        assertEquals("geheim-123", form["password"])
        assertEquals("offline_access", form["scope"])
        assertEquals(testDevice.deviceId, form["device_id"])
        assertEquals("ANDROIDTV", form["device_type"])
        val expectedBasic = "Basic " + Base64.encode("test-client-id:test-client-secret".encodeToByteArray())
        assertEquals(expectedBasic, req.headers[HttpHeaders.Authorization])
        assertEquals(testClient.loginUserAgent, req.headers[HttpHeaders.UserAgent])
        assertTrue(req.headers[HttpHeaders.UserAgent]!!.startsWith("Hikari/"))

        assertEquals("access-1", grant.accessToken.reveal())
        assertEquals("refresh-1", grant.refreshToken.reveal())
        assertEquals(ACCOUNT, grant.accountId)
        assertEquals("profile-a", grant.profileId)
        // password copy is wiped after the request
        assertEquals("\u0000".repeat(10), password.reveal())
    }

    @Test
    fun invalidCredentialsAreRecognisedWithoutLeakingInput() = runTest {
        server.onJson(
            "/auth/v1/token",
            """{"error":"invalid_grant","code":"auth.obtain_access_token.invalid_credentials","context":[]}""",
            HttpStatusCode.Unauthorized,
        )
        val e = assertFailsWith<ApiException.InvalidCredentials> {
            api.passwordGrant(testClient, testDevice, "user@example.invalid", Password("pw-secret".toCharArray()))
        }
        assertFalse(e.toString().contains("pw-secret"))
        assertFalse(e.toString().contains("user@example.invalid"))
    }

    @Test
    fun rejectedClientIsDistinguished() = runTest {
        server.onJson("/auth/v1/token", """{"error":"invalid_client"}""", HttpStatusCode.Unauthorized)
        val e = assertFailsWith<ApiException.ClientRejected> {
            api.passwordGrant(testClient, testDevice, "u", Password("p".toCharArray()))
        }
        assertEquals("invalid_client", e.code)
    }

    @Test
    fun refreshUsesTvUserAgentAndRefreshGrant() = runTest {
        server.onJson("/auth/v1/token", tokenJson(access = "access-2", refresh = "refresh-2"))
        val grant = api.refresh(testClient, testDevice, RefreshToken("refresh-1"))

        val req = server.requests.single()
        val form = req.form()
        assertEquals("refresh_token", form["grant_type"])
        assertEquals("refresh-1", form["refresh_token"])
        assertEquals(testClient.tvUserAgent, req.headers[HttpHeaders.UserAgent])
        assertTrue(req.headers[HttpHeaders.UserAgent]!!.startsWith("Crunchyroll/ANDROIDTV/9.9.9_99999"))
        assertEquals("refresh-2", grant.refreshToken.reveal())
    }

    @Test
    fun switchProfileSendsProfileId() = runTest {
        server.onJson("/auth/v1/token", tokenJson(profile = "profile-b"))
        val grant = api.switchProfile(testClient, testDevice, RefreshToken("refresh-1"), "profile-b")
        val form = server.requests.single().form()
        assertEquals("refresh_token_profile_id", form["grant_type"])
        assertEquals("profile-b", form["profile_id"])
        assertEquals("profile-b", grant.profileId)
    }

    @Test
    fun passTokenRequestCarriesPinOnceAndReturnsCode() = runTest {
        server.onJson("/auth/v1/profile-a/passtoken", """{"code":"pass-123"}""")
        val pin = Password("4711".toCharArray())
        val token = api.profilePassToken(testClient, AccessToken("access-1"), "profile-a", pin)

        val req = server.requests.single()
        assertEquals(io.ktor.http.HttpMethod.Post, req.method)
        assertEquals("Bearer access-1", req.headers[HttpHeaders.Authorization])
        val body = HikariJson.parseToJsonElement(req.body.toByteArray().decodeToString()).toString()
        assertTrue(body.contains("\"credential_type\":\"profile_pin\""), body)
        assertTrue(body.contains("\"profile_id\":\"profile-a\""))
        assertTrue(body.contains("\"value\":\"4711\""))
        assertEquals("pass-123", token.reveal())
        assertFalse(token.toString().contains("pass-123"))
        assertEquals("\u0000".repeat(4), pin.reveal(), "pin wiped")
    }

    @Test
    fun wrongPinAndRateLimitAreDistinctAndNotRetried() = runTest {
        server.onJson("/auth/v1/profile-a/passtoken", """{"code":"auth.pin.invalid"}""", HttpStatusCode.Unauthorized)
        val e = assertFailsWith<ApiException.WrongProfilePin> {
            api.profilePassToken(testClient, AccessToken("a"), "profile-a", Password("0000".toCharArray()))
        }
        assertFalse(e.toString().contains("0000"))
        assertEquals(1, server.requests.size, "exactly one attempt")

        server.onJson("/auth/v1/profile-a/passtoken", "{}", HttpStatusCode.TooManyRequests)
        assertFailsWith<ApiException.RateLimited> {
            api.profilePassToken(testClient, AccessToken("a"), "profile-a", Password("0000".toCharArray()))
        }
    }

    @Test
    fun switchWithPassTokenSendsHeaderAndMapsRejection() = runTest {
        server.onJson("/auth/v1/token", tokenJson(profile = "profile-a"))
        api.switchProfile(testClient, testDevice, RefreshToken("r"), "profile-a", passToken = PassToken("pass-123"))
        assertEquals("pass-123", server.requests.single().headers["CrPassToken"])

        server.onJson("/auth/v1/token", """{"code":"auth.obtain_access_token.invalid_credentials"}""", HttpStatusCode.Unauthorized)
        assertFailsWith<ApiException.WrongProfilePin> {
            api.switchProfile(testClient, testDevice, RefreshToken("r"), "profile-a", passToken = PassToken("pass-123"))
        }
    }

    @Test
    fun pinProtectedProfileSwitchIsRecognised() = runTest {
        server.onJson(
            "/auth/v1/token",
            """{"error":"invalid_grant","code":"auth.obtain_access_token.invalid_credentials"}""",
            HttpStatusCode.Unauthorized,
        )
        assertFailsWith<ApiException.ProfilePinRequired> {
            api.switchProfile(testClient, testDevice, RefreshToken("r"), "profile-a")
        }
    }

    @Test
    fun rejectedRefreshMeansSessionExpired() = runTest {
        server.onJson("/auth/v1/token", """{"error":"invalid_grant"}""", HttpStatusCode.BadRequest)
        val e = assertFailsWith<ApiException.SessionExpired> {
            api.refresh(testClient, testDevice, RefreshToken("old"))
        }
        assertEquals(ApiException.SessionExpired.Reason.RefreshRejected, e.reason)
    }

    @Test
    fun serverErrorAndRateLimitMapped() = runTest {
        server.onJson("/auth/v1/token", "<html>", HttpStatusCode.BadGateway)
        assertFailsWith<ApiException.Server> { api.refresh(testClient, testDevice, RefreshToken("r")) }
        server.onJson("/auth/v1/token", "{}", HttpStatusCode.TooManyRequests)
        assertFailsWith<ApiException.RateLimited> { api.refresh(testClient, testDevice, RefreshToken("r")) }
    }

    @Test
    fun redirectsAreNotFollowed() = runTest {
        server.on("/auth/v1/token") {
            respond(
                "",
                HttpStatusCode.Found,
                io.ktor.http.headersOf(HttpHeaders.Location, "https://evil.example.invalid/steal"),
            )
        }
        assertFailsWith<ApiException> {
            api.passwordGrant(testClient, testDevice, "u", Password("p".toCharArray()))
        }
        assertEquals(1, server.requests.size)
    }
}
