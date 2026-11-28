package dev.emil.hikari.core.api.playback

import dev.emil.hikari.core.api.ApiConfig
import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.api.AuthSession
import dev.emil.hikari.core.api.HikariJson
import dev.emil.hikari.core.api.ResponseShapeRecorder
import dev.emil.hikari.core.api.TokenManager
import dev.emil.hikari.core.api.decode
import dev.emil.hikari.core.api.dto.ListResponse
import dev.emil.hikari.core.api.dto.PanelDto
import dev.emil.hikari.core.api.dto.toEpisode
import dev.emil.hikari.core.api.recordShape
import dev.emil.hikari.core.api.sanitizeCode
import dev.emil.hikari.core.api.statusToException
import dev.emil.hikari.core.api.textOrEmpty
import dev.emil.hikari.core.api.transport
import dev.emil.hikari.core.model.Playhead
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.http.takeFrom
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Playback protocol: stream lease (play / keepalive / release), Widevine license transport,
 * playhead sync, skip events and up-next. Every authenticated request uses the session's own
 * [dev.emil.hikari.core.api.ClientProfile] (TV user agent), the same identity as the sign-in,
 * otherwise the service answers 40016 "Outdated Token".
 *
 * Nothing here logs; URLs, tokens and license payloads never appear in exception messages.
 */
