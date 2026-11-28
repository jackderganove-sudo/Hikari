package dev.emil.hikari.core.data

import dev.emil.hikari.core.data.library.ContinueDecision
import dev.emil.hikari.core.data.library.ContinueWatchingLogic
import dev.emil.hikari.core.data.library.LibraryHistoryEntry
import dev.emil.hikari.core.data.library.LibraryLogic
import dev.emil.hikari.core.data.library.LibraryRepository
import dev.emil.hikari.core.data.library.UpNextResult
import dev.emil.hikari.core.data.playback.ApplicationScope
import dev.emil.hikari.core.data.playback.ProgressRepository
import dev.emil.hikari.core.api.UpNextEntry
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.Playhead
import io.ktor.client.engine.mock.respond
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest

/**
 * Fixtures follow the structure recorded on a real account in the debug "API-Struktur" screen
 * (watch-history: data[].{date_played, fully_watched, playhead, panel.episode_metadata.{…, versions[]}}).
 * All IDs, titles and values are invented.
 */
private data class Ep(
    val id: String,
    val series: String,
    val seriesTitle: String,
    val number: Int,
    val durationSec: Int = 1440,
    val season: Int = 1,
    val audio: String = "ja-JP",
) {
    /** The original version's guid is the same for every dub of this episode. */
    val originalGuid get() = "$series-S${season}E$number-ja"
    val seasonId get() = "$series-SEASON$season-$audio"
}

private fun episodePanel(e: Ep, dubs: List<String> = listOf("ja-JP", "de-DE")) = """
{"id":"${e.id}","type":"episode","title":"Folge ${e.number}","description":"","slug_title":"f${e.number}","channel_id":"crunchyroll",
 "images":{"thumbnail":[[{"source":"https://img.example.invalid/${e.id}.jpg","width":640,"height":360,"type":"thumbnail"}]]},
 "episode_metadata":{"series_id":"${e.series}","series_title":"${e.seriesTitle}","season_id":"${e.seasonId}","season_number":${e.season},
  "season_sequence_number":${e.season},"season_title":"${e.seriesTitle}","season_display_number":"","episode":"${e.number}","episode_number":${e.number},
  "sequence_number":${e.number},"duration_ms":${e.durationSec * 1000},"audio_locale":"${e.audio}","is_premium_only":true,"is_dubbed":${e.audio != "ja-JP"},
  "is_subbed":true,"identifier":"${e.series}|S${e.season}|E${e.number}","episode_air_date":"2024-04-0${(e.number % 9) + 1}T15:00:00+09:00",
  "versions":[${dubs.joinToString(",") { a -> """{"audio_locale":"$a","guid":"${if (a == "ja-JP") e.originalGuid else "${e.series}-S${e.season}E${e.number}-$a"}","original":${a == "ja-JP"},"season_guid":"x","variant":"","roles":[],"media_guid":"m","is_premium_only":true}""" }}]}}
"""

private fun historyItem(e: Ep, playheadSec: Int, fully: Boolean, played: String) =
    """{"id":"${e.id}","parent_id":"${e.seasonId}","parent_type":"season","date_played":"$played","playhead":$playheadSec,"fully_watched":$fully,"panel":${episodePanel(e)}}"""

private fun upNextJson(e: Ep?, playheadSec: Int = 0, fully: Boolean = false, never: Boolean = true) =
    if (e == null) """{"total":0,"data":[]}"""
    else """{"total":1,"data":[{"panel":${episodePanel(e)},"playhead":$playheadSec,"fully_watched":$fully,"never_watched":$never}]}"""

class ContinueWatchingTest {
    // Re:Zero-like: an old, barely started double episode, later episodes fully watched (also as dub)
    private val rz1 = Ep("RZ01", "SER-RZ", "Re:Night", 1, durationSec = 5460)
    private val rz12 = Ep("RZ12", "SER-RZ", "Re:Night", 12)
    private val rz12de = Ep("RZ12DE", "SER-RZ", "Re:Night", 12, audio = "de-DE")
    private val rz13 = Ep("RZ13", "SER-RZ", "Re:Night", 13)
    // Classroom-like: episode 5 at 95 %, not flagged fully watched
    private val ce5 = Ep("CE05", "SER-CE", "Elite Room", 5)
    private val ce6 = Ep("CE06", "SER-CE", "Elite Room", 6)
    // Seirei-like: episodes 1–4 fully watched yesterday
    private val sg = (1..4).map { Ep("SG0$it", "SER-SG", "Spirit Tales", it) }
    private val sg5 = Ep("SG05", "SER-SG", "Spirit Tales", 5)
    // finished series
    private val fin12 = Ep("FN12", "SER-FN", "Done Show", 12)
    // started, nothing finished
    private val cl1 = Ep("CL01", "SER-CL", "Clev", 1)
    // every episode in five languages (history lists all versions)
    private val mfLangs = listOf("ja-JP", "de-DE", "en-US", "fr-FR", "es-419")
    private val mf = (1..3).flatMap { n -> mfLangs.map { a -> Ep("MF$n-$a", "SER-MF", "Misfit King", n, audio = a) } }

