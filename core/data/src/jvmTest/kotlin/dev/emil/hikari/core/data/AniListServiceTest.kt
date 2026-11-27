package dev.emil.hikari.core.data

import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.api.anilist.AniListApi
import dev.emil.hikari.core.api.anilist.AniListStatus
import dev.emil.hikari.core.data.anilist.AniListConnection
import dev.emil.hikari.core.data.anilist.AniListService
import dev.emil.hikari.core.data.anilist.AuthRedirect
import dev.emil.hikari.core.data.anilist.SyncPlan
import dev.emil.hikari.core.data.library.LibraryRepository
import dev.emil.hikari.core.data.playback.ApplicationScope
import dev.emil.hikari.core.data.playback.ProgressRepository
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

private class TestClock(var ms: Long = 1_800_000_000_000L) : Clock {
    override fun now(): Instant = Instant.fromEpochMilliseconds(ms)
}

class AniListServiceTest {
    private val clock = TestClock()
    private val saves = mutableListOf<String>()
    private var liveProgress = 8
    private var liveStatus = "CURRENT"
    private var failNext: HttpStatusCode? = null
    private var retryAfter = "30"

    private suspend fun setup(): Pair<TestEnv, AniListService> {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env.session.login("me@example.invalid", "pw".toCharArray())
        env.on("/anilist") { req ->
            val body = req.body.toByteArray().decodeToString()
            failNext?.let { code ->
                failNext = null
                return@on respond("{}", code, headersOf("Retry-After", retryAfter))
            }
            val h = headersOf("Content-Type", "application/json")
            when {
                "Viewer" in body -> respond("""{"data":{"Viewer":{"id":7,"name":"Emil","avatar":{"medium":"https://img.example.invalid/a.png"}}}}""", HttpStatusCode.OK, h)
                "SaveMediaListEntry" in body -> {
                    saves += body
                    respond("""{"data":{"SaveMediaListEntry":{"status":"CURRENT","progress":1,"repeat":0,"score":0}}}""", HttpStatusCode.OK, h)
                }
                else -> respond(
                    """{"data":{"Media":{"id":101,"title":{"romaji":"X"},"synonyms":[],"format":"TV","episodes":12,"externalLinks":[],
                      |"mediaListEntry":{"status":"$liveStatus","progress":$liveProgress,"repeat":0,"score":0}}}}""".trimMargin(),
                    HttpStatusCode.OK, h,
                )
            }
        }
        val service = AniListService(
            AniListApi(env.http, "https://graphql.example.invalid/anilist"),
            env.secrets, env.prefs, env.db.aniListDao(), env.remote, env.session, defaultClientId = "4242", clock = clock, minRequestGapMs = 0,
        )
        return env to service
    }

    private suspend fun AniListService.login(): AniListService.LoginResult {
        val url = beginLogin()!!
        val state = url.substringAfter("state=")
        return completeLogin(AuthRedirect.Token("tok", 31_536_000, state))
    }

    @Test
    fun loginRequiresMatchingFreshSingleUseState() = runTest {
        val (env, service) = setup()
        val url = service.beginLogin()!!
        assertTrue(url.contains("client_id=4242") && url.contains("response_type=token") && url.contains("state="))
        val state = url.substringAfter("state=")

        assertEquals(AniListService.LoginResult.StateMismatch, service.completeLogin(AuthRedirect.Token("tok", 100, "forged")))
        assertEquals(AniListService.LoginResult.StateMismatch, service.completeLogin(AuthRedirect.Token("tok", 100, state)), "state consumed by the failed attempt")

        val again = service.beginLogin()!!.substringAfter("state=")
        clock.ms += 11 * 60 * 1000
        assertEquals(AniListService.LoginResult.StateMismatch, service.completeLogin(AuthRedirect.Token("tok", 100, again)), "older than 10 min")

        assertIs<AniListService.LoginResult.Success>(service.login())
        assertIs<AniListConnection.Connected>(service.connection.value)
        val stored = env.secrets.read("anilist_token_" + "acc-test-0001:p1".filter { it.isLetterOrDigit() })!!.decodeToString()
        assertTrue(stored.contains("expiresAtMs"), "expiry stored")
    }

