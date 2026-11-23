package dev.emil.hikari.core.api

import dev.emil.hikari.core.api.dto.AddWatchlistBody
import dev.emil.hikari.core.api.dto.EpisodeDto
import dev.emil.hikari.core.api.dto.HistoryEntryDto
import dev.emil.hikari.core.api.dto.ListResponse
import dev.emil.hikari.core.api.dto.MultiProfileDto
import dev.emil.hikari.core.api.dto.PanelDto
import dev.emil.hikari.core.api.dto.PlayheadDto
import dev.emil.hikari.core.api.dto.SearchGroupDto
import dev.emil.hikari.core.api.dto.SeasonDto
import dev.emil.hikari.core.api.dto.SeriesDto
import dev.emil.hikari.core.api.dto.WatchlistEntryDto
import dev.emil.hikari.core.api.dto.WatchlistStatusDto
import dev.emil.hikari.core.api.dto.toDetail
import dev.emil.hikari.core.api.dto.toEpisode
import dev.emil.hikari.core.api.dto.toPlayhead
import dev.emil.hikari.core.api.dto.toProfile
import dev.emil.hikari.core.api.dto.toSeason
import dev.emil.hikari.core.api.dto.toSeriesSummary
import dev.emil.hikari.core.api.dto.toSummary
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.Playhead
import dev.emil.hikari.core.model.Profile
import dev.emil.hikari.core.model.Season
import dev.emil.hikari.core.model.SeriesDetail
import dev.emil.hikari.core.model.SeriesSummary
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart

/** Request-wide settings that are not part of the client identity. */
data class ApiConfig(
    val locale: String = "en-US",
    val preferredAudioLocale: String? = null,
    val baseUrl: String = AuthApi.DEFAULT_BASE_URL,
)

/** Watch-history entry: an episode plus the saved position. */
data class HistoryItem(val episode: Episode, val playhead: Playhead, val datePlayed: String)

/**
 * Watchlist entry; the service returns the *next* episode panel per series plus its
 * playhead, which also serves as a "continue watching" source.
 */
data class WatchlistItem(
    val seriesId: String,
    val seriesTitle: String,
    val episode: Episode?,
    val playhead: Playhead? = null,
    val neverWatched: Boolean = false,
)

