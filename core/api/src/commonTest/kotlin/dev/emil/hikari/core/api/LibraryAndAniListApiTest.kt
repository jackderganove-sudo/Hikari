package dev.emil.hikari.core.api

import dev.emil.hikari.core.api.anilist.AniListApi
import dev.emil.hikari.core.api.anilist.AniListException
import dev.emil.hikari.core.api.anilist.AniListStatus
import dev.emil.hikari.core.api.anilist.AniListToken
import dev.emil.hikari.core.api.anilist.RelationType
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.BeforeTest
import io.ktor.client.engine.mock.respondError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

private fun historyEntry(id: String, series: String = "SERIES0001") = """{"id":"$id","parent_id":"$series","date_played":"2026-11-0${id.last()}T10:00:00Z",
    |"playhead":100,"fully_watched":false,"panel":{"id":"$id","type":"episode","title":"T","episode_metadata":{"series_id":"$series","season_id":"S1","episode":"1","duration_ms":1400000}}}""".trimMargin()

class LibraryAndAniListApiTest {
    private val server = MockServer()
    private val http = createHikariHttpClient(server.engine)
    private val tokens = TokenManager(AuthApi(http), { testDevice }, RecordingPersistence())
    private val api = CrunchyrollApi(http, tokens, { ApiConfig() })
    private val anilist = AniListApi(http, endpoint = "https://graphql.example.invalid/")

    @BeforeTest
    fun signIn() = runTest {
        tokens.install(TokenGrant(AccessToken("a"), RefreshToken("r"), 300, ACCOUNT, "p", "DE"), testClient)
    }

    @Test
    fun historyFollowsNextPageUntilEmpty() = runTest {
        server.on("/content/v2/$ACCOUNT/watch-history") { req ->
            when (req.url.parameters["page"]) {
                "1" -> json("""{"total":3,"data":[${historyEntry("E1")},${historyEntry("E2")}],"meta":{"next_page":"/content/v2/x/watch-history?page=2"}}""")
                "2" -> json("""{"total":3,"data":[${historyEntry("E3")}],"meta":{"next_page":""}}""")
                else -> json("""{"data":[],"meta":{}}""")
            }
        }
        val all = api.watchHistoryAll(pageSize = 2)
        assertEquals(listOf("E1", "E2", "E3"), all.map { it.episode.id })
        assertEquals(2, server.count("/content/v2/$ACCOUNT/watch-history"))
        assertEquals("2", server.requests.first().url.parameters["page_size"])
    }

    @Test
    fun historyUsesTheServicesNextPageQueryVerbatim() = runTest {
        server.on("/content/v2/$ACCOUNT/watch-history") { req ->
            when {
                req.url.parameters["page"] == "1" ->
                    json("""{"data":[${historyEntry("E1")}],"meta":{"next_page":"/content/v2/$ACCOUNT/watch-history?page_size=1&start=c%2Fur+sor"}}""")
                req.url.parameters["start"] == "c/ur sor" && req.url.parameters["page"] == null ->
                    json("""{"data":[${historyEntry("E2")}],"meta":{}}""")
                else -> respondError(HttpStatusCode.BadRequest)
            }
        }
        assertEquals(listOf("E1", "E2"), api.watchHistoryAll(pageSize = 1).map { it.episode.id })
    }

    @Test
    fun failingFollowUpPageKeepsLoadedHistory() = runTest {
        server.on("/content/v2/$ACCOUNT/watch-history") { req ->
            if (req.url.parameters["page"] == "1") json("""{"data":[${historyEntry("E1")}],"meta":{"next_page":"?page=2"}}""")
            else respond("""{"code":"content.get_watch_history_v2.format_invalid"}""", HttpStatusCode.BadRequest, headersOf("Content-Type", "application/json"))
        }
        assertEquals(listOf("E1"), api.watchHistoryAll().map { it.episode.id })
    }

    @Test
    fun historyStopsAtMaxPagesEvenIfServiceKeepsGoing() = runTest {
        server.onJson("/content/v2/$ACCOUNT/watch-history", """{"data":[${historyEntry("E1")}],"meta":{"next_page":"more"}}""")
        api.watchHistoryAll(pageSize = 1, maxPages = 3)
        assertEquals(3, server.count("/content/v2/$ACCOUNT/watch-history"))
    }

    @Test
    fun watchlistPagesWithStartOffset() = runTest {
        val entry = { s: String -> """{"panel":{"id":"$s","type":"series","title":"$s","series_metadata":{}}}""" }
        server.on("/content/v2/discover/$ACCOUNT/watchlist") { req ->
            when (req.url.parameters["start"]) {
                null -> json("""{"data":[${entry("SA")},${entry("SB")}]}""")
                "2" -> json("""{"data":[${entry("SC")}]}""")
                else -> json("""{"data":[]}""")
            }
        }
        assertEquals(listOf("SA", "SB", "SC"), api.watchlistAll(pageSize = 2).map { it.seriesId })
    }