    @Test
    fun expiredTokenNeedsReconnectAndQueueSurvivesUntilNextLogin() = runTest {
        val (_, service) = setup()
        service.login()
        clock.ms += 366L * 24 * 3600 * 1000 // token older than its expires_in
        liveProgress = 0
        service.enqueue(101, SyncPlan.Save(3, AniListStatus.CURRENT))
        service.flushQueue()
        assertEquals(AniListConnection.NeedsReconnect, service.connection.value)
        assertEquals(1, service.queueSize(), "queue kept")
        assertTrue(saves.isEmpty())

        service.login()
        assertEquals(0, service.queueSize(), "flushed after re-login")
        assertTrue(saves.single().contains("\"progress\":3"))
    }

    @Test
    fun unauthorizedKeepsQueueAndAsksForReconnect() = runTest {
        val (_, service) = setup()
        service.login()
        liveProgress = 0
        service.enqueue(101, SyncPlan.Save(2, AniListStatus.CURRENT))
        failNext = HttpStatusCode.Unauthorized
        service.flushQueue()
        assertEquals(AniListConnection.NeedsReconnect, service.connection.value)
        assertEquals(1, service.queueSize())
    }

    @Test
    fun rateLimitRespectsRetryAfter() = runTest {
        val (_, service) = setup()
        service.login()
        liveProgress = 0
        service.enqueue(101, SyncPlan.Save(4, AniListStatus.CURRENT))
        failNext = HttpStatusCode.TooManyRequests
        retryAfter = "30"
        service.flushQueue()
        assertEquals(1, service.queueSize())
        service.flushQueue() // before Retry-After: nothing sent
        assertTrue(saves.isEmpty())
        clock.ms += 31_000
        service.flushQueue()
        assertEquals(0, service.queueSize())
        assertEquals(1, saves.size)
    }

    @Test
    fun flushNeverLowersProgressAndCoalesces() = runTest {
        val (_, service) = setup()
        service.login()
        liveProgress = 8
        service.enqueue(101, SyncPlan.Save(5, AniListStatus.CURRENT))
        service.enqueue(101, SyncPlan.Save(6, AniListStatus.CURRENT))
        assertEquals(1, service.queueSize(), "one entry per medium")
        service.flushQueue()
        assertTrue(saves.none { it.contains("\"progress\"") }, "live progress 8 ≥ 6 → progress not sent: $saves")

        liveStatus = "COMPLETED"; liveProgress = 12
        saves.clear()
        service.enqueue(101, SyncPlan.Save(0, AniListStatus.REPEATING))
        service.flushQueue()
        assertTrue(saves.single().contains("\"status\":\"REPEATING\"") && saves.single().contains("\"progress\":0"), "explicit rewatch start")
    }

