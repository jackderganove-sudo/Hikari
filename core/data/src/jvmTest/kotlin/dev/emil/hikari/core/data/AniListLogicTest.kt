package dev.emil.hikari.core.data

import dev.emil.hikari.core.api.HistoryItem
import dev.emil.hikari.core.api.anilist.AniListEntry
import dev.emil.hikari.core.api.anilist.AniListMedia
import dev.emil.hikari.core.api.anilist.AniListRelation
import dev.emil.hikari.core.api.anilist.AniListStatus
import dev.emil.hikari.core.api.anilist.RelationType
import dev.emil.hikari.core.data.anilist.AniListMatcher
import dev.emil.hikari.core.data.anilist.AniListSyncRules
import dev.emil.hikari.core.data.anilist.AuthRedirect
import dev.emil.hikari.core.data.anilist.SeasonInfo
import dev.emil.hikari.core.data.anilist.SyncPlan
import dev.emil.hikari.core.data.anilist.parseAuthRedirect
import dev.emil.hikari.core.data.anilist.relativeEpisodeNumber
import dev.emil.hikari.core.data.anilist.resolveTarget
import dev.emil.hikari.core.data.cache.LocalPlayhead
import dev.emil.hikari.core.data.library.LibraryLogic
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.Playhead
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun media(
    id: Int,
    romaji: String,
    english: String? = null,
    format: String = "TV",
    episodes: Int? = 12,
    year: Int? = 2020,
    cr: Set<String> = emptySet(),
    relations: List<AniListRelation> = emptyList(),
    entry: AniListEntry? = null,
) = AniListMedia(id, romaji, english, null, emptyList(), format, episodes, year, null, 80, cr, relations, entry)

private fun ep(id: String, number: String, season: String = "S1") =
    Episode(id = id, seriesId = "SER", seasonId = season, title = "T", episodeNumber = number, sequenceNumber = number.toDoubleOrNull() ?: 0.0)

class AniListLogicTest {
    private val s1 = media(1, "Hoshi no Michi", "Star Path", year = 2020, cr = setOf("GSTAR"))
    private val s2 = media(2, "Hoshi no Michi 2nd Season", "Star Path Season 2", year = 2022, cr = setOf("GSTAR"))
    private val s3 = media(3, "Hoshi no Michi 3rd Season", "Star Path Season 3", episodes = 13, year = 2024, cr = setOf("GSTAR"))
    private val movie = media(4, "Hoshi no Michi Movie", format = "MOVIE", episodes = 1, year = 2023, cr = setOf("GSTAR"))
    private val other = media(9, "Hoshi no Michi", "Star Path", year = 2020, cr = setOf("GOTHER"))

    private fun season(n: Int, eps: Int? = 12, year: Int? = null, title: String = "Star Path") =
        SeasonInfo("GSTAR", "Star Path", title, n, eps, year)

    @Test
    fun externalLinkPicksTheRightSeasonOfTheSameSeries() {
        val pool = listOf(s3, movie, s1, s2, other)
        assertEquals(1, AniListMatcher.rank(season(1, year = 2020), pool).first().media.id)
        assertEquals(2, AniListMatcher.rank(season(2, year = 2022, title = "Star Path Season 2"), pool).first().media.id)
        val third = AniListMatcher.rank(season(3, eps = 13, year = 2024, title = "Star Path Season 3"), pool).first()
        assertEquals(3, third.media.id)
        assertTrue(third.linkMatch && third.confidence >= AniListMatcher.AUTO, "confident: ${third.confidence}")
    }

    @Test
    fun linkWithWrongEpisodeCountNeedsConfirmation() {
        val best = AniListMatcher.rank(season(1, eps = 24, year = 2020), listOf(s1, s2)).first()
        assertEquals(1, best.media.id)
        assertTrue(best.confidence < AniListMatcher.AUTO && best.confidence >= AniListMatcher.CONFIRM, "${best.confidence}")
    }

    @Test
    fun linkOfAnotherSeriesIsIgnored() {
        val ranked = AniListMatcher.rank(season(1, year = 2020), listOf(other, s1))
        assertEquals(1, ranked.first().media.id)
        val otherScore = ranked.first { it.media.id == 9 }
        assertTrue(!otherScore.linkMatch && otherScore.confidence < AniListMatcher.CONFIRM, "${otherScore.confidence}")
    }