    // ---- AniList ----

    private val mediaJson = """{"id":101,"title":{"romaji":"Hoshi no Michi","english":"Star Path","native":"星の道"},"synonyms":["SP"],
        |"format":"TV","episodes":12,"seasonYear":2024,"startDate":{"year":2024},"coverImage":{"medium":"https://img.example.invalid/c.jpg"},
        |"meanScore":81,"externalLinks":[{"site":"Crunchyroll","url":"https://www.crunchyroll.com/series/GABC123/star-path"},
        |{"site":"Official Site","url":"https://example.invalid"}],
        |"relations":{"edges":[{"relationType":"SEQUEL","node":{"id":102,"type":"ANIME","title":{"romaji":"Hoshi no Michi 2nd Season"},"synonyms":[],
        |"format":"TV","episodes":12,"seasonYear":2025,"externalLinks":[{"site":"Crunchyroll","url":"https://www.crunchyroll.com/de/series/GABC123"}]}},
        |{"relationType":"ADAPTATION","node":{"id":900,"type":"MANGA","title":{"romaji":"Manga"}}}]},
        |"mediaListEntry":{"status":"CURRENT","progress":4,"repeat":0,"score":8.5}}""".trimMargin()

    @Test
    fun searchParsesTitlesLinksRelationsAndEntry() = runTest {
        server.onJson("/", """{"data":{"Page":{"media":[$mediaJson]}}}""")
        val m = anilist.searchAnime(AniListToken("tok-secret"), "star path").single()
        assertEquals(101, m.id)
        assertEquals(setOf("GABC123"), m.crunchyrollSeriesIds)
        assertEquals(listOf(RelationType.SEQUEL), m.relations.map { it.type }, "manga relation dropped")
        assertEquals(setOf("GABC123"), m.relations.single().media.crunchyrollSeriesIds, "localized /de/series/ link parsed")
        assertEquals(AniListStatus.CURRENT, m.entry!!.status)
        assertEquals(4, m.entry!!.progress)
        val req = server.requests.single()
        assertEquals("Bearer tok-secret", req.headers[HttpHeaders.Authorization])
        val body = req.body.toByteArray().decodeToString()
        assertTrue(body.contains("\"search\":\"star path\"") && body.contains("externalLinks"), body)
    }

    @Test
    fun saveEntrySendsOnlyGivenFields() = runTest {
        server.onJson("/", """{"data":{"SaveMediaListEntry":{"status":"COMPLETED","progress":12,"repeat":0,"score":0}}}""")
        val e = anilist.saveEntry(AniListToken("t"), 101, progress = 12, status = AniListStatus.COMPLETED)
        assertEquals(AniListStatus.COMPLETED, e.status)
        val body = server.requests.single().body.toByteArray().decodeToString()
        assertTrue(body.contains("\"mediaId\":101") && body.contains("\"progress\":12") && body.contains("\"status\":\"COMPLETED\""))
        assertFalse(body.contains("\"repeat\""), "repeat not sent when null")
    }

    @Test
    fun rateLimitCarriesRetryAfterAndUnauthorizedIsDistinct() = runTest {
        server.on("/") { respond("{}", HttpStatusCode.TooManyRequests, headersOf("Retry-After", "37")) }
        val e = assertFailsWith<AniListException.RateLimited> { anilist.viewer(AniListToken("t")) }
        assertEquals(37, e.retryAfterSeconds)

        server.onJson("/", """{"errors":[{"message":"Invalid token","status":400}],"data":null}""", HttpStatusCode.BadRequest)
        assertFailsWith<AniListException.Unauthorized> { anilist.viewer(AniListToken("t")) }

        server.onJson("/", """{"errors":[{"message":"Unauthorized"}],"data":null}""")
        assertFailsWith<AniListException.Unauthorized> { anilist.viewer(AniListToken("t")) }
    }

    @Test
    fun tokenIsRedactedAndAbsentFromErrors() = runTest {
        assertEquals("AniListToken(***)", AniListToken("secret").toString())
        server.onJson("/", "{}", HttpStatusCode.InternalServerError)
        val e = assertFailsWith<AniListException.Failed> { anilist.viewer(AniListToken("secret")) }
        assertFalse(e.toString().contains("secret"))
    }

    @Test
    fun searchWithoutTokenSendsNoAuthorization() = runTest {
        server.onJson("/", """{"data":{"Page":{"media":[]}}}""")
        anilist.searchAnime(null, "x")
        assertNull(server.requests.single().headers[HttpHeaders.Authorization])
    }
}
