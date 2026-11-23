package dev.emil.hikari.core.api

import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException

class CrunchyrollApiTest {
    private val server = MockServer()
    private val http = createHikariHttpClient(server.engine)
    private val persistence = RecordingPersistence()
    private val tokens = TokenManager(AuthApi(http), { testDevice }, persistence)
    private val recorded = mutableListOf<Pair<String, List<String>>>()
    private val recorder = object : ResponseShapeRecorder {
        override val enabled = true
        override fun record(endpoint: String, status: Int, shape: List<String>) { recorded += endpoint to shape }
    }
    private val api = CrunchyrollApi(http, tokens, { ApiConfig(locale = "de-DE") }, recorder)

    @BeforeTest
    fun signIn() = runTest {
        tokens.install(
            TokenGrant(AccessToken("access-1"), RefreshToken("refresh-1"), 300, ACCOUNT, "profile-a", "DE"),
            testClient,
        )
    }

    @Test
    fun catalogueRequestsCarryBearerTvAgentAndLocale() = runTest {
        server.onJson("/content/v2/discover/browse", Fixtures.browse)
        api.browse()
        val req = server.requests.single()
        assertEquals("Bearer access-1", req.headers[HttpHeaders.Authorization])
        assertEquals(testClient.tvUserAgent, req.headers[HttpHeaders.UserAgent])
        assertEquals("de-DE", req.url.parameters["locale"])
        assertEquals("popularity", req.url.parameters["sort_by"])
    }

    @Test
    fun browseParsesSeriesAndSkipsOtherTypes() = runTest {
        server.onJson("/content/v2/discover/browse", Fixtures.browse)
        val list = api.browse()
        assertEquals(listOf("SERIES0001", "SERIES0002"), list.map { it.id })
        val first = list.first()
        assertEquals("Sternenpfad", first.title)
        assertEquals(24, first.episodeCount)
        assertTrue(first.isSimulcast)
        assertEquals("https://img.example.invalid/poster_tall-600.jpg", first.posterTall.best(500))
        assertEquals("https://img.example.invalid/poster_wide-1280.jpg", first.posterWide.best(2000))
    }

    @Test
    fun searchPrefersSeriesGroup() = runTest {
        server.onJson("/content/v2/discover/search", Fixtures.search)
        val result = api.search("stern")
        assertEquals(listOf("SERIES0001", "SERIES0003"), result.map { it.id })
        assertEquals("stern", server.requests.single().url.parameters["q"])
    }

    @Test
    fun emptySearch() = runTest {
        server.onJson("/content/v2/discover/search", Fixtures.searchEmpty)
        assertTrue(api.search("zzz").isEmpty())
    }

    @Test
    fun seriesSeasonsEpisodes() = runTest {
        server.onJson("/content/v2/cms/series/SERIES0001", Fixtures.series)
        server.onJson("/content/v2/cms/series/SERIES0001/seasons", Fixtures.seasons)
        server.onJson("/content/v2/cms/seasons/SEASON0001/episodes", Fixtures.episodes)

        val detail = api.series("SERIES0001")
        assertEquals("Eine lange Beschreibung.", detail.summary.description)
        assertEquals(2024, detail.launchYear)

        val seasons = api.seasons("SERIES0001")
        assertEquals(listOf("SEASON0001", "SEASON0002"), seasons.map { it.id })
        assertEquals("SERIES0001", seasons.first().seriesId, "missing series_id is filled in")
        assertTrue(seasons.first().isDubbed)

        val episodes = api.episodes("SEASON0001")
        assertEquals(listOf("EPISODE001", "EPISODE002"), episodes.map { it.id })
        assertTrue(episodes.first().thumbnail.isEmpty)
        assertEquals("2", episodes[1].episodeNumber)
        assertEquals(1_420_000, episodes[1].durationMs)
    }

    @Test
    fun playheadsUseAccountPathAndMapProgress() = runTest {
        server.onJson("/content/v2/$ACCOUNT/playheads", Fixtures.playheads)
        val map = api.playheads(listOf("EPISODE001", "EPISODE002"))
        assertEquals("EPISODE001,EPISODE002", server.requests.single().url.parameters["content_ids"])
        assertTrue(map.getValue("EPISODE001").fullyWatched)
        assertEquals(0.5f, map.getValue("EPISODE002").progress(1_420_000))
    }

    @Test
    fun watchlistResolvesEpisodePanelsToSeries() = runTest {
        server.onJson("/content/v2/discover/$ACCOUNT/watchlist", Fixtures.watchlist)
        val items = api.watchlist()
        assertEquals(listOf("SERIES0002", "SERIES0003"), items.map { it.seriesId })
        assertEquals("Laternenstadt", items.first().seriesTitle)
        assertEquals(420, items.first().playhead?.positionSeconds)
        assertFalse(items.first().neverWatched)
        assertNull(items[1].episode)
    }