    @Test
    fun withoutLinksTitleFallbackRespectsSeasonMarkersAndFormat() {
        val a = media(11, "Laternen no Machi", "Lantern Town", year = 2019)
        val b = media(12, "Laternen no Machi 2nd Season", "Lantern Town Season 2", year = 2021)
        val sp = media(13, "Laternen no Machi: Special", format = "SPECIAL", episodes = 1, year = 2020)
        val info = SeasonInfo("GLANT", "Lantern Town", "Lantern Town Season 2", 2, 12, 2021)
        val ranked = AniListMatcher.rank(info, listOf(a, b, sp))
        assertEquals(12, ranked.first().media.id)
        assertTrue(ranked.first { it.media.id == 13 }.confidence < AniListMatcher.CONFIRM, "special ranked low")
    }

    @Test
    fun unclearTitlesNeverAutoMatch() {
        val vague = media(21, "Michi", year = 2010, episodes = 26)
        val best = AniListMatcher.rank(SeasonInfo("GX", "The Path", "The Path", 1, 12, 2024), listOf(vague)).first()
        assertTrue(best.confidence < AniListMatcher.AUTO, "${best.confidence}")
    }

    @Test
    fun dubSuffixesAndMarkersAreNormalized() {
        assertEquals("star path", AniListMatcher.normalize("Star Path (German Dub)"))
        assertEquals(2, AniListMatcher.seasonMarker("Star Path 2nd Season"))
        assertEquals(3, AniListMatcher.seasonMarker("Star Path Season 3"))
        assertEquals(2, AniListMatcher.seasonMarker("Star Path Part 2"))
        assertEquals(2, AniListMatcher.seasonMarker("Star Path II"))
        assertNull(AniListMatcher.seasonMarker("Star Path"))
    }

    @Test
    fun relativeEpisodeNumbersHandleContinuousCountingAndSpecials() {
        val season2 = listOf(ep("a", "13"), ep("b", "14"), ep("c", "14.5"), ep("d", "15"))
        assertEquals(1, relativeEpisodeNumber(season2[0], season2))
        assertEquals(3, relativeEpisodeNumber(season2[3], season2))
        assertNull(relativeEpisodeNumber(season2[2], season2), "half episode = special")
        assertNull(relativeEpisodeNumber(ep("x", "SP"), season2))
        assertNull(relativeEpisodeNumber(ep("z", "0"), season2), "episode 0 = special")
        val normal = listOf(ep("e1", "1"), ep("e2", "2"))
        assertEquals(2, relativeEpisodeNumber(normal[1], normal))
    }

    @Test
    fun splitCourOverflowsIntoSequel() {
        val part2 = media(32, "Kirschfeuer Part 2", episodes = 12, year = 2025)
        val part1 = media(31, "Kirschfeuer", episodes = 12, year = 2025, relations = listOf(AniListRelation(RelationType.SEQUEL, part2)))
        assertEquals(31 to 5, resolveTarget(part1, 5)!!.let { it.first.id to it.second })
        assertEquals(32 to 3, resolveTarget(part1, 15)!!.let { it.first.id to it.second })
        assertNull(resolveTarget(media(40, "Solo", episodes = 12), 14), "no sequel → don't guess")
    }

    @Test
    fun watchedNeverMovesBackwardsAndCompletesOnLastEpisode() {
        val current = AniListEntry(AniListStatus.CURRENT, progress = 5, repeat = 0, score = 0.0)
        assertEquals(SyncPlan.None, AniListSyncRules.onWatched(current, 4, 12), "lower = ignored")
        assertEquals(SyncPlan.None, AniListSyncRules.onWatched(current, 5, 12))
        assertEquals(SyncPlan.Save(6, AniListStatus.CURRENT), AniListSyncRules.onWatched(current, 6, 12))
        assertEquals(SyncPlan.Save(12, AniListStatus.COMPLETED), AniListSyncRules.onWatched(current, 12, 12))
        assertEquals(SyncPlan.Save(1, AniListStatus.CURRENT), AniListSyncRules.onWatched(null, 1, 12), "no entry → created as CURRENT")
    }

