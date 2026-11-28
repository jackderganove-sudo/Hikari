package dev.emil.hikari.ui.player

import dev.emil.hikari.core.api.playback.SkipEvents
import dev.emil.hikari.core.api.playback.SkipSegment
import dev.emil.hikari.core.api.playback.SkipType
import dev.emil.hikari.core.data.playback.PlayerSettings
import dev.emil.hikari.core.data.playback.SkipMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PlayerLogicTest {
    private val events = SkipEvents(
        listOf(
            SkipSegment(SkipType.Recap, 0, 40_000),
            SkipSegment(SkipType.Intro, 60_000, 150_000),
            SkipSegment(SkipType.Credits, 1_300_000, 1_400_000),
        ),
    )

    @Test
    fun skipFollowsPerTypeMode() {
        val s = PlayerSettings(skipRecap = SkipMode.Off, skipIntro = SkipMode.Auto, skipCredits = SkipMode.Button)
        assertEquals(SkipPrompt.None, decideSkip(10_000, events, s, emptySet(), hasNextEpisode = false))
        assertIs<SkipPrompt.Auto>(decideSkip(70_000, events, s, emptySet(), false))
        assertIs<SkipPrompt.Button>(decideSkip(1_310_000, events, s, emptySet(), false))
    }

    @Test
    fun noDataMeansNoPromptAndDismissedStaysHidden() {
        assertEquals(SkipPrompt.None, decideSkip(70_000, SkipEvents.None, PlayerSettings(), emptySet(), false))
        assertEquals(SkipPrompt.None, decideSkip(70_000, events, PlayerSettings(), setOf(SkipType.Intro), false))
        assertEquals(SkipPrompt.None, decideSkip(149_500, events, PlayerSettings(), emptySet(), false), "last second: no prompt")
    }

    @Test
    fun creditsWithNextEpisodeAreLeftToTheNextCard() {
        assertEquals(SkipPrompt.None, decideSkip(1_310_000, events, PlayerSettings(), emptySet(), hasNextEpisode = true))
        assertTrue(showNextCard(1_300_000, 1_400_000, events))
        assertFalse(showNextCard(1_200_000, 1_400_000, events))
        assertTrue(showNextCard(1_380_000, 1_400_000, SkipEvents.None), "without data: last 30 s")
        assertFalse(showNextCard(1_300_000, 1_400_000, SkipEvents.None))
    }

    @Test
    fun doubleTapsAddUpOnTheSameSideWithinWindow() {
        val a = accumulateSeek(null, Side.Right, 1_000, 10)
        val b = accumulateSeek(a, Side.Right, 1_500, 10)
        val c = accumulateSeek(b, Side.Right, 2_100, 10)
        assertEquals(30, c.totalSeconds)
        assertEquals(10, accumulateSeek(c, Side.Left, 2_300, 10).totalSeconds, "other side starts over")
        assertEquals(10, accumulateSeek(c, Side.Right, 5_000, 10).totalSeconds, "after the window starts over")
    }

    @Test
    fun subtitleChoicePrefersHardsubThenSoftThenOff() {
        val hard = setOf("de-DE", "en-US")
        val soft = setOf("de-DE", "fr-FR")
        assertEquals(SubtitleChoice.Hard("de-DE"), chooseSubtitles(null, "de-DE", hard, soft, "ja-JP"))
        assertEquals(SubtitleChoice.Soft("fr-FR"), chooseSubtitles("fr-FR", "de-DE", hard, soft, "ja-JP"))
        assertEquals(SubtitleChoice.Off, chooseSubtitles(PlayerSettings.SUBTITLES_OFF, "de-DE", hard, soft, "ja-JP"))
        assertEquals(SubtitleChoice.Off, chooseSubtitles(null, "de-DE", hard, soft, "de-DE"), "dubbed in my language: no subs")
        assertEquals(SubtitleChoice.Hard("de-DE"), chooseSubtitles(null, "de-AT", hard, soft, "ja-JP"), "language match without region")
        assertEquals(SubtitleChoice.Off, chooseSubtitles("es-ES", "de-DE", hard, soft, "ja-JP"), "unavailable → never invented")
        // "Soft-Subs bevorzugen": soft ASS wins over the hardsub stream, but only with libass
        val both = setOf("de-DE")
        assertEquals(SubtitleChoice.Hard("de-DE"), chooseSubtitles(null, "de-DE", both, both, "ja-JP"), "hardsub stays the default")
        assertEquals(SubtitleChoice.Soft("de-DE"), chooseSubtitles(null, "de-DE", both, both, "ja-JP", preferSoft = true))
        assertEquals(SubtitleChoice.Hard("de-DE"), chooseSubtitles(null, "de-DE", both, both, "ja-JP", preferSoft = true, libassAvailable = false))
        assertEquals(SubtitleChoice.Off, chooseSubtitles(PlayerSettings.SUBTITLES_OFF, "de-DE", both, both, "ja-JP", preferSoft = true))
    }

    @Test
    fun swipeSeekIsBounded() {
        assertEquals(90_000, swipeSeekOffsetMs(0.5f, 1_400_000))
        assertEquals(-15_000, swipeSeekOffsetMs(-0.5f, 20_000), "short clips use a 30 s span")
        assertEquals("1:02:03", formatTime(3_723_000))
        assertEquals("4:05", formatTime(245_000))
    }

    @Test
    fun assGoesToLibassVttToMedia3() {
        assertEquals(SubtitleRenderer.Libass, subtitleRendererFor("ass", libassAvailable = true))
        assertEquals(SubtitleRenderer.Libass, subtitleRendererFor("SSA", libassAvailable = true))
        assertEquals(SubtitleRenderer.Media3, subtitleRendererFor("vtt", libassAvailable = true))
        assertEquals(SubtitleRenderer.Media3, subtitleRendererFor("ass", libassAvailable = false), "no native lib → Media3 fallback")
    }
}
