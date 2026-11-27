package dev.emil.hikari.core.api.anilist

import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.api.HikariJson
import dev.emil.hikari.core.api.textOrEmpty
import dev.emil.hikari.core.api.transport
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlin.jvm.JvmInline
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

@JvmInline
@Serializable
value class AniListToken(private val value: String) {
    fun reveal(): String = value
    override fun toString(): String = "AniListToken(***)"
}

enum class AniListStatus { CURRENT, PLANNING, COMPLETED, DROPPED, PAUSED, REPEATING }

data class AniListEntry(val status: AniListStatus?, val progress: Int, val repeat: Int, val score: Double)

enum class RelationType { SEQUEL, PREQUEL, SIDE_STORY, PARENT, ALTERNATIVE, OTHER }

data class AniListRelation(val type: RelationType, val media: AniListMedia)

data class AniListMedia(
    val id: Int,
    val romaji: String?,
    val english: String?,
    val native: String?,
    val synonyms: List<String>,
    /** TV, TV_SHORT, MOVIE, SPECIAL, OVA, ONA, MUSIC */
    val format: String?,
    val episodes: Int?,
    val year: Int?,
    val coverUrl: String?,
    val meanScore: Int?,
    /** Crunchyroll series IDs from `externalLinks` (e.g. …/series/GRDV0019R/…). */
    val crunchyrollSeriesIds: Set<String>,
    val relations: List<AniListRelation> = emptyList(),
    val entry: AniListEntry? = null,
) {
    val titles: List<String> get() = listOfNotNull(romaji, english, native) + synonyms
    val displayTitle: String get() = english ?: romaji ?: native ?: "#$id"
}

data class AniListViewer(val id: Int, val name: String, val avatarUrl: String? = null)

/** AniList-specific failures (rate limit carries the server's wait time). */
sealed class AniListException(message: String) : Exception(message) {
    class Unauthorized : AniListException("anilist unauthorized")
    class RateLimited(val retryAfterSeconds: Int) : AniListException("anilist rate limited")
    class Failed(val status: Int) : AniListException("anilist failed $status")
}

/**
 * AniList GraphQL client. The token is only written into the Authorization header; it never
 * appears in exceptions or toString.
 */