    private suspend fun env(): TestEnv {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env.session.login("me@example.invalid", "pw".toCharArray())
        val items = listOf(
            historyItem(sg[3], 1440, true, "2026-11-26T21:00:00Z"),
            historyItem(sg[2], 1440, true, "2026-11-26T20:30:00Z"),
            historyItem(sg[1], 1440, true, "2026-11-26T20:00:00Z"),
            historyItem(sg[0], 1440, true, "2026-11-26T19:30:00Z"),
            historyItem(rz12, 1440, true, "2026-11-24T20:00:00Z"),
            historyItem(rz12de, 1440, true, "2026-11-24T20:00:00Z"),
            historyItem(rz1, 40, false, "2026-11-24T10:00:00Z"),
            historyItem(ce5, 1368, false, "2026-11-23T20:00:00Z"),
            historyItem(cl1, 300, false, "2026-11-20T20:00:00Z"),
            historyItem(fin12, 1440, true, "2026-11-10T20:00:00Z"),
        ) + mf.map { historyItem(it, 1440, true, "2026-11-05T20:00:00Z") }
        env.json("/content/v2/$ACCOUNT/watch-history", """{"total":${items.size},"data":[${items.joinToString(",")}],"meta":{"next_page":"","prev_page":""}}""")
        // up_next by series ID: what the service suggests to continue with
        env.json("/content/v2/discover/up_next/SER-RZ", upNextJson(rz13))
        env.json("/content/v2/discover/up_next/SER-CE", upNextJson(ce5, 1368, fully = false, never = false))
        env.json("/content/v2/discover/up_next/CE05", upNextJson(ce6))
        env.json("/content/v2/discover/up_next/SER-SG", upNextJson(sg5))
        env.json("/content/v2/discover/up_next/SER-FN", upNextJson(null))
        env.json("/content/v2/discover/up_next/SER-CL", upNextJson(cl1, 300, fully = false, never = false))
        env.json("/content/v2/discover/up_next/SER-MF", upNextJson(null))
        env.json(
            "/content/v2/cms/objects/SER-SG,SER-RZ,SER-CE,SER-CL,SER-FN,SER-MF",
            """{"data":[${listOf("SER-SG" to 12, "SER-RZ" to 66, "SER-CE" to 12, "SER-CL" to 12, "SER-FN" to 12, "SER-MF" to 37)
                .joinToString(",") { (id, n) -> """{"id":"$id","type":"series","title":"$id","series_metadata":{"episode_count":$n}}""" }}]}""",
        )
        return env
    }

    @Test
    fun continueWatchingShowsOneCorrectCardPerUnfinishedSeriesNewestFirst() = runTest {
        val env = env()
        val feed = env.remote.home().toList().last().value!!
        val cards = feed.continueWatching

        assertEquals(listOf("SG05", "RZ13", "CE06", "CL01"), cards.map { it.episode.id }, "order = last watched; finished series hidden")
        // Seirei: all watched yesterday → next episode, empty bar
        assertTrue(cards[0].isNextEpisode && cards[0].progress == 0f)
        // Re:Zero: never the old barely started episode 1
        assertTrue(cards[1].isNextEpisode)
        // Classroom: 95 % counts as finished → episode 6
        assertTrue(cards[2].isNextEpisode)
        // Clevatess: resume with remaining time from the real duration (24 min − 5 min)
        assertFalse(cards[3].isNextEpisode)
        assertEquals(1440L - 300, cards[3].remainingSeconds)
        assertEquals(19, ((cards[3].remainingSeconds + 59) / 60).toInt())
    }

