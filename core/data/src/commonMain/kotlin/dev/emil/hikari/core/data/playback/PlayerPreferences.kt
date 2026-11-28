package dev.emil.hikari.core.data.playback

import dev.emil.hikari.core.data.prefs.HikariPreferences
import dev.emil.hikari.core.data.session.Owner

enum class SkipMode { Off, Button, Auto }

/**
 * Per-profile playback preferences.
 * [subtitleLocale]: `null` = automatic (app language), [SUBTITLES_OFF] = original without subtitles.
 * Quality: 0 = Auto, otherwise maximum height in pixels.
 */
data class PlayerSettings(
    val audioLocale: String? = null,
    val subtitleLocale: String? = null,
    val qualityWifi: Int = 0,
    val qualityMobile: Int = 480,
    val skipRecap: SkipMode = SkipMode.Button,
    val skipIntro: SkipMode = SkipMode.Button,
    val skipCredits: SkipMode = SkipMode.Button,
    val autoplayNext: Boolean = true,
    // ---- subtitles (libass) ----
    /** Use the soft ASS track (libass) even when a hardsub stream exists. */
    val preferSoftSubs: Boolean = false,
    /** Keep the ASS styling as authored; [subtitleScale]/[subtitleBottomMarginDp] only apply when false. */
    val keepOriginalSubStyle: Boolean = true,
    val subtitleScale: Float = 1f,
    val subtitleBottomMarginDp: Int = 0,
    // ---- upscaling ----
    val upscaleMode: UpscaleMode = UpscaleMode.Off,
    val upscaleFilter: UpscaleFilter = UpscaleFilter.Anime4KFast,
    /** FSR RCAS sharpness in stops: 0 = strongest, 2 = mild. */
    val fsrSharpness: Float = 0.2f,
) {
    companion object {
        const val SUBTITLES_OFF = "off"
    }
}

class PlayerPreferences(private val prefs: HikariPreferences) {

    suspend fun load(owner: Owner): PlayerSettings {
        suspend fun s(name: String) = prefs.getScoped(owner, "player:$name")
        fun mode(v: String?, default: SkipMode) = v?.let { runCatching { SkipMode.valueOf(it) }.getOrNull() } ?: default
        val d = PlayerSettings()
        return PlayerSettings(
            audioLocale = s("audio")?.takeIf { it.isNotBlank() },
            subtitleLocale = s("subs")?.takeIf { it.isNotBlank() },
            qualityWifi = s("quality_wifi")?.toIntOrNull() ?: d.qualityWifi,
            qualityMobile = s("quality_mobile")?.toIntOrNull() ?: d.qualityMobile,
            skipRecap = mode(s("skip_recap"), d.skipRecap),
            skipIntro = mode(s("skip_intro"), d.skipIntro),
            skipCredits = mode(s("skip_credits"), d.skipCredits),
            autoplayNext = s("autoplay")?.toBooleanStrictOrNull() ?: d.autoplayNext,
            preferSoftSubs = s("soft_subs")?.toBooleanStrictOrNull() ?: d.preferSoftSubs,
            keepOriginalSubStyle = s("sub_original")?.toBooleanStrictOrNull() ?: d.keepOriginalSubStyle,
            subtitleScale = s("sub_scale")?.toFloatOrNull()?.coerceIn(0.5f, 2f) ?: d.subtitleScale,
            subtitleBottomMarginDp = s("sub_margin")?.toIntOrNull()?.coerceIn(0, 120) ?: d.subtitleBottomMarginDp,
            upscaleMode = s("upscale_mode")?.let { runCatching { UpscaleMode.valueOf(it) }.getOrNull() } ?: d.upscaleMode,
            upscaleFilter = s("upscale_filter")?.let { runCatching { UpscaleFilter.valueOf(it) }.getOrNull() } ?: d.upscaleFilter,
            fsrSharpness = s("fsr_sharpness")?.toFloatOrNull()?.let(UpscalePolicy::clampSharpness) ?: d.fsrSharpness,
        )
    }

    suspend fun save(owner: Owner, settings: PlayerSettings) {
        suspend fun put(name: String, value: String?) = prefs.setScoped(owner, "player:$name", value)
        put("audio", settings.audioLocale)
        put("subs", settings.subtitleLocale)
        put("quality_wifi", settings.qualityWifi.toString())
        put("quality_mobile", settings.qualityMobile.toString())
        put("skip_recap", settings.skipRecap.name)
        put("skip_intro", settings.skipIntro.name)
        put("skip_credits", settings.skipCredits.name)
        put("autoplay", settings.autoplayNext.toString())
        put("soft_subs", settings.preferSoftSubs.toString())
        put("sub_original", settings.keepOriginalSubStyle.toString())
        put("sub_scale", settings.subtitleScale.toString())
        put("sub_margin", settings.subtitleBottomMarginDp.toString())
        put("upscale_mode", settings.upscaleMode.name)
        put("upscale_filter", settings.upscaleFilter.name)
        put("fsr_sharpness", settings.fsrSharpness.toString())
    }

    suspend fun update(owner: Owner, transform: (PlayerSettings) -> PlayerSettings) = save(owner, transform(load(owner)))
}
