package dev.emil.hikari.core.api

import dev.emil.hikari.core.api.playback.LicenseCodec
import dev.emil.hikari.core.api.playback.PlaybackApi
import dev.emil.hikari.core.api.playback.SkipType
import dev.emil.hikari.core.api.playback.VideoToken
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.io.encoding.Base64
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest

/** Invented play response shaped like `/playback/v3/{id}/tv/android_tv/play`. */
private val PLAY_JSON = """{"assetId":1,"audioLocale":"ja-JP","bifs":"x","burnedInLocale":"",
    |"captions":{},"hardSubs":{"de-DE":{"hlang":"de-DE","url":"https://cdn.example.invalid/hs-de.mpd","quality":"adaptive"},
    |"xx":{"hlang":"xx","url":"http://insecure.example.invalid/x.mpd"}},
    |"playbackType":"on_demand","session":{"renewSeconds":20,"noNetworkRetryIntervalSeconds":5,"noNetworkTimeoutSeconds":30,
    |"maximumPauseSeconds":900,"endOfVideoUnloadSeconds":30,"sessionExpirationSeconds":3600,"usesStreamLimits":true},
    |"subtitles":{"de-DE":{"format":"ass","language":"de-DE","url":"https://cdn.example.invalid/de.ass"},
    |"none":{"format":"","language":"none","url":""}},"token":"video-token-1","url":"https://cdn.example.invalid/main.mpd",
    |"versions":[{"audio_locale":"ja-JP","guid":"EPISODE001","is_premium_only":true,"media_guid":"M1","original":true,"season_guid":"S","variant":""},
    |{"audio_locale":"de-DE","guid":"EPISODE001DE","media_guid":"M2","original":false}],
    |"drm":{"name":"widevine","drmUrl":"https://license.example.invalid/widevine"}}""".trimMargin()

class PlaybackApiTest {
    private val server = MockServer()
    private val http = createHikariHttpClient(server.engine)
    private val tokens = TokenManager(AuthApi(http), { testDevice }, RecordingPersistence())
    private val api = PlaybackApi(
        http, tokens, { ApiConfig(locale = "de-DE", preferredAudioLocale = "ja-JP") },
        staticBase = "https://static.example.invalid",
    )

    @BeforeTest
    fun signIn() = runTest {
        tokens.install(TokenGrant(AccessToken("access-1"), RefreshToken("refresh-1"), 300, ACCOUNT, "profile-a", "DE"), testClient)
    }

    @Test
    fun playUsesTvIdentityAndParsesLease() = runTest {
        server.onJson("/playback/v3/EPISODE001/tv/android_tv/play", PLAY_JSON)
        val info = api.play("EPISODE001")

        val req = server.requests.single()
        assertEquals("Bearer access-1", req.headers[HttpHeaders.Authorization])
        assertEquals(testClient.tvUserAgent, req.headers[HttpHeaders.UserAgent], "same ClientProfile as sign-in")
        assertEquals("video-token-1", info.token.reveal())
        assertEquals(mapOf("de-DE" to "https://cdn.example.invalid/hs-de.mpd"), info.hardSubs, "insecure URLs dropped")
        assertEquals(listOf("de-DE"), info.softSubs.map { it.locale })
        assertEquals(listOf("EPISODE001", "EPISODE001DE"), info.versions.map { it.guid })
        assertTrue(info.versions.first().original)
        assertEquals(20, info.session.renewSeconds)
        assertEquals(900, info.session.maximumPauseSeconds)
        assertEquals("https://license.example.invalid/widevine", info.drmUrl)
        assertEquals(ACCOUNT, info.accountId)
        val text = info.toString()
        assertFalse(text.contains("video-token-1") || text.contains("https://"), text)
    }

    @Test
    fun manifestUrlCarriesAccountAndPlaybackGuid() = runTest {
        server.onJson("/playback/v3/EPISODE001/tv/android_tv/play", PLAY_JSON)
        val info = api.play("EPISODE001")
        val url = api.manifestUrl(info)
        assertTrue(url.startsWith("https://cdn.example.invalid/main.mpd?"), url)
        assertTrue(url.contains("accountid=$ACCOUNT"))
        assertTrue(url.contains("playbackGuid=video-token-1"))
        assertTrue(api.manifestUrl(info, info.hardSubs.getValue("de-DE")).contains("hs-de.mpd"))
    }

    @Test
    fun missingFieldsDegradeToDefaults() = runTest {
        server.onJson("/playback/v3/E2/tv/android_tv/play", """{"url":"https://cdn.example.invalid/m.mpd","token":"t"}""")
        val info = api.play("E2")
        assertTrue(info.hardSubs.isEmpty() && info.versions.isEmpty())
        assertEquals(60, info.session.renewSeconds)
        assertEquals(600, info.session.maximumPauseSeconds, "missing max pause → conservative default")
        assertNull(info.drmUrl)
    }