class CrunchyrollApi(
    private val http: HttpClient,
    private val tokens: TokenManager,
    private val config: () -> ApiConfig,
    private val recorder: ResponseShapeRecorder = ResponseShapeRecorder.None,
) {
    // ---- accounts ----

    suspend fun profiles(): List<Profile> =
        get<MultiProfileDto>("/accounts/v1/me/multiprofile", locale = false).profiles.map { it.toProfile() }

    // ---- discover ----

    suspend fun browse(sortBy: String = "popularity", count: Int = 20, start: Int = 0): List<SeriesSummary> =
        get<ListResponse<PanelDto>>("/content/v2/discover/browse") {
            parameter("sort_by", sortBy)
            parameter("n", count)
            parameter("start", start)
            parameter("type", "series")
        }.data.filter { it.type == "series" || it.seriesMetadata != null }.map { it.toSeriesSummary() }

    suspend fun search(query: String, count: Int = 30): List<SeriesSummary> {
        val groups = get<ListResponse<SearchGroupDto>>("/content/v2/discover/search") {
            parameter("q", query)
            parameter("n", count)
            parameter("type", "series")
        }.data
        val items = groups.firstOrNull { it.type == "series" }?.items ?: groups.flatMap { it.items }
        return items.filter { it.type == "series" || it.seriesMetadata != null }
            .distinctBy { it.id }
            .map { it.toSeriesSummary() }
    }

    suspend fun watchHistory(pageSize: Int = 30): List<HistoryItem> = authed { s ->
        // same parameter set as crunchyroll-rs / crunchyroll-linux: page + page_size (+ locale, audio)
        call<ListResponse<HistoryEntryDto>>(s, HttpMethod.Get, "/content/v2/${s.accountId.path()}/watch-history") {
            parameter("page", 1)
            parameter("page_size", pageSize)
        }
    }.data.mapNotNull { entry ->
        val episode = entry.panel?.toEpisode() ?: return@mapNotNull null
        HistoryItem(episode, Playhead(episode.id, entry.playhead, entry.fullyWatched), entry.datePlayed)
    }

    suspend fun watchlist(count: Int = 50): List<WatchlistItem> = authed { s ->
        call<ListResponse<WatchlistEntryDto>>(s, HttpMethod.Get, "/content/v2/discover/${s.accountId.path()}/watchlist") {
            parameter("n", count)
            parameter("order", "desc")
            parameter("sort_by", "date_updated")
        }
    }.data.mapNotNull { entry ->
        val panel = entry.panel ?: return@mapNotNull null
        val episode = panel.toEpisode()
        when {
            episode != null && episode.seriesId.isNotBlank() ->
                WatchlistItem(
                    seriesId = episode.seriesId,
                    seriesTitle = episode.seriesTitle,
                    episode = episode,
                    playhead = Playhead(episode.id, entry.playhead, entry.fullyWatched),
                    neverWatched = entry.neverWatched,
                )
            panel.type == "series" -> WatchlistItem(panel.id, panel.title, null)
            else -> null
        }
    }

    // ---- cms ----

    suspend fun series(id: String): SeriesDetail =
        get<ListResponse<SeriesDto>>("/content/v2/cms/series/${id.path()}").data.firstOrNull()?.toDetail()
            ?: throw ApiException.NotFound()

    /** Hydrates several series at once (used for watchlist entries). */
    suspend fun seriesBatch(ids: List<String>): List<SeriesSummary> {
        if (ids.isEmpty()) return emptyList()
        // cms/objects returns discover-style panels with nested series_metadata
        return ids.chunked(50).flatMap { chunk ->
            get<ListResponse<PanelDto>>("/content/v2/cms/objects/${chunk.joinToString(",") { it.path() }}").data
        }.filter { it.type == "series" || it.seriesMetadata != null }.map { it.toSeriesSummary() }
    }

    suspend fun seasons(seriesId: String): List<Season> =
        get<ListResponse<SeasonDto>>("/content/v2/cms/series/${seriesId.path()}/seasons").data
            .map { it.toSeason().let { s -> if (s.seriesId.isBlank()) s.copy(seriesId = seriesId) else s } }
            .sortedBy { it.seasonNumber }

    suspend fun episodes(seasonId: String): List<Episode> =
        get<ListResponse<EpisodeDto>>("/content/v2/cms/seasons/${seasonId.path()}/episodes").data
            .map { it.toEpisode() }
            .sortedBy { it.sequenceNumber }

    // ---- account content ----

    suspend fun playheads(contentIds: List<String>): Map<String, Playhead> {
        if (contentIds.isEmpty()) return emptyMap()
        return contentIds.chunked(50).flatMap { chunk ->
            authed { s ->
                call<ListResponse<PlayheadDto>>(s, HttpMethod.Get, "/content/v2/${s.accountId.path()}/playheads") {
                    parameter("content_ids", chunk.joinToString(","))
                }
            }.data
        }.associate { it.contentId to it.toPlayhead() }
    }

    suspend fun isInWatchlist(seriesId: String): Boolean = authed { s ->
        call<ListResponse<WatchlistStatusDto>>(s, HttpMethod.Get, "/content/v2/${s.accountId.path()}/watchlist") {
            parameter("content_ids", seriesId)
        }
    }.data.any { it.id == seriesId }

    suspend fun addToWatchlist(seriesId: String) {
        authed { s ->
            callUnit(s, HttpMethod.Post, "/content/v2/${s.accountId.path()}/watchlist") {
                contentType(ContentType.Application.Json)
                setBody(AddWatchlistBody(seriesId))
            }
        }
    }

    suspend fun removeFromWatchlist(seriesId: String) {
        authed { s ->
            callUnit(s, HttpMethod.Delete, "/content/v2/${s.accountId.path()}/watchlist/${seriesId.path()}")
        }
    }

    // ---- diagnostics (debug builds call this; unused and stripped in release) ----

    /**
     * Read-only GET used by the debug endpoint test. `{account}` / `{profile}` in
     * [pathTemplate] are filled from the session. The response is reported to the shape
     * recorder under [label]; only the HTTP status is returned. Never call with mutating paths.
     */
    suspend fun debugProbe(
        label: String,
        pathTemplate: String,
        params: List<Pair<String, String>>,
        sendTvAgent: Boolean = true,
        baseUrl: String? = null,
    ): Int {
        val s = tokens.validSession()
        val path = pathTemplate
            .replace("{account}", s.accountId.path())
            .replace("{profile}", (s.profileId ?: "").path())
        return transport {
            val response = http.request("${baseUrl ?: config().baseUrl}$path") {
                method = HttpMethod.Get
                header(HttpHeaders.Authorization, "Bearer ${s.accessToken.reveal()}")
                if (sendTvAgent) header(HttpHeaders.UserAgent, s.client.tvUserAgent)
                header(HttpHeaders.Accept, "application/json")
                params.forEach { (k, v) -> parameter(k, v) }
            }
            response.recordShape(recorder, response.textOrEmpty(), label)
            response.status.value
        }
    }

    /**
     * Debug only: names of the account's subscription benefits (e.g. `cr_premium`), to tell
     * apart "endpoint wrong" from "account not entitled". Only `[a-z0-9_.]` names are returned.
     */
    suspend fun debugBenefits(): Pair<Int, List<String>> = authed { s ->
        transport {
            val response = http.request("${config().baseUrl}/subs/v1/subscriptions/${s.accountId.path()}/benefits") {
                method = HttpMethod.Get
                header(HttpHeaders.Authorization, "Bearer ${s.accessToken.reveal()}")
                header(HttpHeaders.UserAgent, s.client.tvUserAgent)
            }
            val text = response.textOrEmpty()
            response.recordShape(recorder, text, "benefits")
            val names = mutableListOf<String>()
            fun walk(e: kotlinx.serialization.json.JsonElement) {
                when (e) {
                    is kotlinx.serialization.json.JsonObject -> e.forEach { (k, v) ->
                        if (k == "benefit" && v is kotlinx.serialization.json.JsonPrimitive && v.isString &&
                            v.content.matches(Regex("^[a-z0-9_.]{1,40}$"))
                        ) names += v.content
                        else walk(v)
                    }
                    is kotlinx.serialization.json.JsonArray -> e.forEach { walk(it) }
                    else -> Unit
                }
            }
            runCatching { walk(HikariJson.parseToJsonElement(text)) }
            response.status.value to names.distinct()
        }
    }

    // ---- plumbing ----

    private suspend inline fun <reified T> get(
        path: String,
        locale: Boolean = true,
        crossinline block: HttpRequestBuilder.() -> Unit = {},
    ): T = authed { s ->
        call<T>(s, HttpMethod.Get, path, locale) { block() }
    }

    /**
     * Runs [block] with a valid session; on 401 refreshes once (bound to the same
     * generation) and retries. Results that arrive after a profile switch are discarded.
     */
    private suspend fun <T> authed(block: suspend (AuthSession) -> T): T {
        val session = tokens.validSession()
        val result = try {
            block(session)
        } catch (e: ApiException.Unauthorized) {
            val refreshed = tokens.afterUnauthorized(session)
            block(refreshed)
        }
        if (tokens.session.value?.generation != session.generation) throw ApiException.StaleSession()
        return result
    }

    private suspend inline fun <reified T> call(
        session: AuthSession,
        method: HttpMethod,
        path: String,
        locale: Boolean = true,
        crossinline block: HttpRequestBuilder.() -> Unit = {},
    ): T {
        val text = send(session, method, path, locale) { block() }
        return decode<T>(text)
    }

    private suspend inline fun callUnit(
        session: AuthSession,
        method: HttpMethod,
        path: String,
        crossinline block: HttpRequestBuilder.() -> Unit = {},
    ) {
        send(session, method, path, locale = false) { block() }
    }

    private suspend inline fun send(
        session: AuthSession,
        method: HttpMethod,
        path: String,
        locale: Boolean,
        crossinline block: HttpRequestBuilder.() -> Unit,
    ): String = transport {
        val cfg = config()
        val response = http.request("${cfg.baseUrl}$path") {
            this.method = method
            header(HttpHeaders.Authorization, "Bearer ${session.accessToken.reveal()}")
            header(HttpHeaders.UserAgent, session.client.tvUserAgent)
            header(HttpHeaders.Accept, "application/json")
            if (locale) {
                parameter("locale", cfg.locale)
                cfg.preferredAudioLocale?.let { parameter("preferred_audio_language", it) }
            }
            block()
        }
        val text = response.textOrEmpty()
        response.recordShape(recorder, text)
        val status = response.status.value
        if (status !in 200..299) throw statusToException(status, text)
        text
    }

    private fun String.path(): String = encodeURLPathPart()
}