    @Test
    fun historyIsHiddenWhilePinIsNotConfirmed() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env.session.login("me@example.invalid", "pw".toCharArray())
        // the profile got a PIN later: the refreshed token asks for it while the app is signed in
        val client = env.session.tokens.session.value!!.client
        env.session.tokens.install(
            dev.emil.hikari.core.api.TokenGrant(dev.emil.hikari.core.api.AccessToken(jwt("Provide-Pin")), dev.emil.hikari.core.api.RefreshToken("r"), 300, ACCOUNT, "p1", "DE"),
            client,
        )
        val lib = LibraryRepository(env.session.api, env.session, env.cache, ProgressRepository(env.db.playheadDao()), ApplicationScope(backgroundScope))
        val snaps = lib.history().toList()
        assertIs<ApiException.ProfilePinRequired>(snaps.last().error)
        assertTrue(env.requests.none { it.url.encodedPath.endsWith("watch-history") }, "not even requested")
    }

    @Test
    fun swipeRemovalSendsAfterUndoWindowAndUndoSendsNothing() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env.session.login("me@example.invalid", "pw".toCharArray())
        env.on("/content/v2/$ACCOUNT/watchlist/S1") { respond("", HttpStatusCode.NoContent) }
        env.on("/content/v2/$ACCOUNT/watchlist/S2") { respond("", HttpStatusCode.NoContent) }
        val lib = LibraryRepository(env.session.api, env.session, env.cache, ProgressRepository(env.db.playheadDao()), ApplicationScope(backgroundScope))

        lib.scheduleRemoval("S1")
        lib.scheduleRemoval("S2")
        assertEquals(setOf("S1", "S2"), lib.pendingRemovals.value)
        advanceTimeBy(2_000)
        lib.undoRemoval("S2")
        advanceTimeBy(4_000)
        runCurrent()
        // the DELETE itself runs on the HTTP client's threads
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.withTimeout(5_000) { lib.removedConfirmed.first { "S1" in it } }
        }
        val deletes = env.requests.filter { it.method == HttpMethod.Delete }.map { it.url.encodedPath }
        assertEquals(listOf("/content/v2/$ACCOUNT/watchlist/S1"), deletes)
        assertTrue("S1" in lib.removedConfirmed.value)
        assertFalse("S2" in lib.pendingRemovals.value)
    }

    @Test
    fun repeatedSwipeThenUndoNeverSendsDelete() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env.session.login("me@example.invalid", "pw".toCharArray())
        env.on("/content/v2/$ACCOUNT/watchlist/S1") { respond("", HttpStatusCode.NoContent) }
        val lib = LibraryRepository(env.session.api, env.session, env.cache, ProgressRepository(env.db.playheadDao()), ApplicationScope(backgroundScope))

        // the swipe box may report the dismissal more than once (regression found on the Pixel)
        assertTrue(lib.scheduleRemoval("S1"))
        assertFalse(lib.scheduleRemoval("S1"), "second call while pending is ignored")
        runCurrent()
        advanceTimeBy(3_000)
        lib.undoRemoval("S1")
        advanceTimeBy(10_000)
        runCurrent()
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { kotlinx.coroutines.delay(300) }
        assertTrue(env.requests.none { it.method == HttpMethod.Delete }, "undo must win: ${env.requests.map { it.method.value + " " + it.url.encodedPath }}")
        assertFalse("S1" in lib.pendingRemovals.value)
        assertFalse("S1" in lib.removedConfirmed.value)
    }

    @Test
    fun mappingSummaryCountsMappedPendingAndUnmapped() = runTest {
        val (env, service) = setup()
        val dao = env.db.aniListDao()
        val key = "$ACCOUNT:p1"
        dao.putMapping(dev.emil.hikari.core.data.cache.AniListMappingEntity(key, "SEA1", "SER1", 101, 0.95, "auto", "Star Path", 12, "Star Path"))
        dao.putMapping(dev.emil.hikari.core.data.cache.AniListMappingEntity(key, "SEA2", "SER2", 102, 0.6, "pending", "Moon Road", 12, "Mondweg"))
        dao.putMapping(dev.emil.hikari.core.data.cache.AniListMappingEntity(key, "SEA3", "SER3", null, 0.0, "none", null, null, "Unbekannt"))
        dao.putMapping(dev.emil.hikari.core.data.cache.AniListMappingEntity("other:p9", "SEA4", "SER4", 104, 1.0, "manual", "X", 1, "X"))
        val summary = service.mappingSummary()
        assertEquals(1, summary.mapped)
        assertEquals(listOf("Mondweg"), summary.pending.map { it.seriesTitle })
        assertEquals(1, summary.unmapped)
    }

    @Test
    fun avatarIsStoredWithTheConnection() = runTest {
        val (_, service) = setup()
        service.login()
        val c = assertIs<AniListConnection.Connected>(service.connection.value)
        assertEquals("Emil", c.userName)
        assertEquals("https://img.example.invalid/a.png", c.avatarUrl)
        service.refreshConnection() // survives a restart (read back from the encrypted store)
        assertEquals("https://img.example.invalid/a.png", assertIs<AniListConnection.Connected>(service.connection.value).avatarUrl)
    }

    @Test
    fun clientIdFromSettingsOverridesDefault() = runTest {
        val (_, service) = setup()
        assertEquals("4242", service.clientId())
        service.setClientId(" 9999 ")
        assertNotNull(service.beginLogin()!!.takeIf { it.contains("client_id=9999") })
    }
}