    @Test
    fun playWithoutUrlOrTokenIsDecodingError() = runTest {
        server.onJson("/playback/v3/E3/tv/android_tv/play", """{"url":"","token":""}""")
        assertFailsWith<ApiException.Decoding> { api.play("E3") }
    }

    @Test
    fun playErrorsAreMapped() = runTest {
        server.onJson("/playback/v3/E4/tv/android_tv/play",
            """{"error":"TOO_MANY_ACTIVE_STREAMS","activeStreams":[{"token":"other-device-token"}]}""", HttpStatusCode(420, "x"))
        val e = assertFailsWith<ApiException.TooManyStreams> { api.play("E4") }
        assertFalse(e.toString().contains("other-device-token"))

        server.onJson("/playback/v3/E5/tv/android_tv/play", """{"code":"40016","message":"Outdated Token"}""", HttpStatusCode.BadRequest)
        assertFailsWith<ApiException.OutdatedToken> { api.play("E5") }

        server.onJson("/playback/v3/E6/tv/android_tv/play", """{"code":"playback.not_entitled"}""", HttpStatusCode.Forbidden)
        assertFailsWith<ApiException.Forbidden> { api.play("E6") }
        assertTrue(server.requests.none { it.method == HttpMethod.Delete }, "never touches other streams")
    }

    @Test
    fun keepAliveSendsPatchWithQueryAndMultipartPosition() = runTest {
        server.onJson("/playback/v3/EPISODE001/tv/android_tv/play", PLAY_JSON)
        val info = api.play("EPISODE001")
        server.on("/playback/v1/token/EPISODE001/video-token-1/keepAlive") { json("{}") }
        api.keepAlive(info, 123)
        val req = server.requests.last()
        assertEquals(HttpMethod.Patch, req.method)
        assertEquals("123", req.url.parameters["playhead"])
        val body = req.body.toByteArray().decodeToString()
        assertTrue(body.contains("name=\"position\"") && body.contains("123"), body)
        assertEquals(testClient.tvUserAgent, req.headers[HttpHeaders.UserAgent])
    }

    @Test
    fun releaseDeletesOnlyOwnTokenAndToleratesGone() = runTest {
        server.onJson("/playback/v3/EPISODE001/tv/android_tv/play", PLAY_JSON)
        val info = api.play("EPISODE001")
        server.on("/playback/v1/token/EPISODE001/video-token-1") { json("", HttpStatusCode.NoContent) }
        api.release(info)
        assertEquals(HttpMethod.Delete, server.requests.last().method)

        server.on("/playback/v1/token/EPISODE001/video-token-1") { json("", HttpStatusCode.NotFound) }
        api.release(info) // already gone → fine

        val foreign = info.copy(accountId = "someone-else")
        val before = server.requests.size
        api.release(foreign)
        assertEquals(before, server.requests.size, "lease of another account is never released")
    }