    @Test
    fun everyUnfinishedSeriesUnderGesehenAlsoAppearsUnderWeiterschauen() = runTest {
        val env = env()
        val cards = env.remote.home().toList().last().value!!.continueWatching
        val lib = LibraryRepository(env.session.api, env.session, env.cache, ProgressRepository(env.db.playheadDao()), ApplicationScope(backgroundScope))
        val history = lib.history().toList().last().value!!
        val watched = LibraryLogic.groupBySeries(history.entries, history.episodeCounts)

        val finished = setOf("SER-FN", "SER-MF") // up_next has nothing left for these
        val unfinished = watched.map { it.seriesId }.filterNot { it in finished }
        assertEquals(setOf("SER-SG", "SER-RZ", "SER-CE", "SER-CL"), unfinished.toSet())
        val continued = cards.map { it.episode.seriesId }
        unfinished.forEach { id -> assertTrue(id in continued, "$id is in Gesehen but missing in Weiterschauen") }
        assertEquals(continued.size, continued.distinct().size, "exactly one card per series")
    }

    @Test
    fun gesehenCountsEpisodesOnceAcrossDubsAndShowsStartedSeparately() = runTest {
        val env = env()
        val lib = LibraryRepository(env.session.api, env.session, env.cache, ProgressRepository(env.db.playheadDao()), ApplicationScope(backgroundScope))
        val history = lib.history().toList().last().value!!
        val watched = LibraryLogic.groupBySeries(history.entries, history.episodeCounts).associateBy { it.seriesId }

        assertEquals(3, watched.getValue("SER-MF").episodesWatched, "3 episodes in 5 languages = 3")
        assertEquals(37, watched.getValue("SER-MF").totalEpisodes)
        assertEquals(1, watched.getValue("SER-RZ").episodesWatched, "dub + original of episode 12 count once")
        assertEquals(1, watched.getValue("SER-RZ").episodesStarted)
        assertEquals(0, watched.getValue("SER-CL").episodesWatched)
        assertEquals(1, watched.getValue("SER-CL").episodesStarted, "started, not 0 seen")
        assertEquals(4, watched.getValue("SER-SG").episodesWatched)
        // Verlauf: one row per episode, not per language
        assertEquals(1, history.entries.count { it.episode.seriesId == "SER-RZ" && it.episode.episodeNumber == "12" })
        assertEquals(3, history.entries.count { it.episode.seriesId == "SER-MF" })
    }

    // ---- pure decisions ----

    private fun ep(id: String, series: String = "S", n: Int = 1, canonical: String = "$series-$n") =
        Episode(id, series, "SEASON", "Serie", "Folge $n", "$n", n.toDouble(), 1_440_000, canonicalId = canonical)

    private fun entry(e: Episode, posMs: Long, watched: Boolean, playedAt: Long, local: Boolean = false) =
        LibraryHistoryEntry(e, posMs, e.durationMs, watched, playedAt, fromLocal = local)

    @Test
    fun unsyncedLocalProgressBeatsTheService() {
        val e3 = ep("E3", n = 3)
        val e2 = ep("E2", n = 2)
        // watched episode 3 on this device (not synced); the service still suggests episode 2
        val latest = entry(e3, 600_000, false, 2_000, local = true)
        val history = listOf(latest, entry(e2, 1_440_000, true, 1_000))
        val d = ContinueWatchingLogic.decide(latest, UpNextResult.Found(UpNextEntry(e2, Playhead("E2", 0, false), neverWatched = true)), history)
        assertEquals(ContinueDecision.Resume(e3, 600_000), d)
    }

    @Test
    fun brieflyOpeningAnEarlierEpisodeDoesNotPullTheCardBack() {
        // Re:Zero case: episode 1 opened for a few seconds on this device after episode 12 was finished
        val e1 = ep("E1", n = 1)
        val e12 = ep("E12", n = 12)
        val e13 = ep("E13", n = 13)
        val peek = entry(e1, 40_000, false, 3_000, local = true)
        val history = listOf(peek, entry(e12, 1_440_000, true, 2_000))
        val d = ContinueWatchingLogic.decide(peek, UpNextResult.Found(UpNextEntry(e13, Playhead("E13", 0, false), neverWatched = true)), history)
        assertEquals(ContinueDecision.Next(e13), d)
    }

    @Test
    fun serviceSuggestingAnEarlierBarelyStartedEpisodeContinuesAfterTheFurthestWatched() {
        val e1 = ep("E1", n = 1)
        val e12 = ep("E12", n = 12)
        val history = listOf(entry(e1, 40_000, false, 3_000), entry(e12, 1_440_000, true, 2_000))
        val latest = history.first()
        val d = ContinueWatchingLogic.decide(latest, UpNextResult.Found(UpNextEntry(e1, Playhead("E1", 40, false), neverWatched = false)), history)
        assertEquals(ContinueDecision.NeedFollowing(e12), d, "→ the card shows the episode after 12")
        // a real rewatch (half of episode 1) stays a resume card
        val rewatch = listOf(entry(e1, 720_000, false, 3_000), entry(e12, 1_440_000, true, 2_000))
        assertEquals(
            ContinueDecision.Resume(e1, 720_000),
            ContinueWatchingLogic.decide(rewatch.first(), UpNextResult.Found(UpNextEntry(e1, Playhead("E1", 720, false), false)), rewatch),
        )
    }