    @Test
    fun completedIsNeverTouchedAndRewatchIsOptIn() {
        val done = AniListEntry(AniListStatus.COMPLETED, progress = 12, repeat = 0, score = 9.0)
        assertEquals(SyncPlan.None, AniListSyncRules.onWatched(done, 3, 12))
        assertEquals(SyncPlan.AskRewatch, AniListSyncRules.onStarted(done, 1))
        assertEquals(SyncPlan.None, AniListSyncRules.onStarted(done, 4), "rewatch question only at episode 1")
        assertEquals(SyncPlan.Save(0, AniListStatus.REPEATING), AniListSyncRules.startRewatch())

        val repeating = AniListEntry(AniListStatus.REPEATING, progress = 3, repeat = 0, score = 9.0)
        assertEquals(SyncPlan.Save(4, AniListStatus.REPEATING), AniListSyncRules.onWatched(repeating, 4, 12))
        assertEquals(SyncPlan.Save(12, AniListStatus.COMPLETED, repeat = 1), AniListSyncRules.onWatched(repeating, 12, 12))
        assertEquals(SyncPlan.None, AniListSyncRules.onWatched(repeating, 2, 12))
    }

    @Test
    fun planningBecomesCurrentOnFirstPlay() {
        val planning = AniListEntry(AniListStatus.PLANNING, 0, 0, 0.0)
        assertEquals(SyncPlan.Save(null, AniListStatus.CURRENT), AniListSyncRules.onStarted(planning, 1))
        assertEquals(SyncPlan.None, AniListSyncRules.onStarted(AniListEntry(AniListStatus.CURRENT, 2, 0, 0.0), 3))
    }

    @Test
    fun queueMergeKeepsHighestProgressAndFurthestStatus() {
        val merged = AniListSyncRules.merge(SyncPlan.Save(7, AniListStatus.CURRENT), SyncPlan.Save(5, AniListStatus.CURRENT))
        assertEquals(SyncPlan.Save(7, AniListStatus.CURRENT), merged)
        assertEquals(SyncPlan.Save(12, AniListStatus.COMPLETED), AniListSyncRules.merge(SyncPlan.Save(11, AniListStatus.CURRENT), SyncPlan.Save(12, AniListStatus.COMPLETED)))
    }

    @Test
    fun authRedirectParsing() {
        val ok = parseAuthRedirect("#access_token=abc.def%2Bg&token_type=Bearer&expires_in=31536000&state=n1")
        assertIs<AuthRedirect.Token>(ok)
        assertEquals("abc.def+g", ok.accessToken)
        assertEquals(31536000, ok.expiresInSeconds)
        assertEquals("n1", ok.state)
        assertTrue(!ok.toString().contains("abc"), "token redacted")
        assertEquals(AuthRedirect.Error("access_denied"), parseAuthRedirect("#error=access_denied&state=n1"))
        assertEquals(AuthRedirect.Invalid, parseAuthRedirect("#token_type=Bearer"))
        assertEquals(AuthRedirect.Invalid, parseAuthRedirect(null))
    }

    @Test
    fun historyMergePrefersUnsyncedOrNewerLocalAndGroupsSeries() {
        val e1 = ep("E1", "1").copy(seriesId = "A", seriesTitle = "Alpha", durationMs = 1_400_000)
        val e2 = ep("E2", "2").copy(seriesId = "A", seriesTitle = "Alpha", durationMs = 1_400_000)
        val e3 = ep("E3", "1").copy(seriesId = "B", seriesTitle = "Beta", durationMs = 1_400_000)
        val cloud = listOf(
            HistoryItem(e1, Playhead("E1", 100, false), "2026-11-01T10:00:00Z"),
            HistoryItem(e1, Playhead("E1", 50, false), "2026-10-01T10:00:00Z"), // older checkpoint of the same episode
            HistoryItem(e2, Playhead("E2", 1400, true), "2026-11-02T10:00:00Z"),
            HistoryItem(e3, Playhead("E3", 300, false), "2026-11-03T10:00:00Z"),
        )
        val local = mapOf(
            "E1" to LocalPlayhead("o", "E1", 900_000, 1_400_000, watched = false, synced = false, updatedAtMs = 1L), // unsynced → wins
            "E3" to LocalPlayhead("o", "E3", 10_000, 1_400_000, watched = false, synced = true, updatedAtMs = 1L), // synced + older → cloud wins
        )
        val merged = LibraryLogic.mergeHistory(cloud, local)
        assertEquals(3, merged.size, "one entry per episode")
        assertEquals(900_000, merged.first { it.episode.id == "E1" }.positionMs)
        assertTrue(merged.first { it.episode.id == "E1" }.fromLocal)
        assertEquals(300_000, merged.first { it.episode.id == "E3" }.positionMs)
        assertTrue(merged.first { it.episode.id == "E2" }.watched)

        val series = LibraryLogic.groupBySeries(merged)
        assertEquals(listOf("B", "A"), series.map { it.seriesId }, "sorted by last played")
        assertEquals(1, series.first { it.seriesId == "A" }.episodesWatched)
    }
}