    @Test
    fun licenseSendsHeadersAndAcceptsBinaryAndJsonEnvelope() = runTest {
        server.onJson("/playback/v3/EPISODE001/tv/android_tv/play", PLAY_JSON)
        val info = api.play("EPISODE001")
        val license = byteArrayOf(0x08, 0x02, 0x12, 0x00, 0x7B)
        server.on("/widevine") {
            respond(license, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/octet-stream"))
        }
        assertContentEquals(license, api.license(byteArrayOf(1, 2, 3), info))
        val req = server.requests.last()
        assertEquals(HttpMethod.Post, req.method)
        assertEquals("EPISODE001", req.headers["X-Cr-Content-Id"])
        assertEquals("video-token-1", req.headers["X-Cr-Video-Token"])
        assertEquals("Bearer access-1", req.headers[HttpHeaders.Authorization])
        assertContentEquals(byteArrayOf(1, 2, 3), req.body.toByteArray())

        server.onJson("/widevine", """{"status":"OK","license":"${Base64.encode(license)}","service_version_info":{}}""")
        assertContentEquals(license, api.license(byteArrayOf(1), info))

        server.onJson("/widevine", """{"status":"OK"}""")
        assertFailsWith<ApiException.Decoding> { api.license(byteArrayOf(1), info) }

        server.onJson("/widevine", """{"error":"invalid video token"}""", HttpStatusCode.Forbidden)
        assertFailsWith<ApiException.Forbidden> { api.license(byteArrayOf(1), info) }
    }

    @Test
    fun licenseCodecEdgeCases() {
        val bin = "{binary-looking".encodeToByteArray()
        assertContentEquals(bin, LicenseCodec.decode(bin, "application/octet-stream"), "not JSON → raw bytes")
        assertFailsWith<ApiException.Decoding> { LicenseCodec.decode(ByteArray(0), null) }
        assertFailsWith<ApiException.Decoding> { LicenseCodec.decode("""{"license":"%%%"}""".encodeToByteArray(), "application/json") }
    }

    @Test
    fun skipEventsParsedAndValidated() = runTest {
        server.onJson("/skip-events/production/EPISODE001.json", """{"mediaId":"x",
            |"recap":{"start":0,"end":45.5,"type":"recap"},"intro":{"start":90.2,"end":180.2,"type":"intro"},
            |"credits":{"start":1300,"end":1390},"preview":{"start":1390,"end":1380},"bogus":{"start":1,"end":2}}""".trimMargin())
        val ev = api.skipEvents("EPISODE001")
        assertEquals(listOf(SkipType.Recap, SkipType.Intro, SkipType.Credits), ev.segments.map { it.type }, "decreasing preview dropped")
        assertEquals(90_200, ev.of(SkipType.Intro)!!.startMs)
        assertEquals(1_300_000, ev.creditsStartMs)
        assertNull(server.requests.single().headers[HttpHeaders.Authorization], "public endpoint, no auth")
    }

    @Test
    fun skipEventsFallBackToLegacyAndNeverThrow() = runTest {
        server.onJson("/skip-events/production/E7.json", "<Error>NoSuchKey</Error>", HttpStatusCode.Forbidden)
        server.onJson("/datalab-intro-v2/E7.json", """{"media_id":"x","startTime":10.0,"endTime":95.5,"duration":85.5}""")
        assertEquals(10_000, api.skipEvents("E7").of(SkipType.Intro)!!.startMs)

        server.onJson("/skip-events/production/E8.json", """{"intro":{"start":"abc","end":null}}""")
        server.onJson("/datalab-intro-v2/E8.json", "not json")
        assertTrue(api.skipEvents("E8").segments.isEmpty(), "broken data → no segments, no guessing")

        server.on("/skip-events/production/E9.json") { delay(20_000); json("{}") }
        server.on("/datalab-intro-v2/E9.json") { throw kotlinx.io.IOException("offline") }
        assertTrue(api.skipEvents("E9").segments.isEmpty(), "timeout/offline never blocks")
    }

    @Test
    fun upNextReturnsNextEpisodeOfSameSeriesOrNull() = runTest {
        val panel = { id: String, series: String ->
            """{"id":"$id","type":"episode","title":"Folge","episode_metadata":{"series_id":"$series","season_id":"S1","episode":"2","duration_ms":1400000}}"""
        }
        server.onJson("/content/v2/discover/up_next/EPISODE001", """{"total":1,"data":[{"panel":${panel("EPISODE002", "SERIES1")},"playhead":30,"fully_watched":false,"never_watched":false,"shortcut":false}],"meta":{}}""")
        val next = api.upNext("EPISODE001", "SERIES1")!!
        assertEquals("EPISODE002", next.episode.id)
        assertEquals(30, next.playhead!!.positionSeconds)
        assertEquals("ja-JP", server.requests.last().url.parameters["preferred_audio_language"])

        server.onJson("/content/v2/discover/up_next/EPISODE009", """{"total":0,"data":[]}""")
        assertNull(api.upNext("EPISODE009", "SERIES1"), "final episode")

        server.onJson("/content/v2/discover/up_next/EPISODE003", """{"data":[{"panel":${panel("OTHER01", "OTHERSERIES")}}]}""")
        assertNull(api.upNext("EPISODE003", "SERIES1"), "other series is not 'next'")

        server.onJson("/content/v2/discover/up_next/EPISODE004", "{}", HttpStatusCode.InternalServerError)
        assertFailsWith<ApiException.Server> { api.upNext("EPISODE004", "SERIES1") }
    }

    @Test
    fun playheadIsPostedToAccount() = runTest {
        server.onJson("/content/v2/$ACCOUNT/playheads", "{}")
        api.setPlayhead("EPISODE001", 612)
        val req = server.requests.single()
        assertEquals(HttpMethod.Post, req.method)
        val body = req.body.toByteArray().decodeToString()
        assertTrue(body.contains("\"content_id\":\"EPISODE001\"") && body.contains("\"playhead\":612"), body)

        server.onJson("/content/v2/$ACCOUNT/playheads", "{}", HttpStatusCode.Forbidden)
        assertFailsWith<ApiException.Forbidden> { api.setPlayhead("EPISODE001", 1) }
    }

    @Test
    fun videoTokenIsRedacted() {
        assertEquals("VideoToken(***)", VideoToken("secret").toString())
    }
}