    @Test
    fun historyKeepsEntriesWithPanels() = runTest {
        server.onJson("/content/v2/$ACCOUNT/watch-history", Fixtures.history)
        val items = api.watchHistory()
        val params = server.requests.single().url.parameters
        assertEquals("1", params["page"])
        assertEquals("30", params["page_size"])
        assertEquals("de-DE", params["locale"])
        assertEquals(1, items.size)
        assertEquals("SERIES0004", items.single().episode.seriesId)
        assertEquals(300, items.single().playhead.positionSeconds)
    }

    @Test
    fun cmsObjectsParseNestedSeriesMetadata() = runTest {
        server.onJson("/content/v2/cms/objects/SERIES0002,SERIES0003", Fixtures.cmsObjects)
        val list = api.seriesBatch(listOf("SERIES0002", "SERIES0003"))
        assertEquals(listOf("SERIES0002", "SERIES0003"), list.map { it.id })
        assertEquals(24, list.first().episodeCount, "episode_count lives in series_metadata")
        assertEquals(2, list.first().seasonCount)
        assertTrue(list.first().posterTall.best(300) != null)
    }

    @Test
    fun watchlistMutations() = runTest {
        server.onJson("/content/v2/$ACCOUNT/watchlist", Fixtures.watchlistStatusPresent)
        assertTrue(api.isInWatchlist("SERIES0001"))
        server.onJson("/content/v2/$ACCOUNT/watchlist", Fixtures.watchlistStatusAbsent)
        assertFalse(api.isInWatchlist("SERIES0001"))

        server.on("/content/v2/$ACCOUNT/watchlist") { json("{}") }
        api.addToWatchlist("SERIES0001")
        val post = server.requests.last()
        assertEquals(HttpMethod.Post, post.method)
        assertTrue(post.body.toString().isNotEmpty())

        server.on("/content/v2/$ACCOUNT/watchlist/SERIES0001") { json("", HttpStatusCode.NoContent) }
        api.removeFromWatchlist("SERIES0001")
        assertEquals(HttpMethod.Delete, server.requests.last().method)
    }

    @Test
    fun profilesMapAvatarsSafely() = runTest {
        server.onJson("/accounts/v1/me/multiprofile", Fixtures.profiles)
        val profiles = api.profiles()
        assertEquals("https://static.crunchyroll.com/assets/avatar/170x170/0001-test-avatar.png", profiles[0].avatarUrl)
        assertNull(profiles[1].avatarUrl, "path traversal in avatar name is rejected")
        assertTrue(profiles[0].isPinProtected)
        assertFalse(profiles[1].isPinProtected)
        assertEquals("ja-JP", profiles[0].preferredAudioLocale)
        assertNull(profiles[1].preferredAudioLocale, "malformed locale ignored")
        assertNull(server.requests.single().url.parameters["locale"])
    }

    @Test
    fun errorMapping() = runTest {
        server.onJson("/content/v2/cms/series/NOPE000001", """{"code":"not_found"}""", HttpStatusCode.NotFound)
        assertFailsWith<ApiException.NotFound> { api.series("NOPE000001") }

        server.onJson("/content/v2/discover/browse", "oops", HttpStatusCode.InternalServerError)
        assertFailsWith<ApiException.Server> { api.browse() }

        server.onJson("/content/v2/discover/browse", "{not json")
        assertFailsWith<ApiException.Decoding> { api.browse() }

        server.onJson("/content/v2/discover/browse", "{}", HttpStatusCode.Forbidden)
        assertFailsWith<ApiException.Forbidden> { api.browse() }
    }

    @Test
    fun emptySeriesListIsNotFound() = runTest {
        server.onJson("/content/v2/cms/series/SERIES0001", """{"total":0,"data":[]}""")
        assertFailsWith<ApiException.NotFound> { api.series("SERIES0001") }
    }

    @Test
    fun offlineIsMapped() = runTest {
        server.on("/content/v2/discover/browse") { throw IOException("Unable to resolve host") }
        assertFailsWith<ApiException.Offline> { api.browse() }
    }

    @Test
    fun unauthorizedTriggersOneRefreshAndRetry() = runTest {
        var calls = 0
        server.on("/content/v2/discover/browse") {
            calls++
            if (it.headers[HttpHeaders.Authorization] == "Bearer access-1") json("{}", HttpStatusCode.Unauthorized)
            else json(Fixtures.browse)
        }
        server.onJson("/auth/v1/token", tokenJson(access = "access-2", refresh = "refresh-2"))

        assertEquals(2, api.browse().size)
        assertEquals(2, calls)
        assertEquals(1, server.count("/auth/v1/token"))
        assertEquals("refresh-2", persistence.stored.last().refreshToken.reveal())
    }