class AniListApi(
    private val http: HttpClient,
    private val endpoint: String = "https://graphql.anilist.co",
) {
    suspend fun viewer(token: AniListToken): AniListViewer {
        val data = query(token, "query { Viewer { id name avatar { medium } } }", buildJsonObject {})
        val v = data["Viewer"]!!.jsonObject
        val avatar = (v["avatar"] as? kotlinx.serialization.json.JsonObject)?.str("medium")?.takeIf { it.startsWith("https://") }
        return AniListViewer(v.int("id") ?: throw ApiException.Decoding(), v.str("name") ?: "", avatar)
    }

    suspend fun searchAnime(token: AniListToken?, search: String, perPage: Int = 15): List<AniListMedia> {
        val data = query(
            token,
            "query (\$search: String, \$perPage: Int) { Page(page: 1, perPage: \$perPage) { media(search: \$search, type: ANIME) { $MEDIA_FIELDS } } }",
            buildJsonObject { put("search", search); put("perPage", perPage) },
        )
        return data["Page"]!!.jsonObject["media"]!!.jsonArray.map { parseMedia(it.jsonObject) }
    }

    suspend fun media(token: AniListToken?, id: Int): AniListMedia {
        val data = query(token, "query (\$id: Int) { Media(id: \$id, type: ANIME) { $MEDIA_FIELDS } }", buildJsonObject { put("id", id) })
        return parseMedia(data["Media"]?.jsonObject ?: throw ApiException.NotFound())
    }

    suspend fun saveEntry(token: AniListToken, mediaId: Int, progress: Int?, status: AniListStatus?, repeat: Int? = null): AniListEntry {
        val data = query(
            token,
            "mutation (\$mediaId: Int, \$progress: Int, \$status: MediaListStatus, \$repeat: Int) { " +
                "SaveMediaListEntry(mediaId: \$mediaId, progress: \$progress, status: \$status, repeat: \$repeat) { status progress repeat score } }",
            buildJsonObject {
                put("mediaId", mediaId)
                progress?.let { put("progress", it) }
                status?.let { put("status", it.name) }
                repeat?.let { put("repeat", it) }
            },
        )
        return parseEntry(data["SaveMediaListEntry"]!!.jsonObject)!!
    }

    private suspend fun query(token: AniListToken?, query: String, variables: JsonObject): JsonObject = transport {
        val response = http.post(endpoint) {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Accept, "application/json")
            token?.let { header(HttpHeaders.Authorization, "Bearer ${it.reveal()}") }
            setBody(buildJsonObject { put("query", query); put("variables", variables) }.toString())
        }
        val status = response.status.value
        val text = response.textOrEmpty()
        when {
            status == 429 -> {
                val wait = response.headers["Retry-After"]?.toIntOrNull()
                    ?: response.headers["X-RateLimit-Reset"]?.toLongOrNull()?.let { reset ->
                        (reset - kotlin.time.Clock.System.now().epochSeconds).toInt()
                    }
                    ?: 60
                throw AniListException.RateLimited(wait.coerceIn(1, 3600))
            }
            status == 401 || (status == 400 && text.contains("Invalid token", ignoreCase = true)) -> throw AniListException.Unauthorized()
            status !in 200..299 -> throw AniListException.Failed(status)
        }
        val root = runCatching { HikariJson.parseToJsonElement(text).jsonObject }.getOrElse { throw ApiException.Decoding(it) }
        val errors = root["errors"]?.let { runCatching { it.jsonArray }.getOrNull() }
        if (!errors.isNullOrEmpty() && root["data"].let { it == null || it.toString() == "null" }) {
            val unauthorized = errors.any { it.toString().contains("Invalid token", true) || it.toString().contains("Unauthorized", true) }
            throw if (unauthorized) AniListException.Unauthorized() else AniListException.Failed(status)
        }
        root["data"]?.jsonObject ?: throw ApiException.Decoding()
    }

    companion object {
        private const val CORE_FIELDS =
            "id title { romaji english native } synonyms format episodes seasonYear startDate { year } " +
                "coverImage { medium } meanScore externalLinks { site url }"

        private const val MEDIA_FIELDS = CORE_FIELDS +
            " relations { edges { relationType node { $CORE_FIELDS type } } }" +
            " mediaListEntry { status progress repeat score }"

        private val CR_SERIES = Regex("crunchyroll\\.com/(?:[a-z]{2}(?:-[a-z]{2})?/)?series/([A-Z0-9]+)", RegexOption.IGNORE_CASE)

        internal fun crunchyrollIds(obj: JsonObject): Set<String> =
            obj["externalLinks"]?.let { runCatching { it.jsonArray }.getOrNull() }.orEmpty().mapNotNull { link ->
                val url = link.jsonObject.str("url") ?: return@mapNotNull null
                CR_SERIES.find(url)?.groupValues?.get(1)?.uppercase()
            }.toSet()

        internal fun parseMedia(obj: JsonObject, withRelations: Boolean = true): AniListMedia {
            val title = obj["title"]?.jsonObject
            val relations = if (!withRelations) emptyList() else obj["relations"]?.jsonObject?.get("edges")
                ?.let { runCatching { it.jsonArray }.getOrNull() }.orEmpty().mapNotNull { edge ->
                    val e = edge.jsonObject
                    val node = e["node"]?.jsonObject ?: return@mapNotNull null
                    if (node.str("type") != null && node.str("type") != "ANIME") return@mapNotNull null
                    val type = runCatching { RelationType.valueOf(e.str("relationType") ?: "OTHER") }.getOrDefault(RelationType.OTHER)
                    AniListRelation(type, parseMedia(node, withRelations = false))
                }
            return AniListMedia(
                id = obj.int("id") ?: throw ApiException.Decoding(),
                romaji = title?.str("romaji"),
                english = title?.str("english"),
                native = title?.str("native"),
                synonyms = obj["synonyms"]?.let { runCatching { it.jsonArray }.getOrNull() }.orEmpty().mapNotNull { it.primitiveOrNull() },
                format = obj.str("format"),
                episodes = obj.int("episodes"),
                year = obj.int("seasonYear") ?: obj["startDate"]?.let { runCatching { it.jsonObject }.getOrNull() }?.int("year"),
                coverUrl = obj["coverImage"]?.let { runCatching { it.jsonObject }.getOrNull() }?.str("medium"),
                meanScore = obj.int("meanScore"),
                crunchyrollSeriesIds = crunchyrollIds(obj),
                relations = relations,
                entry = obj["mediaListEntry"]?.let { runCatching { it.jsonObject }.getOrNull() }?.let { parseEntry(it) },
            )
        }

        internal fun parseEntry(obj: JsonObject): AniListEntry? = AniListEntry(
            status = obj.str("status")?.let { runCatching { AniListStatus.valueOf(it) }.getOrNull() },
            progress = obj.int("progress") ?: 0,
            repeat = obj.int("repeat") ?: 0,
            score = obj["score"]?.primitiveOrNull()?.toDoubleOrNull() ?: 0.0,
        )

        private fun JsonObject.str(key: String): String? = this[key]?.primitiveOrNull()
        private fun JsonObject.int(key: String): Int? = this[key]?.primitiveOrNull()?.toDoubleOrNull()?.toInt()
        private fun JsonElement.primitiveOrNull(): String? =
            (this as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content
    }
}