class PlaybackApi(
    private val http: HttpClient,
    private val tokens: TokenManager,
    private val config: () -> ApiConfig,
    private val recorder: ResponseShapeRecorder = ResponseShapeRecorder.None,
    private val staticBase: String = "https://static.crunchyroll.com",
) {
    private val base get() = config().baseUrl

    // ---- stream lease ----

    /** Opens a stream lease for [contentId] (an episode id or an audio version guid). */
    suspend fun play(contentId: String): PlayInfo {
        val session = tokens.validSession()
        val text = try {
            send(session, HttpMethod.Get, "$base/playback/v3/${contentId.path()}/tv/android_tv/play")
        } catch (e: ApiException.Unauthorized) {
            send(tokens.afterUnauthorized(session), HttpMethod.Get, "$base/playback/v3/${contentId.path()}/tv/android_tv/play")
        }
        val dto = decode<PlayDto>(text)
        if (dto.url.isBlank() || dto.token.isBlank()) throw ApiException.Decoding()
        return PlayInfo(
            contentId = contentId,
            manifestUrl = dto.url,
            token = VideoToken(dto.token),
            audioLocale = dto.audioLocale,
            hardSubs = dto.hardSubs.mapNotNull { (k, v) -> v.url.takeIf { it.startsWith("https://") }?.let { k to it } }.toMap(),
            softSubs = dto.subtitles.values
                .filter { it.url.startsWith("https://") && it.language.isNotBlank() && it.language != "none" }
                .map { SoftSubtitle(it.language, it.format.lowercase(), it.url) },
            versions = dto.versions.filter { it.guid.isNotBlank() }.map { AudioVersion(it.guid, it.audioLocale, it.original) },
            session = StreamSessionInfo(
                renewSeconds = dto.session.renewSeconds.coerceIn(15, 300),
                maximumPauseSeconds = dto.session.maximumPauseSeconds.takeIf { it > 0 } ?: 600,
                usesStreamLimits = dto.session.usesStreamLimits,
            ),
            drmUrl = dto.drm?.drmUrl?.takeIf { it.startsWith("https://") },
            accountId = session.accountId,
        )
    }

    /**
     * Debug feasibility check (iOS/FairPlay): requests the play path `{device}/{platform}` exactly
     * once with the current identity, reads only the HLS master playlist (no segments, no keys),
     * and releases the lease immediately. Never retries; never throws for HTTP errors.
     */
    suspend fun probePlayPath(contentId: String, device: String, platform: String): PlayPathProbe {
        val path = "$device/$platform"
        val session = tokens.validSession()
        val response = transport {
            http.request("$base/playback/v3/${contentId.path()}/${device.path()}/${platform.path()}/play") {
                method = HttpMethod.Get
                authHeaders(session)
            }
        }
        val status = response.status.value
        val text = response.textOrEmpty()
        val obj = runCatching { HikariJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
        if (status !in 200..299 || obj == null) {
            val code = obj?.let { o -> listOf("code", "error", "message").firstNotNullOfOrNull { k -> (o[k] as? JsonPrimitive)?.contentOrNull } }
            return PlayPathProbe(path, status, errorCode = code?.take(80) ?: "HTTP $status", responseKeys = obj?.keys?.sorted().orEmpty())
        }
        val dto = runCatching { HikariJson.decodeFromJsonElement(PlayDto.serializer(), obj) }.getOrNull()
        val providers = buildList {
            dto?.drm?.name?.takeIf { it.isNotBlank() }?.let { add(it) }
            (obj["drms"] as? kotlinx.serialization.json.JsonArray)?.forEach { e ->
                ((e as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull?.let { add(it) }
            }
        }.distinct()
        val manifest = dto?.url.orEmpty()
        val kind = manifest.takeIf { it.isNotBlank() }?.let(PlayPathProbeParser::manifestKind)
        var keys = Triple(emptyList<String>(), emptyList<String>(), emptyList<String>())
        val info = if (dto != null && dto.token.isNotBlank()) {
            PlayInfo(contentId, manifest, VideoToken(dto.token), dto.audioLocale, emptyMap(), emptyList(), emptyList(), StreamSessionInfo(60, 600, true), null, session.accountId)
        } else null
        if (kind == "m3u8" && info != null) {
            // the master playlist only (text); segments and keys are never fetched
            keys = runCatching {
                val playlist = transport { http.request(manifestUrl(info)) { method = HttpMethod.Get } }
                PlayPathProbeParser.hlsKeys(playlist.textOrEmpty())
            }.getOrDefault(keys)
        }
        val released = info?.let { runCatching { withContext(NonCancellable) { release(it) } }.isSuccess }
        return PlayPathProbe(
            path = path,
            httpStatus = status,
            responseKeys = obj.keys.sorted(),
            manifestKind = kind,
            manifestHost = manifest.takeIf { it.isNotBlank() }?.let(PlayPathProbeParser::host),
            drmProviders = providers,
            licenseEndpoint = dto?.drm?.drmUrl?.takeIf { it.startsWith("https://") }?.let(PlayPathProbeParser::endpoint),
            hlsKeyMethods = keys.first,
            hlsKeyFormats = keys.second,
            hlsKeyUriSchemes = keys.third,
            leaseReleased = released,
        )
    }

    /** Manifest URL with the lease parameters the service requires. */
    fun manifestUrl(info: PlayInfo, variantUrl: String = info.manifestUrl): String =
        URLBuilder().takeFrom(variantUrl).apply {
            parameters["accountid"] = info.accountId
            parameters["playbackGuid"] = info.token.reveal()
        }.buildString()

    /** PATCH keepalive with the current playhead (seconds) as query and multipart `position`. */
    suspend fun keepAlive(info: PlayInfo, playheadSeconds: Long) {
        val session = tokens.validSession()
        transport {
            val response = http.submitFormWithBinaryData(
                url = "$base/playback/v1/token/${info.contentId.path()}/${info.token.reveal().path()}/keepAlive?playhead=$playheadSeconds",
                formData = formData { append("position", playheadSeconds.toString()) },
            ) {
                method = HttpMethod.Patch
                authHeaders(session)
            }
            val status = response.status.value
            if (status !in 200..299) throw leaseError(status, response.textOrEmpty())
        }
    }

    /**
     * Releases exactly this lease. Uses the current session if it still belongs to the lease's
     * account, otherwise does nothing (never touches another account's streams).
     */
    suspend fun release(info: PlayInfo) {
        val session = tokens.session.value ?: return
        if (session.accountId != info.accountId) return
        val valid = runCatching { tokens.validSession() }.getOrDefault(session)
        transport {
            val response = http.request("$base/playback/v1/token/${info.contentId.path()}/${info.token.reveal().path()}") {
                method = HttpMethod.Delete
                authHeaders(valid)
            }
            val status = response.status.value
            // 404/410: already gone server-side – that's the desired end state
            if (status !in 200..299 && status != 404 && status != 410) throw leaseError(status, response.textOrEmpty())
        }
    }

    /** Releases a lease remembered from a previous app run (crash/kill recovery). */
    suspend fun releaseOrphan(contentId: String, token: VideoToken, accountId: String) {
        release(
            PlayInfo(
                contentId, "", token, "", emptyMap(), emptyList(), emptyList(),
                StreamSessionInfo(60, 600, true), null, accountId,
            ),
        )
    }

    // ---- DRM ----

    /**
     * Widevine license exchange. Returns the raw license bytes for the platform CDM, whether the
     * proxy answered with binary data or a JSON/base64 envelope.
     */
    suspend fun license(challenge: ByteArray, info: PlayInfo): ByteArray {
        val session = tokens.validSession()
        val url = info.drmUrl ?: DEFAULT_LICENSE_URL
        return transport {
            val response = http.request(url) {
                method = HttpMethod.Post
                authHeaders(session)
                header("X-Cr-Content-Id", info.contentId)
                header("X-Cr-Video-Token", info.token.reveal())
                contentType(ContentType.Application.OctetStream)
                setBody(challenge)
            }
            val bytes = response.readRawBytes()
            val status = response.status.value
            if (status !in 200..299) throw leaseError(status, bytes.decodeToString())
            LicenseCodec.decode(bytes, response.headers[HttpHeaders.ContentType])
        }
    }

    // ---- account progress ----

    suspend fun setPlayhead(contentId: String, playheadSeconds: Long) {
        val session = tokens.validSession()
        transport {
            val response = http.request("$base/content/v2/${session.accountId.path()}/playheads") {
                method = HttpMethod.Post
                authHeaders(session)
                parameter("locale", config().locale)
                contentType(ContentType.Application.Json)
                setBody(PlayheadBody(contentId, playheadSeconds))
            }
            val status = response.status.value
            if (status !in 200..299) throw statusToException(status, response.textOrEmpty())
        }
    }

    /** Next episode after [episodeId]; null = there is none (final episode). Errors throw. */
    suspend fun upNext(episodeId: String, seriesId: String): UpNext? {
        val session = tokens.validSession()
        val text = send(session, HttpMethod.Get, "$base/content/v2/discover/up_next/${episodeId.path()}") {
            parameter("locale", config().locale)
            config().preferredAudioLocale?.let { parameter("preferred_audio_language", it) }
        }
        val entry = decode<ListResponse<UpNextDto>>(text).data.firstOrNull() ?: return null
        val episode = entry.panel?.toEpisode() ?: return null
        if (episode.id == episodeId || (seriesId.isNotBlank() && episode.seriesId != seriesId)) return null
        return UpNext(episode, Playhead(episode.id, entry.playhead, entry.fullyWatched))
    }

    // ---- skip events (public, no auth) ----

    /**
     * Recap/intro/credits/preview times. Never blocks playback: 5 s timeout per source, any
     * failure → [SkipEvents.None]. Only finite, non-negative, increasing ranges are kept.
     */
    suspend fun skipEvents(contentId: String): SkipEvents {
        val primary = fetchJson("$staticBase/skip-events/production/${contentId.path()}.json")
            ?.let { SkipEventsParser.parseSkipEvents(it) }
        if (primary != null && primary.segments.isNotEmpty()) return primary
        val legacy = fetchJson("$staticBase/datalab-intro-v2/${contentId.path()}.json")
            ?.let { SkipEventsParser.parseLegacyIntro(it) }
        return legacy ?: primary ?: SkipEvents.None
    }

    private suspend fun fetchJson(url: String): JsonElement? = runCatching {
        transport {
            val response = http.get(url) {
                timeout { requestTimeoutMillis = 5_000; connectTimeoutMillis = 5_000; socketTimeoutMillis = 5_000 }
            }
            if (response.status.value !in 200..299) return@transport null
            HikariJson.parseToJsonElement(response.textOrEmpty())
        }
    }.getOrNull()

    // ---- plumbing ----

    private fun io.ktor.client.request.HttpRequestBuilder.authHeaders(session: AuthSession) {
        header(HttpHeaders.Authorization, "Bearer ${session.accessToken.reveal()}")
        header(HttpHeaders.UserAgent, session.client.tvUserAgent)
    }

    private suspend fun send(
        session: AuthSession,
        method: HttpMethod,
        url: String,
        block: io.ktor.client.request.HttpRequestBuilder.() -> Unit = {},
    ): String = transport {
        val response = http.request(url) {
            this.method = method
            authHeaders(session)
            header(HttpHeaders.Accept, "application/json")
            block()
        }
        val text = response.textOrEmpty()
        response.recordShape(recorder, text)
        val status = response.status.value
        if (status !in 200..299) throw leaseError(status, text)
        text
    }

    private fun String.path() = encodeURLPathPart()

    companion object {
        const val DEFAULT_LICENSE_URL = "https://cr-license-proxy.prd.crunchyrollsvc.com/v1/license/widevine"
    }
}

/** Maps play/lease errors; the body is only searched for known codes, never echoed. */
internal fun leaseError(status: Int, body: String): ApiException {
    val obj = runCatching { HikariJson.parseToJsonElement(body) as? JsonObject }.getOrNull()
    val codes = listOfNotNull(
        (obj?.get("code") as? JsonPrimitive)?.contentOrNull,
        (obj?.get("error") as? JsonPrimitive)?.contentOrNull,
        (obj?.get("error_code") as? JsonPrimitive)?.contentOrNull,
    ) + listOfNotNull((obj?.get("code") as? JsonPrimitive)?.doubleOrNull?.toLong()?.toString())
    val joined = codes.joinToString(" ").uppercase()
    return when {
        "TOO_MANY_ACTIVE_STREAMS" in joined || status == 420 -> ApiException.TooManyStreams()
        "40016" in joined || "OUTDATED" in joined -> ApiException.OutdatedToken()
        status == 401 -> ApiException.Unauthorized()
        status == 403 -> ApiException.Forbidden(sanitizeCode(codes.firstOrNull()))
        else -> statusToException(status, body)
    }
}

@Serializable
private data class PlayheadBody(
    @SerialName("content_id") val contentId: String,
    @SerialName("playhead") val playhead: Long,
)

@Serializable
internal data class PlayDto(
    val url: String = "",
    val token: String = "",
    val audioLocale: String = "",
    val hardSubs: Map<String, HardSubDto> = emptyMap(),
    val subtitles: Map<String, SubtitleDto> = emptyMap(),
    val versions: List<VersionDto> = emptyList(),
    val session: SessionDto = SessionDto(),
    val drm: DrmDto? = null,
)

@Serializable
internal data class HardSubDto(val hlang: String = "", val url: String = "", val quality: String = "")

@Serializable
internal data class SubtitleDto(val format: String = "", val language: String = "", val url: String = "")

@Serializable
internal data class VersionDto(
    val guid: String = "",
    @SerialName("audio_locale") val audioLocale: String = "",
    val original: Boolean = false,
    @SerialName("media_guid") val mediaGuid: String = "",
)

@Serializable
internal data class SessionDto(
    val renewSeconds: Int = 60,
    val maximumPauseSeconds: Int = 0,
    val usesStreamLimits: Boolean = true,
)

@Serializable
internal data class DrmDto(val name: String = "", val drmUrl: String = "")

@Serializable
internal data class UpNextDto(
    val panel: PanelDto? = null,
    val playhead: Long = 0,
    @SerialName("fully_watched") val fullyWatched: Boolean = false,
    @SerialName("never_watched") val neverWatched: Boolean = false,
)
