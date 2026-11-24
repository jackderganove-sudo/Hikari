package dev.emil.hikari.core.data

import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.api.ClientCredentials
import dev.emil.hikari.core.api.CredentialSource
import dev.emil.hikari.core.data.session.Owner
import dev.emil.hikari.core.data.session.SessionState
import dev.emil.hikari.core.data.session.SignOutReason
import dev.emil.hikari.core.data.session.owner
import dev.emil.hikari.core.model.FailureKind
import dev.emil.hikari.core.model.HomeFeed
import dev.emil.hikari.core.model.HomeSection
import dev.emil.hikari.core.model.Profile
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parseQueryString
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class SessionAndCacheTest {

    @Test
    fun loginWithSingleProfileSignsInAndStoresOnlyRefreshMaterial() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)

        env.session.login("me@example.invalid", "pw-very-secret".toCharArray())

        val state = assertIs<SessionState.SignedIn>(env.session.state.value)
        assertEquals(Owner(ACCOUNT, "p1"), state.owner)
        val stored = env.secrets.read("session")!!.decodeToString()
        assertTrue(stored.contains("r1"))
        assertFalse(stored.contains("pw-very-secret"))
        assertFalse(stored.contains("\"a1\""), "access token is not persisted")
        assertEquals(CredentialSource.Network, env.clientProfiles.status.value.activeSource)
        assertEquals(SHA_NEW, env.clientProfiles.status.value.lastWorkingCommit)
    }

    @Test
    fun multipleProfilesRequireChoiceAndSwitchChangesOwner() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_TWO)

        env.session.login("me@example.invalid", "pw".toCharArray())
        val choosing = assertIs<SessionState.ChoosingProfile>(env.session.state.value)
        assertEquals(2, choosing.profiles.size)

        env.json("/auth/v1/token", tokenJson(access = "a2", refresh = "r2", profile = "p2"))
        env.session.selectProfile(Profile("p2", "Zwei"))
        val signedIn = assertIs<SessionState.SignedIn>(env.session.state.value)
        assertEquals(Owner(ACCOUNT, "p2"), signedIn.owner)
        val switchForm = parseQueryString(env.requests.last { it.url.encodedPath == "/auth/v1/token" }.body.toByteArray().decodeToString())
        assertEquals("refresh_token_profile_id", switchForm["grant_type"])
    }

    @Test
    fun pinProtectedSingleProfileAsksForPinAtLogin() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson(access = jwt("Provide-Pin")))
        env.json("/accounts/v1/me/multiprofile", PROFILES_PIN)
        env.session.login("me@example.invalid", "pw".toCharArray())

        val lock = assertIs<SessionState.PinRequired>(env.session.state.value)
        assertEquals("p1", lock.profile.id)
        assertFalse(lock.canCancel, "single profile right after login: only logout leads away")
        val profile = lock.profile

        assertFailsWith<ApiException.ProfilePinRequired> { env.session.selectProfile(profile) }

        env.json("/auth/v1/p1/passtoken", "{}", HttpStatusCode.Unauthorized)
        val wrong = "0000".toCharArray()
        assertFailsWith<ApiException.WrongProfilePin> { env.session.selectProfile(profile, wrong) }
        assertTrue(wrong.all { it == '\u0000' }, "pin array wiped")
        assertIs<SessionState.PinRequired>(env.session.state.value)

        env.json("/auth/v1/p1/passtoken", """{"code":"pass-1"}""")
        env.json("/auth/v1/token", tokenJson(access = jwt(), refresh = "r2"))
        env.session.selectProfile(profile, "4711".toCharArray())
        assertIs<SessionState.SignedIn>(env.session.state.value)
        val stored = env.secrets.read("session")!!.decodeToString()
        assertFalse(stored.contains("4711"), "pin never stored")
        assertFalse(stored.contains("pass-1"), "pass token never stored")
        assertTrue(stored.contains("r2"))
        assertTrue(stored.contains("\"pinProtected\":true"), "next cold start locks again")
    }

    @Test
    fun coldStartWithPinProfileLocksBeforeAnyContentEvenOffline() = runTest {
        // 1) sign in and unlock once
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson(access = jwt("Provide-Pin")))
        env.json("/accounts/v1/me/multiprofile", PROFILES_PIN)
        env.session.login("me@example.invalid", "pw".toCharArray())
        env.json("/auth/v1/p1/passtoken", """{"code":"pass-1"}""")
        env.json("/auth/v1/token", tokenJson(access = jwt(), refresh = "r2"))
        env.session.selectProfile((env.session.state.value as SessionState.PinRequired).profile, "4711".toCharArray())
        val stored = env.secrets.read("session")!!

        // 2) app closed and reopened without network
        val env2 = TestEnv()
        env2.secrets.write("session", stored)
        env2.serveCredentials()
        env2.clientProfiles.candidates()
        env2.offline = true
        val seen = mutableListOf<SessionState>()
        val job = launch { env2.session.state.collect { seen += it } }
        testScheduler.runCurrent()
        env2.session.restore()
        testScheduler.runCurrent()
        assertIs<SessionState.PinRequired>(env2.session.state.value)
        assertTrue(seen.none { it is SessionState.SignedIn }, "no content state before the PIN: $seen")
        assertNull(env2.session.state.value.owner, "no owner → no catalogue loads")

        // 3) PIN while offline fails cleanly, online it unlocks
        val lock = env2.session.state.value as SessionState.PinRequired
        assertFailsWith<ApiException.Offline> { env2.session.selectProfile(lock.profile, "4711".toCharArray()) }
        env2.offline = false
        env2.json("/auth/v1/token", tokenJson(access = jwt(), refresh = "r3"))
        env2.json("/auth/v1/p1/passtoken", """{"code":"pass-2"}""")
        env2.session.selectProfile(lock.profile, "4711".toCharArray())
        assertIs<SessionState.SignedIn>(env2.session.state.value)
        job.cancel()
    }

    @Test
    fun pinPadFromSettingsCanBeCancelled() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_TWO)
        env.session.login("me@example.invalid", "pw".toCharArray())
        env.session.selectProfile(Profile("p1", "Eins"))
        val signedIn = assertIs<SessionState.SignedIn>(env.session.state.value)

        env.session.requestPin(Profile("p2", "Zwei", isPinProtected = true))
        val lock = assertIs<SessionState.PinRequired>(env.session.state.value)
        assertTrue(lock.canCancel)
        assertNull(env.session.state.value.owner)
        env.session.cancelPin()
        assertEquals(signedIn, env.session.state.value)
    }

    @Test
    fun restoreWithUnvalidatedPinAsksAgain() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env.session.login("me@example.invalid", "pw".toCharArray())
        val stored = env.secrets.read("session")!!

        val env2 = TestEnv()
        env2.secrets.write("session", stored)
        env2.serveCredentials()
        env2.clientProfiles.candidates()
        env2.json("/auth/v1/token", tokenJson(access = jwt("Provide-Pin")))
        env2.json("/accounts/v1/me/multiprofile", PROFILES_PIN)
        env2.session.restore()
        val lock = assertIs<SessionState.PinRequired>(env2.session.state.value)
        assertEquals("p1", lock.profile.id)
    }

    @Test
    fun rejectedNewClientFallsBackToLastWorking() = runTest {
        val env = TestEnv()
        // a previous successful login stored "client-old" as last working
        env.serveCredentials(clientId = "client-old", sha = "2".repeat(40))
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env.session.login("me@example.invalid", "pw".toCharArray())
        env.session.logout()

        // the artifacts repo now publishes a client the service rejects
        env.serveCredentials(clientId = "client-new")
        env.clientProfiles.refreshNow()
        env.on("/auth/v1/token") { req ->
            val auth = req.headers[HttpHeaders.Authorization]!!
            val usesOld = auth == "Basic " + java.util.Base64.getEncoder().encodeToString("client-old:secret-client-old".toByteArray())
            if (usesOld) respond(tokenJson(), HttpStatusCode.OK, io.ktor.http.headersOf(HttpHeaders.ContentType, "application/json"))
            else respond("""{"error":"invalid_client"}""", HttpStatusCode.Unauthorized, io.ktor.http.headersOf(HttpHeaders.ContentType, "application/json"))
        }

        env.session.login("me@example.invalid", "pw".toCharArray())
        assertIs<SessionState.SignedIn>(env.session.state.value)
        assertEquals("client-old", env.clientProfiles.status.value.activeClientId)
    }

    @Test
    fun fetchFailureUsesCachedCredentials() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env.session.login("me@example.invalid", "pw".toCharArray())

        env.json("/repos/crunchy-labs/artifacts/commits", "{}", HttpStatusCode.ServiceUnavailable)
        val candidates = env.clientProfiles.candidates(forceRefresh = true)
        assertEquals("client-new", candidates.first().clientId)
        assertEquals(SHA_NEW, candidates.first().commitSha)
    }

    @Test
    fun invalidCredentialsPropagate() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", """{"code":"auth.obtain_access_token.invalid_credentials"}""", HttpStatusCode.Unauthorized)
        assertFailsWith<ApiException.InvalidCredentials> { env.session.login("x@example.invalid", "bad".toCharArray()) }
        assertNull(env.secrets.read("session"))
    }

    @Test
    fun overrideOnlyInDebugBuilds() = runTest {
        val creds = ClientCredentials("ov-id", "ov-secret", "1.0", "1")
        val debugEnv = TestEnv(debug = true)
        debugEnv.clientProfiles.setOverride(creds)
        assertEquals(CredentialSource.Override, debugEnv.clientProfiles.candidates().single().source)
        assertFalse(debugEnv.secrets.read("client_override")!!.decodeToString().isEmpty())

        val releaseEnv = TestEnv(debug = false)
        releaseEnv.serveCredentials()
        releaseEnv.clientProfiles.setOverride(creds)
        assertNull(releaseEnv.secrets.read("client_override"))
        assertEquals(CredentialSource.Network, releaseEnv.clientProfiles.candidates().first().source)
    }

    @Test
    fun restoreRefreshesStoredSessionAndOfflineRestoreStaysSignedIn() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env.session.login("me@example.invalid", "pw".toCharArray())
        val storedBytes = env.secrets.read("session")!!

        // new process, same storage, offline
        val env2 = TestEnv()
        env2.secrets.write("session", storedBytes)
        env2.serveCredentials()
        env2.clientProfiles.candidates() // credentials cached
        env2.offline = true
        env2.session.restore()
        assertIs<SessionState.SignedIn>(env2.session.state.value)

        env2.offline = false
        env2.json("/auth/v1/token", tokenJson(access = "a9", refresh = "r9"))
        env2.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env2.session.ensureRemoteSession()
        assertNotNull(env2.session.tokens.session.value)
        assertTrue(env2.secrets.read("session")!!.decodeToString().contains("r9"), "rotated refresh token persisted")
    }

    @Test
    fun expiredRefreshSignsOut() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env.session.login("me@example.invalid", "pw".toCharArray())

        env.json("/content/v2/discover/browse", "{}", HttpStatusCode.Unauthorized)
        env.json("/auth/v1/token", """{"error":"invalid_grant"}""", HttpStatusCode.BadRequest)
        val last = env.remote.home().toList().last()
        assertIs<ApiException.SessionExpired>(last.error)
        assertEquals(SessionState.SignedOut(SignOutReason.SessionExpired), env.session.state.value)
        assertNull(env.secrets.read("session"))
    }

    @Test
    fun cacheIsScopedPerProfileAndClearedPerAccountOnLogout() = runTest {
        val env = TestEnv()
        val a1 = Owner(ACCOUNT, "p1")
        val a2 = Owner(ACCOUNT, "p2")
        val b1 = Owner("other-account", "p1")
        val feed = { t: String -> HomeFeed(emptyList(), emptyList(), emptyList(), listOf(dev.emil.hikari.core.model.SeriesSummary(t, t))) }
        env.cache.put(a1, "home", HomeFeed.serializer(), feed("A1"))
        env.cache.put(a2, "home", HomeFeed.serializer(), feed("A2"))
        env.cache.put(b1, "home", HomeFeed.serializer(), feed("B1"))
        env.prefs.setLastSeason(a1, "S", "T1")
        env.prefs.setLastSeason(b1, "S", "T9")

        assertEquals("A1", env.cache.get(a1, "home", HomeFeed.serializer())!!.popular.single().id)
        assertEquals("A2", env.cache.get(a2, "home", HomeFeed.serializer())!!.popular.single().id)

        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env.session.login("me@example.invalid", "pw".toCharArray())
        env.session.logout()

        assertNull(env.cache.get(a1, "home", HomeFeed.serializer()))
        assertNull(env.cache.get(a2, "home", HomeFeed.serializer()))
        assertEquals(0, env.prefs.countForAccount(ACCOUNT))
        assertEquals("B1", env.cache.get(b1, "home", HomeFeed.serializer())!!.popular.single().id, "other account untouched")
        assertEquals("T9", env.prefs.lastSeason(b1, "S"))
        assertNull(env.secrets.read("session"))
        assertTrue(env.prefs.deviceId().isNotEmpty(), "device id survives logout")
    }

    @Test
    fun homeEmitsCacheThenFreshAndStaleWithErrorWhenOffline() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env.json("/content/v2/discover/browse", """{"data":[${panel("SERIES0001", "Eins")},${panel("SERIES0002", "Zwei")}]}""")
        env.session.login("me@example.invalid", "pw".toCharArray())

        val first = env.remote.home().toList()
        assertNull(first[0].value)
        assertTrue(first[0].refreshing)
        assertEquals(listOf("SERIES0001", "SERIES0002"), first[1].value!!.hero.map { it.id })

        env.offline = true
        val second = env.remote.home().toList()
        assertEquals(2, second[0].value!!.hero.size, "cached value first")
        assertIs<ApiException.Offline>(second[1].error)
        assertEquals(2, second[1].value!!.hero.size, "stale value kept with error")
    }

    @Test
    fun profileSwitchShowsNothingFromPreviousProfile() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_TWO)
        env.json("/content/v2/discover/browse", """{"data":[${panel("SERIES0001", "Eins")}]}""")
        env.session.login("me@example.invalid", "pw".toCharArray())
        env.session.selectProfile(Profile("p1", "Eins"))
        env.remote.home().toList()

        env.json("/auth/v1/token", tokenJson(access = "a2", refresh = "r2", profile = "p2"))
        env.session.selectProfile(Profile("p2", "Zwei"))
        env.offline = true
        val snaps = env.remote.home().toList()
        assertTrue(snaps.all { it.value == null }, "p2 must not see p1's cached home")
        assertTrue(snaps.all { it.owner == Owner(ACCOUNT, "p2") })
    }

    private suspend fun signedInEnv(): TestEnv {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env.json("/content/v2/discover/browse", """{"data":[${panel("SERIES0001", "Eins")}]}""")
        env.session.login("me@example.invalid", "pw".toCharArray())
        return env
    }

    private fun watchlistJson(playhead: Int, neverWatched: Boolean) = """{"total":1,"data":[{"panel":{"id":"EP000001","type":"episode",
        |"title":"Folge","episode_metadata":{"series_id":"SERIES0007","series_title":"Sieben","season_id":"S1","episode":"3","duration_ms":1400000}},
        |"playhead":$playhead,"fully_watched":false,"never_watched":$neverWatched}]}""".trimMargin()

    @Test
    fun forbiddenHistoryFallsBackToWatchlistPlayheads() = runTest {
        val env = signedInEnv()
        env.json("/content/v2/$ACCOUNT/watch-history", """{"code":"access.forbidden"}""", HttpStatusCode.Forbidden)
        env.json("/content/v2/discover/$ACCOUNT/watchlist", watchlistJson(playhead = 600, neverWatched = false))
        env.json("/content/v2/cms/objects/SERIES0007", """{"data":[{"id":"SERIES0007","type":"series","title":"Sieben","series_metadata":{"episode_count":12}}]}""")

        val feed = env.remote.home().toList().last().value!!
        assertEquals(listOf("EP000001"), feed.continueWatching.map { it.episode.id })
        assertEquals(600, feed.continueWatching.single().playhead.positionSeconds)
        assertTrue(feed.failures.isEmpty(), "fallback worked, nothing to report")
        assertEquals(12, feed.watchlist.single().episodeCount)
        assertEquals(listOf("SERIES0001"), feed.hero.map { it.id }, "rest of the page intact")
    }

    @Test
    fun forbiddenHistoryWithoutFallbackHidesSectionOnly() = runTest {
        val env = signedInEnv()
        env.json("/content/v2/$ACCOUNT/watch-history", """{"code":"access.forbidden"}""", HttpStatusCode.Forbidden)
        env.json("/content/v2/discover/$ACCOUNT/watchlist", watchlistJson(playhead = 0, neverWatched = true))
        val snap = env.remote.home().toList().last()
        assertNull(snap.error, "page itself is fine")
        val feed = snap.value!!
        assertTrue(feed.continueWatching.isEmpty())
        assertNull(feed.failureOf(HomeSection.ContinueWatching), "403 = not available → hidden, no error card")
        assertEquals(1, feed.watchlist.size)
    }

    @Test
    fun transientHistoryFailureIsReportedPerSection() = runTest {
        val env = signedInEnv()
        env.json("/content/v2/$ACCOUNT/watch-history", "oops", HttpStatusCode.BadGateway)
        env.json("/content/v2/discover/$ACCOUNT/watchlist", """{"data":[]}""")
        val feed = env.remote.home().toList().last().value!!
        assertEquals(FailureKind.Server, feed.failureOf(HomeSection.ContinueWatching))
        assertNull(feed.failureOf(HomeSection.Popular))
        assertEquals(1, feed.hero.size)
    }

    @Test
    fun forbiddenPlayheadsStillShowEpisodes() = runTest {
        val env = signedInEnv()
        env.json("/content/v2/cms/seasons/S1/episodes", """{"data":[{"id":"EP000001","title":"Eins","series_id":"SERIES0007","season_id":"S1","sequence_number":1}]}""")
        env.json("/content/v2/$ACCOUNT/playheads", """{"code":"access.forbidden"}""", HttpStatusCode.Forbidden)
        val snap = env.remote.episodes("SERIES0007", "S1").toList().last()
        assertNull(snap.error)
        assertEquals(1, snap.value!!.episodes.size)
        assertTrue(snap.value!!.playheads.isEmpty())
    }

    @Test
    fun demoUsesSeparateOwnerAndSimulatedOffline() = runTest {
        val env = TestEnv()
        val ok = env.demo.home().toList().last()
        assertEquals(Owner.Demo, ok.owner)
        assertTrue(ok.value!!.hero.isNotEmpty())
        assertTrue(ok.value!!.continueWatching.isNotEmpty())

        env.demo.simulateOffline.value = true
        assertIs<ApiException.Offline>(env.demo.home().toList().last().error)
        assertTrue(env.requests.isEmpty(), "demo never touches the network")
    }
}
