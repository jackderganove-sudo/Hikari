package dev.emil.hikari.core.api.playback

import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.Playhead
import kotlin.jvm.JvmInline
import kotlinx.serialization.Serializable

/** Stream lease token (`token` of the play response). Redacted in toString. */
@JvmInline
@Serializable
value class VideoToken(private val value: String) {
    fun reveal(): String = value
    override fun toString(): String = "VideoToken(***)"
}

data class StreamSessionInfo(
    val renewSeconds: Int,
    val maximumPauseSeconds: Int,
    val usesStreamLimits: Boolean,
)

/** One language edition of an episode; switching audio = new play request for [guid]. */
data class AudioVersion(
    val guid: String,
    val audioLocale: String,
    val original: Boolean,
)

/** Sidecar subtitle (fallback only; hardsub manifests keep the authored ASS styling). */
data class SoftSubtitle(val locale: String, val format: String, val url: String) {
    override fun toString(): String = "SoftSubtitle($locale, $format)"
}

/**
 * Result of `/playback/v3/{id}/tv/android_tv/play`. Holds a stream lease: it must be released
 * with [PlaybackApi.release] using exactly this [contentId]/[token]. URLs and the token are kept
 * out of toString so they can't end up in logs.
 */
data class PlayInfo(
    val contentId: String,
    val manifestUrl: String,
    val token: VideoToken,
    val audioLocale: String,
    /** locale → manifest URL with burned-in subtitles. */
    val hardSubs: Map<String, String>,
    val softSubs: List<SoftSubtitle>,
    val versions: List<AudioVersion>,
    val session: StreamSessionInfo,
    val drmUrl: String?,
    /** Account the lease belongs to; cleanup never runs for another account. */
    val accountId: String,
) {
    val isDrmProtected: Boolean get() = session.usesStreamLimits || drmUrl != null

    override fun toString(): String =
        "PlayInfo(contentId=$contentId, audio=$audioLocale, hardSubs=${hardSubs.keys}, versions=${versions.size}, " +
            "renew=${session.renewSeconds}s, maxPause=${session.maximumPauseSeconds}s, token=***)"
}

enum class SkipType { Recap, Intro, Credits, Preview }

data class SkipSegment(val type: SkipType, val startMs: Long, val endMs: Long) {
    fun contains(positionMs: Long): Boolean = positionMs in startMs until endMs
}

data class SkipEvents(val segments: List<SkipSegment>) {
    fun of(type: SkipType): SkipSegment? = segments.firstOrNull { it.type == type }
    val creditsStartMs: Long? get() = of(SkipType.Credits)?.startMs

    companion object {
        val None = SkipEvents(emptyList())
    }
}

/** Next episode resolved by `up_next`; [playhead] is the account's saved position for it. */
data class UpNext(val episode: Episode, val playhead: Playhead?)
