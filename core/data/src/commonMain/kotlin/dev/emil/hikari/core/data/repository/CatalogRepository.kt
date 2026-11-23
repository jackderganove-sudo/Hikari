package dev.emil.hikari.core.data.repository

import dev.emil.hikari.core.data.session.Owner
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.HomeFeed
import dev.emil.hikari.core.model.Playhead
import dev.emil.hikari.core.model.Season
import dev.emil.hikari.core.model.SeriesDetail
import dev.emil.hikari.core.model.SeriesSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * One emission of a cache-then-network load.
 * - `value != null, refreshing = true`: cached data while the network request runs
 * - `value != null, error != null`: stale data, refresh failed (e.g. offline)
 * - `value == null, error != null`: nothing to show
 */
data class Snapshot<out T>(
    val value: T?,
    val refreshing: Boolean,
    val error: Throwable? = null,
    val owner: Owner,
)

@Serializable
data class SeriesPage(
    val detail: SeriesDetail,
    val seasons: List<Season>,
    val inWatchlist: Boolean,
)

@Serializable
data class EpisodeList(
    val episodes: List<Episode>,
    val playheads: Map<String, Playhead>,
) {
    fun progressOf(e: Episode): Float = playheads[e.id]?.progress(e.durationMs) ?: 0f
}

interface CatalogRepository {
    fun home(): Flow<Snapshot<HomeFeed>>
    fun series(seriesId: String): Flow<Snapshot<SeriesPage>>
    fun episodes(seriesId: String, seasonId: String): Flow<Snapshot<EpisodeList>>
    suspend fun search(query: String): List<SeriesSummary>
    suspend fun setInWatchlist(seriesId: String, inWatchlist: Boolean)
    suspend fun coverColor(seriesId: String): Int?
    suspend fun saveCoverColor(seriesId: String, argb: Int)
    suspend fun lastSeason(seriesId: String): String?
    suspend fun saveLastSeason(seriesId: String, seasonId: String)
}
