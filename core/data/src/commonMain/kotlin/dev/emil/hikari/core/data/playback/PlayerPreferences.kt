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
    }

    suspend fun update(owner: Owner, transform: (PlayerSettings) -> PlayerSettings) = save(owner, transform(load(owner)))
}
