package dev.emil.hikari.core.data.demo

import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.data.cache.CatalogCache
import dev.emil.hikari.core.data.prefs.HikariPreferences
import dev.emil.hikari.core.data.repository.CatalogRepository
import dev.emil.hikari.core.data.repository.EpisodeList
import dev.emil.hikari.core.data.repository.SeriesPage
import dev.emil.hikari.core.data.repository.Snapshot
import dev.emil.hikari.core.data.session.Owner
import dev.emil.hikari.core.model.ContinueItem
import dev.emil.hikari.core.model.HomeFeed
import dev.emil.hikari.core.model.SeriesSummary
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow

/**
 * Demo catalogue with simulated latency. Uses the same interfaces, cache table and
 * preference scoping as the real repository, under the separate `demo:demo` owner.
 * A simulated offline switch lets the UI's error states be exercised without a network.
 */
class DemoCatalogRepository(
    private val cache: CatalogCache,
    private val prefs: HikariPreferences,
    private val latencyMs: Long = 450,
) : CatalogRepository {
    private val owner = Owner.Demo
    private val watchlist = MutableStateFlow(DemoContent.initialWatchlist)

    /** Debug toggle: every network-like call fails with [ApiException.Offline]. */
    val simulateOffline = MutableStateFlow(false)

    private suspend fun network() {
        delay(latencyMs)
        if (simulateOffline.value) throw ApiException.Offline()
    }

    override fun home(): Flow<Snapshot<HomeFeed>> = snapshot {
        val all = DemoContent.series
        val continueItems = all.flatMapIndexed { i, s ->
            if (i % 3 == 2) emptyList()
            else DemoContent.seasons(s.id).firstOrNull()?.let { season ->
                DemoContent.episodes(season.id)
                    .firstNotNullOfOrNull { ep -> DemoContent.playhead(ep)?.takeIf { !it.fullyWatched }?.let { ContinueItem(ep, s.posterTall, it) } }
            }?.let { listOf(it) } ?: emptyList()
        }
        HomeFeed(
            hero = listOf(all[0], all[2], all[6], all[4], all[10]),
            continueWatching = continueItems,
            watchlist = all.filter { it.id in watchlist.value },
            popular = all.sortedBy { (it.title.length * 7 + it.id.hashCode()) % 13 },
        )
    }

    override fun series(seriesId: String): Flow<Snapshot<SeriesPage>> = snapshot {
        val detail = DemoContent.detail(seriesId) ?: throw ApiException.NotFound()
        SeriesPage(detail, DemoContent.seasons(seriesId), seriesId in watchlist.value)
    }

    override fun episodes(seriesId: String, seasonId: String): Flow<Snapshot<EpisodeList>> = snapshot {
        val episodes = DemoContent.episodes(seasonId)
        EpisodeList(episodes, episodes.mapNotNull { e -> DemoContent.playhead(e)?.let { e.id to it } }.toMap())
    }

    override suspend fun search(query: String): List<SeriesSummary> {
        network()
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return DemoContent.series.filter { q in it.title.lowercase() || q in it.description.lowercase() }
    }

    override suspend fun setInWatchlist(seriesId: String, inWatchlist: Boolean) {
        network()
        watchlist.value = if (inWatchlist) watchlist.value + seriesId else watchlist.value - seriesId
    }

    override suspend fun coverColor(seriesId: String) = cache.coverColor(owner, seriesId)
    override suspend fun saveCoverColor(seriesId: String, argb: Int) = cache.saveCoverColor(owner, seriesId, argb)
    override suspend fun lastSeason(seriesId: String) = prefs.lastSeason(owner, seriesId)
    override suspend fun saveLastSeason(seriesId: String, seasonId: String) = prefs.setLastSeason(owner, seriesId, seasonId)

    private fun <T> snapshot(load: () -> T): Flow<Snapshot<T>> = flow {
        emit(Snapshot(null, refreshing = true, owner = owner))
        try {
            network()
            emit(Snapshot(load(), refreshing = false, owner = owner))
        } catch (e: ApiException) {
            emit(Snapshot(null, refreshing = false, error = e, owner = owner))
        }
    }
}