    @Test
    fun pastTheCreditsCountsAsWatchedLikeInThePlayer() = runTest {
        // Classroom case: 20 of 24 min, credits start at 19:30 → show the next episode
        val e5 = ep("E5", n = 5)
        val e6 = ep("E6", n = 6)
        val history = listOf(entry(e5, 1_200_000, false, 1_000))
        val cards = ContinueWatchingLogic.build(
            history,
            upNext = { UpNextEntry(e5, Playhead("E5", 1_200, false), neverWatched = false) },
            after = { id -> if (id == "E5") UpNextEntry(e6, Playhead("E6", 0, false), neverWatched = true) else null },
            creditsStartMs = { id -> if (id == "E5") 1_170_000L else null },
        )
        assertEquals(listOf("E6"), cards.map { it.episode.id })
        assertTrue(cards.single().isNextEpisode)
        // without credits information it stays a resume card (83 % < 90 %)
        val resume = ContinueWatchingLogic.build(history, upNext = { UpNextEntry(e5, Playhead("E5", 1_200, false), false) }, after = { null })
        assertEquals(240L, resume.single().remainingSeconds)
    }

    @Test
    fun failedUpNextFallsBackToHistoryAndFinishedNeedsTheFollowingEpisode() {
        val e5 = ep("E5", n = 5)
        val started = entry(e5, 300_000, false, 1_000)
        assertEquals(ContinueDecision.Resume(e5, 300_000), ContinueWatchingLogic.decide(started, UpNextResult.Failed, listOf(started)))
        val done = entry(e5, 1_440_000, true, 1_000)
        assertEquals(ContinueDecision.NeedFollowing(e5), ContinueWatchingLogic.decide(done, UpNextResult.Failed, listOf(done)))
        // the following episode must be another episode of the same series
        assertIs<ContinueDecision.Done>(ContinueWatchingLogic.following(e5, UpNextEntry(ep("X", series = "OTHER"), Playhead("X", 0, false), true)))
        assertIs<ContinueDecision.Done>(ContinueWatchingLogic.following(e5, UpNextEntry(ep("E5-de", canonical = e5.canonicalId, n = 5), Playhead("E5-de", 0, false), true)))
        assertIs<ContinueDecision.Done>(ContinueWatchingLogic.following(e5, null))
    }

    @Test
    fun historyShowsTheFirstPageBeforeAllPagesAreLoaded() = runTest {
        val env = TestEnv()
        env.serveCredentials()
        env.json("/auth/v1/token", tokenJson())
        env.json("/accounts/v1/me/multiprofile", PROFILES_ONE)
        env.session.login("me@example.invalid", "pw".toCharArray())
        val p1 = listOf(historyItem(sg[3], 1440, true, "2026-11-26T21:00:00Z"))
        val p2 = listOf(historyItem(cl1, 300, false, "2026-11-20T20:00:00Z"))
        env.on("/content/v2/$ACCOUNT/watch-history") { req ->
            val body = if (req.url.parameters["page"] == "2") """{"data":[${p2.single()}],"meta":{"next_page":""}}"""
            else """{"data":[${p1.single()}],"meta":{"next_page":"?page=2&page_size=100"}}"""
            respond(body, io.ktor.http.HttpStatusCode.OK, io.ktor.http.headersOf("Content-Type", "application/json"))
        }
        val lib = LibraryRepository(env.session.api, env.session, env.cache, ProgressRepository(env.db.playheadDao()), ApplicationScope(backgroundScope))
        val snaps = lib.history().toList()
        val partial = snaps.first { it.value != null }
        assertTrue(partial.refreshing, "intermediate state while loading")
        assertEquals(listOf("SG04"), partial.value!!.entries.map { it.episode.id }, "page 1 shown first")
        assertEquals(listOf("SG04", "CL01"), snaps.last().value!!.entries.map { it.episode.id })
        assertFalse(snaps.last().refreshing)
        // second time: the cache is shown first, no intermediate page states
        val again = lib.history().toList()
        assertEquals(2, again.first().value!!.entries.size)
        assertEquals(2, again.size)
    }
}

