package dev.emil.hikari.core.api

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest

class TokenManagerTest {
    private val server = MockServer()
    private val http = createHikariHttpClient(server.engine)
    private val persistence = RecordingPersistence()
    private val time = TestTimeSource()
    private val tokens = TokenManager(AuthApi(http), { testDevice }, persistence, time)
    private val api = CrunchyrollApi(http, tokens, { ApiConfig() })

    private suspend fun signIn(expiresIn: Long = 300) = tokens.install(
        TokenGrant(AccessToken("access-1"), RefreshToken("refresh-1"), expiresIn, ACCOUNT, "profile-a", "DE"),
        testClient,
    )

    @Test
    fun parallelUnauthorizedResponsesShareOneRefresh() = runTest {
        signIn()
        server.on("/content/v2/discover/browse") {
            if (it.headers[HttpHeaders.Authorization] == "Bearer access-1") json("{}", HttpStatusCode.Unauthorized)
            else json(Fixtures.browse)
        }
        server.onJson("/auth/v1/token", tokenJson(access = "access-2", refresh = "refresh-2"))

        val results = (1..8).map { async { api.browse() } }.awaitAll()

        assertEquals(8, results.size)
        assertEquals(1, server.count("/auth/v1/token"))
    }

    @Test
    fun expiredAccessTokenIsRefreshedBeforeRequest() = runTest {
        signIn(expiresIn = 300)
        server.onJson("/auth/v1/token", tokenJson(access = "access-2"))
        server.onJson("/content/v2/discover/browse", Fixtures.browse)

        time += 280.seconds // past expiry minus safety margin
        api.browse()

        assertEquals(1, server.count("/auth/v1/token"))
        assertEquals("Bearer access-2", server.requests.last().headers[HttpHeaders.Authorization])
    }

    @Test
    fun validTokenIsNotRefreshed() = runTest {
        signIn(expiresIn = 300)
        server.onJson("/content/v2/discover/browse", Fixtures.browse)
        time += 100.seconds
        api.browse()
        assertEquals(0, server.count("/auth/v1/token"))
    }

    @Test
    fun unauthorizedFromPreviousProfileDoesNotRefreshNewOne() = runTest {
        val old = signIn()
        server.onJson("/auth/v1/token", tokenJson(access = "access-b", profile = "profile-b"))
        val switched = tokens.switchProfile("profile-b")
        assertNotEquals(old.generation, switched.generation)

        assertFailsWith<ApiException.StaleSession> { tokens.afterUnauthorized(old) }
        assertEquals(1, server.count("/auth/v1/token"), "only the switch itself hit the token endpoint")
    }

    @Test
    fun refreshKeepsGenerationAndClientProfile() = runTest {
        val s1 = signIn()
        server.onJson("/auth/v1/token", tokenJson(access = "access-2"))
        val s2 = tokens.afterUnauthorized(s1)
        assertEquals(s1.generation, s2.generation)
        assertEquals(s1.client, s2.client)
        assertEquals("access-2", s2.accessToken.reveal())
    }

    @Test
    fun pinSwitchRequestsPassTokenThenSwitchesWithIt() = runTest {
        signIn()
        server.onJson("/auth/v1/profile-a/passtoken", """{"code":"pass-9"}""")
        server.onJson("/auth/v1/token", tokenJson(access = fakeJwt(), profile = "profile-a"))
        val s = tokens.switchProfile("profile-a", Password("1234".toCharArray()))
        assertEquals(listOf("/auth/v1/profile-a/passtoken", "/auth/v1/token"), server.requests.map { it.url.encodedPath })
        assertEquals("pass-9", server.requests.last().headers["CrPassToken"])
        assertEquals(false, s.needsProfilePin)
    }

    @Test
    fun validationHintsAreReadFromTheAccessToken() = runTest {
        val s = tokens.install(
            TokenGrant(AccessToken(fakeJwt("Provide-Pin")), RefreshToken("r"), 300, ACCOUNT, "profile-a", "DE"),
            testClient,
        )
        assertEquals(true, s.needsProfilePin)
        assertEquals(listOf("Provide-Pin"), s.validationHints)
        val plain = tokens.install(TokenGrant(AccessToken("not-a-jwt"), RefreshToken("r"), 300, ACCOUNT, "p", "DE"), testClient)
        assertEquals(false, plain.needsProfilePin)
    }

    @Test
    fun wrongPinLeavesSessionUntouched() = runTest {
        val before = signIn()
        server.onJson("/auth/v1/profile-a/passtoken", "{}", HttpStatusCode.Unauthorized)
        assertFailsWith<ApiException.WrongProfilePin> { tokens.switchProfile("profile-a", Password("0000".toCharArray())) }
        assertEquals(before, tokens.session.value)
        assertEquals(1, server.requests.size)
    }

    @Test
    fun noSessionMeansExpired() = runTest {
        val e = assertFailsWith<ApiException.SessionExpired> { api.browse() }
        assertEquals(ApiException.SessionExpired.Reason.Missing, e.reason)
    }

    @Test
    fun clientRejectedOnRefreshRequiresNewLogin() = runTest {
        val s = signIn()
        server.onJson("/auth/v1/token", """{"error":"invalid_client"}""", HttpStatusCode.Unauthorized)
        val e = assertFailsWith<ApiException.SessionExpired> { tokens.afterUnauthorized(s) }
        assertEquals(ApiException.SessionExpired.Reason.ClientChanged, e.reason)
        assertEquals(listOf(ApiException.SessionExpired.Reason.ClientChanged), persistence.invalidated)
    }
}