    @Test
    fun persistentUnauthorizedAfterRefreshFails() = runTest {
        server.onJson("/content/v2/discover/browse", "{}", HttpStatusCode.Unauthorized)
        server.onJson("/auth/v1/token", tokenJson(access = "access-2"))
        assertFailsWith<ApiException.Unauthorized> { api.browse() }
        assertEquals(1, server.count("/auth/v1/token"))
    }

    @Test
    fun refreshRejectedEndsSession() = runTest {
        server.onJson("/content/v2/discover/browse", "{}", HttpStatusCode.Unauthorized)
        server.onJson("/auth/v1/token", """{"error":"invalid_grant"}""", HttpStatusCode.Unauthorized)
        assertFailsWith<ApiException.SessionExpired> { api.browse() }
        assertNull(tokens.session.value)
        assertEquals(listOf(ApiException.SessionExpired.Reason.RefreshRejected), persistence.invalidated)
    }

    @Test
    fun errorShapesIncludeCodesButNoIdsOrTokens() = runTest {
        server.onJson(
            "/content/v2/$ACCOUNT/watch-history",
            """{"code":"access.forbidden","type":"forbidden","context":[{"field":"8f3c2a10-1111-2222-3333-444455556666","code":"Bearer abc.def"}]}""",
            HttpStatusCode.Forbidden,
        )
        assertFailsWith<ApiException.Forbidden> { api.watchHistory() }
        val (endpoint, shape) = recorded.single()
        assertEquals("/content/v2/{id}/watch-history", endpoint)
        assertTrue("$.code: string = \"access.forbidden\"" in shape, shape.joinToString("\n"))
        assertTrue("$.type: string = \"forbidden\"" in shape)
        val joined = shape.joinToString("\n")
        assertFalse(joined.contains("8f3c2a10"))
        assertFalse(joined.contains("Bearer"))
        assertTrue("$.context[].code: string" in shape, "unsafe code value is dropped, key stays")
    }

    @Test
    fun successShapesNeverIncludeValuesEvenForCodeKeys() = runTest {
        server.onJson("/content/v2/discover/browse", """{"data":[],"code":"secret-ish","type":"series"}""")
        api.browse()
        val joined = recorded.single().second.joinToString("\n")
        assertFalse(joined.contains("secret-ish"))
        assertFalse(joined.contains("= "))
    }

    @Test
    fun nonJsonErrorIsRecordedWithoutBody() = runTest {
        server.on("/content/v2/discover/browse") {
            respond("<html>blocked</html>", HttpStatusCode.Forbidden, io.ktor.http.headersOf(HttpHeaders.ContentType, "text/html"))
        }
        assertFailsWith<ApiException.Forbidden> { api.browse() }
        val line = recorded.single().second.single()
        assertTrue(line.startsWith("(kein JSON"), line)
        assertFalse(line.contains("blocked"))
    }

    @Test
    fun debugProbeFillsPlaceholdersAndReportsStatus() = runTest {
        server.onJson("/content/v2/$ACCOUNT/watch-history", """{"code":"access.forbidden"}""", HttpStatusCode.Forbidden)
        val status = api.debugProbe("history", "/content/v2/{account}/watch-history", listOf("page" to "1"), sendTvAgent = false)
        assertEquals(403, status)
        val req = server.requests.single()
        assertNull(req.headers[HttpHeaders.UserAgent]?.takeIf { it.startsWith("Crunchyroll/") })
        assertEquals("[history] /content/v2/{id}/watch-history", recorded.single().first)
    }

    @Test
    fun shapeRecorderGetsStructureOnlyAndNeverAuth() = runTest {
        server.onJson("/content/v2/cms/series/SERIES0001", Fixtures.series)
        server.onJson("/auth/v1/token", tokenJson())
        api.series("SERIES0001")
        tokens.switchProfile("profile-a")

        val (endpoint, shape) = recorded.single()
        assertEquals("/content/v2/cms/series/{id}", endpoint)
        assertTrue("$.data[].title: string" in shape)
        assertTrue("$.data[].series_launch_year: number" in shape)
        val joined = shape.joinToString("\n")
        listOf("Sternenpfad", "Beispielstudio", "2024", "https://", "SERIES0001", "Abenteuer").forEach {
            assertFalse(joined.contains(it), "value '$it' leaked into shape")
        }
    }
}
