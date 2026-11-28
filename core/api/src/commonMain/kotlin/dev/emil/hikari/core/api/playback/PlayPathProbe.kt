package dev.emil.hikari.core.api.playback

/**
 * Result of one read-only probe of a play path (debug feasibility check for iOS/FairPlay).
 * Contains no URLs with parameters, no tokens, no playlists and no license data – only facts
 * that say which streaming/DRM path a device type gets.
 */
data class PlayPathProbe(
    /** e.g. `ios/ipad` */
    val path: String,
    val httpStatus: Int,
    /** Error code of a failed request (e.g. `TOO_MANY_ACTIVE_STREAMS`), null on success. */
    val errorCode: String? = null,
    /** Top-level keys of the JSON answer (shape only). */
    val responseKeys: List<String> = emptyList(),
    /** `m3u8`, `mpd` or `other` */
    val manifestKind: String? = null,
    val manifestHost: String? = null,
    /** DRM provider names from `drm.name` / `drms[].name` (e.g. widevine, playready, fairplay). */
    val drmProviders: List<String> = emptyList(),
    /** License endpoint without query string (host + path), e.g. `cr-license-proxy…/v1/license/fairPlay`. */
    val licenseEndpoint: String? = null,
    /** From `#EXT-X-KEY` / `#EXT-X-SESSION-KEY` of the HLS master playlist (only METHOD/KEYFORMAT/URI scheme). */
    val hlsKeyMethods: List<String> = emptyList(),
    val hlsKeyFormats: List<String> = emptyList(),
    val hlsKeyUriSchemes: List<String> = emptyList(),
    /** null = no lease opened; true = released right away. */
    val leaseReleased: Boolean? = null,
)

/** Pure parsing helpers for [PlayPathProbe] (unit-tested). */
object PlayPathProbeParser {
    private val attr = Regex("""([A-Z0-9-]+)=("([^"]*)"|[^,]*)""")

    /** METHOD, KEYFORMAT and the URI scheme of every key tag – never the URI itself. */
    fun hlsKeys(playlist: String): Triple<List<String>, List<String>, List<String>> {
        val methods = linkedSetOf<String>()
        val formats = linkedSetOf<String>()
        val schemes = linkedSetOf<String>()
        playlist.lineSequence()
            .filter { it.startsWith("#EXT-X-KEY:") || it.startsWith("#EXT-X-SESSION-KEY:") }
            .forEach { line ->
                attr.findAll(line.substringAfter(':')).forEach { m ->
                    val key = m.groupValues[1]
                    val value = m.groupValues[3].ifEmpty { m.groupValues[2] }
                    when (key) {
                        "METHOD" -> methods += value
                        "KEYFORMAT" -> formats += value
                        "URI" -> value.substringBefore(':', "").takeIf { it.isNotBlank() && it.length < 16 }?.let { schemes += it }
                    }
                }
            }
        return Triple(methods.toList(), formats.toList(), schemes.toList())
    }

    fun manifestKind(url: String): String {
        val path = url.substringBefore('?').lowercase()
        return when {
            path.endsWith(".m3u8") -> "m3u8"
            path.endsWith(".mpd") -> "mpd"
            else -> "other"
        }
    }

    fun host(url: String): String? = url.substringAfter("://", "").substringBefore('/').substringBefore('?').takeIf { it.isNotBlank() }

    /** Host + path, no query/fragment (the license endpoint is the same for everyone). */
    fun endpoint(url: String): String? = url.substringAfter("://", "").substringBefore('?').substringBefore('#').takeIf { it.isNotBlank() }
}
