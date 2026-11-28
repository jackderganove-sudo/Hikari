package dev.emil.hikari.ui.player

import dev.emil.hikari.core.api.playback.SkipEvents
import dev.emil.hikari.core.api.playback.SkipSegment
import dev.emil.hikari.core.api.playback.SkipType
import dev.emil.hikari.core.data.playback.PlayerSettings
import dev.emil.hikari.core.data.playback.SkipMode

/** Pure decision helpers of the player (unit-tested). */

/** What the skip UI should show at the current position. */
sealed interface SkipPrompt {
    data object None : SkipPrompt
    data class Button(val segment: SkipSegment) : SkipPrompt
    /** Automatic skip after a short countdown; the user can cancel it. */
    data class Auto(val segment: SkipSegment) : SkipPrompt
}

fun SkipMode.forType(type: SkipType, settings: PlayerSettings): SkipMode = when (type) {
    SkipType.Recap -> settings.skipRecap
    SkipType.Intro -> settings.skipIntro
    SkipType.Credits -> settings.skipCredits
    SkipType.Preview -> settings.skipCredits
}

/**
 * Skip prompt for [positionMs]. Without data there is never a prompt (no guessing). Segments the
 * user already dismissed or skipped are ignored. Credits with a known next episode are handled by
 * the next-episode card instead.
 */
fun decideSkip(
    positionMs: Long,
    events: SkipEvents,
    settings: PlayerSettings,
    dismissed: Set<SkipType>,
    hasNextEpisode: Boolean,
): SkipPrompt {
    val segment = events.segments.firstOrNull { it.contains(positionMs) && it.type !in dismissed } ?: return SkipPrompt.None
    if (hasNextEpisode && (segment.type == SkipType.Credits || segment.type == SkipType.Preview)) return SkipPrompt.None
    // don't offer a skip in the last second of a segment
    if (segment.endMs - positionMs < 1_000) return SkipPrompt.None
    return when (SkipMode.Off.forType(segment.type, settings)) {
        SkipMode.Off -> SkipPrompt.None
        SkipMode.Button -> SkipPrompt.Button(segment)
        SkipMode.Auto -> SkipPrompt.Auto(segment)
    }
}

/** True from the start of the credits (or the last 30 s without data) – next-episode card. */
fun showNextCard(positionMs: Long, durationMs: Long, events: SkipEvents): Boolean {
    if (durationMs <= 0) return false
    val credits = events.creditsStartMs
    return if (credits != null) positionMs >= credits else positionMs >= durationMs - 30_000
}

enum class Side { Left, Right }

/** Running double-tap seek: repeated taps on the same side add up and are shown as a sum. */
data class SeekBurst(val side: Side, val totalSeconds: Int, val lastTapMs: Long)

fun accumulateSeek(previous: SeekBurst?, side: Side, nowMs: Long, stepSeconds: Int, windowMs: Long = 800): SeekBurst =
    if (previous != null && previous.side == side && nowMs - previous.lastTapMs <= windowMs) {
        previous.copy(totalSeconds = previous.totalSeconds + stepSeconds, lastTapMs = nowMs)
    } else {
        SeekBurst(side, stepSeconds, nowMs)
    }

/** Horizontal swipe → seek offset: full width spans up to 3 minutes, bounded by the episode. */
fun swipeSeekOffsetMs(dragFraction: Float, durationMs: Long): Long {
    val span = minOf(durationMs, 180_000L).coerceAtLeast(30_000L)
    return (dragFraction * span).toLong()
}

fun formatTime(ms: Long): String {
    val total = (ms.coerceAtLeast(0) / 1000).toInt()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** Subtitle choice: hardsub variant preferred, soft-sub sidecar only as fallback, off = original. */
sealed interface SubtitleChoice {
    data object Off : SubtitleChoice
    data class Hard(val locale: String) : SubtitleChoice
    data class Soft(val locale: String) : SubtitleChoice
}

fun chooseSubtitles(
    preferred: String?,
    appLocale: String,
    hardSubs: Set<String>,
    softSubs: Set<String>,
    audioLocale: String,
    /** "Soft-Subs bevorzugen": the soft ASS track wins over a hardsub stream – only with libass. */
    preferSoft: Boolean = false,
    libassAvailable: Boolean = true,
): SubtitleChoice {
    if (preferred == PlayerSettings.SUBTITLES_OFF) return SubtitleChoice.Off
    val wanted = preferred ?: appLocale
    // automatic choice: no subtitles when the audio already is the wanted language
    if (preferred == null && audioLocale.equals(wanted, ignoreCase = true)) return SubtitleChoice.Off
    fun match(set: Set<String>): String? =
        set.firstOrNull { it.equals(wanted, true) } ?: set.firstOrNull { it.substringBefore('-').equals(wanted.substringBefore('-'), true) }
    if (preferSoft && libassAvailable) match(softSubs)?.let { return SubtitleChoice.Soft(it) }
    // default: hardsub stays preferred (exact rendering, no device work)
    match(hardSubs)?.let { return SubtitleChoice.Hard(it) }
    match(softSubs)?.let { return SubtitleChoice.Soft(it) }
    return SubtitleChoice.Off
}

/** Who draws a soft subtitle. */
enum class SubtitleRenderer { Libass, Media3 }

/** ASS/SSA with full styling through libass (overlay above the video); VTT and fallbacks through Media3. */
fun subtitleRendererFor(format: String, libassAvailable: Boolean): SubtitleRenderer =
    if (libassAvailable && (format.equals("ass", true) || format.equals("ssa", true))) SubtitleRenderer.Libass else SubtitleRenderer.Media3

