package dev.emil.hikari.core.api

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Debug hook: receives the *structure* of API responses (keys and types only).
 * Release builds use [None]; the auth endpoint is never reported.
 */
interface ResponseShapeRecorder {
    val enabled: Boolean
    fun record(endpoint: String, status: Int, shape: List<String>)

    companion object {
        val None = object : ResponseShapeRecorder {
            override val enabled = false
            override fun record(endpoint: String, status: Int, shape: List<String>) = Unit
        }
    }
}

object JsonShape {
    private const val MAX_DEPTH = 12
    private const val MAX_LINES = 400

    /** Keys whose value is a service error code and may be shown for error responses. */
    private val ERROR_KEYS = setOf("code", "type", "error", "error_code", "error_type", "__class__")

    /**
     * Describes [element] as sorted `path: type` lines. Values are never included;
     * object keys that look like IDs are replaced by `{key}`.
     *
     * With [includeErrorCodes] (non-2xx responses only) the values of well-known error-code
     * keys are appended, e.g. `$.code: string = "access.forbidden"` — but only if they look
     * like a bounded code (letters, digits, `._-`) and not like an ID or token.
     */
    fun describe(element: JsonElement, includeErrorCodes: Boolean = false): List<String> {
        val types = linkedMapOf<String, MutableSet<String>>()
        val codes = linkedMapOf<String, String>()
        walk(element, "$", null, 0, types, codes.takeIf { includeErrorCodes })
        return types.entries
            .sortedBy { it.key }
            .take(MAX_LINES)
            .map { (path, t) ->
                val base = "$path: ${t.sorted().joinToString("|")}"
                codes[path]?.let { "$base = \"$it\"" } ?: base
            }
    }

    private fun walk(
        e: JsonElement,
        path: String,
        key: String?,
        depth: Int,
        out: MutableMap<String, MutableSet<String>>,
        codes: MutableMap<String, String>?,
    ) {
        out.getOrPut(path) { mutableSetOf() }.add(typeOf(e))
        if (codes != null && key != null && key.lowercase() in ERROR_KEYS && e is JsonPrimitive && e !is JsonNull) {
            safeCode(e)?.let { codes[path] = it }
        }
        if (depth >= MAX_DEPTH) return
        when (e) {
            is JsonObject -> e.forEach { (k, v) -> walk(v, "$path.${maskKey(k)}", k, depth + 1, out, codes) }
            is JsonArray -> e.forEach { walk(it, "$path[]", null, depth + 1, out, codes) }
            else -> Unit
        }
    }

    private val codeChars = Regex("^[A-Za-z0-9._:/ -]{1,80}$")
    private val codeSeparators = Regex("[._:/ -]+")
    private val uuidAnywhere = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    /**
     * Error codes may look like `accounts.get.forbidden` or `forbidden: profile`. Allowed are
     * short strings of letters/digits/separators; any part that looks like an ID is masked,
     * anything resembling a credential is dropped entirely.
     */
    private fun safeCode(p: JsonPrimitive): String? {
        val v = p.content.trim()
        if (!p.isString) return v.takeIf { it.length <= 6 && it.all(Char::isDigit) }
        if (!codeChars.matches(v) || v.contains("bearer", ignoreCase = true) || v.contains("token", ignoreCase = true) && v.length > 40) return null
        val masked = uuidAnywhere.replace(v, "{id}")
        val parts = masked.split(codeSeparators).filter { it.isNotEmpty() && it != "{id}" }
        if (parts.any { it.length > 24 }) return null
        return parts.fold(masked) { acc, part -> if (PathNormalizer.looksLikeId(part)) acc.replace(part, "{id}") else acc }
    }

    private fun typeOf(e: JsonElement): String = when (e) {
        is JsonObject -> "object"
        is JsonArray -> "array"
        JsonNull -> "null"
        is JsonPrimitive -> when {
            e.isString -> "string"
            e.booleanOrNull != null -> "bool"
            e.doubleOrNull != null -> "number"
            else -> "unknown"
        }
    }

    private fun maskKey(k: String): String = if (PathNormalizer.looksLikeId(k)) "{key}" else k
}

object PathNormalizer {
    private val uuid = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val upperId = Regex("^[A-Z0-9]{6,}$")

    fun looksLikeId(s: String): Boolean =
        uuid.matches(s) || upperId.matches(s) ||
            (s.length >= 8 && s.any(Char::isDigit) && s.any(Char::isLetter)) ||
            s.contains(',') || s.contains('@')

    /** `/content/v2/cms/series/GRDV0019R/seasons` → `/content/v2/cms/series/{id}/seasons`; query dropped. */
    fun normalize(path: String): String =
        path.substringBefore('?').split('/').joinToString("/") { seg ->
            if (seg.isNotEmpty() && looksLikeId(seg)) "{id}" else seg
        }
}
