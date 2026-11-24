package dev.emil.hikari.core.api.playback

import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.api.HikariJson
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * The license proxy answers either with the raw Widevine license or with a JSON envelope
 * `{"license":"<base64>", …}`. Only the platform CDM interprets the bytes; nothing is inspected
 * or stored here.
 */
object LicenseCodec {
    fun decode(body: ByteArray, contentType: String?): ByteArray {
        if (body.isEmpty()) throw ApiException.Decoding()
        val looksJson = contentType?.contains("json", ignoreCase = true) == true || body.firstNonSpace() == '{'.code.toByte()
        if (!looksJson) return body
        val obj = runCatching { HikariJson.parseToJsonElement(body.decodeToString()) as? JsonObject }.getOrNull()
            ?: return body // binary that happens to start with '{'
        val b64 = (obj["license"] as? JsonPrimitive)?.contentOrNull ?: throw ApiException.Decoding()
        return runCatching { Base64.Default.decode(b64.trim()) }
            .recoverCatching { Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(b64.trim()) }
            .getOrElse { throw ApiException.Decoding() }
            .also { if (it.isEmpty()) throw ApiException.Decoding() }
    }

    private fun ByteArray.firstNonSpace(): Byte? = firstOrNull { it != ' '.code.toByte() && it != '\n'.code.toByte() && it != '\r'.code.toByte() && it != '\t'.code.toByte() }
}

/** Validates skip metadata; anything not trustworthy is dropped instead of guessed. */
object SkipEventsParser {
    private const val MAX_SECONDS = 6 * 3600.0

    fun parseSkipEvents(json: JsonElement): SkipEvents {
        val obj = json as? JsonObject ?: return SkipEvents.None
        val segments = listOf(
            "recap" to SkipType.Recap,
            "intro" to SkipType.Intro,
            "credits" to SkipType.Credits,
            "preview" to SkipType.Preview,
        ).mapNotNull { (key, type) ->
            val e = obj[key] as? JsonObject ?: return@mapNotNull null
            segment(type, e["start"], e["end"])
        }
        return SkipEvents(segments.sortedBy { it.startMs })
    }

    /** Legacy `datalab-intro-v2`: `startTime` / `endTime` in seconds (intro only). */
    fun parseLegacyIntro(json: JsonElement): SkipEvents {
        val obj = json as? JsonObject ?: return SkipEvents.None
        return SkipEvents(listOfNotNull(segment(SkipType.Intro, obj["startTime"], obj["endTime"])))
    }

    private fun segment(type: SkipType, start: JsonElement?, end: JsonElement?): SkipSegment? {
        val s = (start as? JsonPrimitive)?.doubleOrNull ?: return null
        val e = (end as? JsonPrimitive)?.doubleOrNull ?: return null
        if (!s.isFinite() || !e.isFinite() || s < 0 || e <= s || e > MAX_SECONDS) return null
        return SkipSegment(type, (s * 1000).toLong(), (e * 1000).toLong())
    }
}
