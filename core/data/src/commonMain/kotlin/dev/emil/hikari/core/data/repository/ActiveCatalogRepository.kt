package dev.emil.hikari.core.data.repository

import dev.emil.hikari.core.data.demo.DemoCatalogRepository
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.SessionState

/** Routes to the demo or the account repository depending on the session. */
class ActiveCatalogRepository(
    private val session: SessionManager,
    private val remote: RemoteCatalogRepository,
    private val demo: DemoCatalogRepository,
) : CatalogRepository {
    private val active: CatalogRepository
        get() = if (session.state.value == SessionState.Demo) demo else remote

    override fun home() = active.home()
    override fun series(seriesId: String) = active.series(seriesId)
    override fun episodes(seriesId: String, seasonId: String) = active.episodes(seriesId, seasonId)
    override suspend fun search(query: String) = active.search(query)
    override suspend fun setInWatchlist(seriesId: String, inWatchlist: Boolean) = active.setInWatchlist(seriesId, inWatchlist)
    override suspend fun coverColor(seriesId: String) = active.coverColor(seriesId)
    override suspend fun saveCoverColor(seriesId: String, argb: Int) = active.saveCoverColor(seriesId, argb)
    override suspend fun lastSeason(seriesId: String) = active.lastSeason(seriesId)
    override suspend fun saveLastSeason(seriesId: String, seasonId: String) = active.saveLastSeason(seriesId, seasonId)
}
