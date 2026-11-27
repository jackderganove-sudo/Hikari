package dev.emil.hikari.core.data.repository

import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.api.CrunchyrollApi
import dev.emil.hikari.core.data.cache.CatalogCache
import dev.emil.hikari.core.data.prefs.HikariPreferences
import dev.emil.hikari.core.data.session.Owner
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.owner
import dev.emil.hikari.core.model.Artwork
import dev.emil.hikari.core.model.ContinueItem
import dev.emil.hikari.core.model.FailureKind
import dev.emil.hikari.core.model.HomeSection
import dev.emil.hikari.core.model.SectionFailure
import dev.emil.hikari.core.model.HomeFeed
import dev.emil.hikari.core.model.SeriesSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import dev.emil.hikari.core.data.library.ContinueWatchingLogic
import dev.emil.hikari.core.data.library.LibraryLogic
import dev.emil.hikari.core.data.playback.ProgressRepository
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.KSerializer

/** Account-backed catalogue with a per-owner Room cache (stale-while-revalidate). */
class RemoteCatalogRepository(
    private val api: CrunchyrollApi,
    private val session: SessionManager,
    private val cache: CatalogCache,
    private val prefs: HikariPreferences,
    private val progress: ProgressRepository,
    /** Credits start per episode (public skip events), for the "watched" rule of "Weiterschauen". */
    private val creditsStartMs: suspend (episodeId: String) -> Long? = { null },
) : CatalogRepository {

    private fun currentOwner(): Owner =
        session.state.value.owner?.takeIf { !it.isDemo } ?: throw ApiException.StaleSession()

    override fun home(): Flow<Snapshot<HomeFeed>> =
        cached("home", HomeFeed.serializer()) { loadHome() }

    override fun series(seriesId: String): Flow<Snapshot<SeriesPage>> =
        cached("series:$seriesId", SeriesPage.serializer()) {
            coroutineScope {
                val detail = async { api.series(seriesId) }
                val seasons = async { api.seasons(seriesId) }
                val inList = async { optional { api.isInWatchlist(seriesId) } ?: false }
                SeriesPage(detail.await(), seasons.await(), inList.await())
            }
        }

    override fun episodes(seriesId: String, seasonId: String): Flow<Snapshot<EpisodeList>> =
        cached("episodes:$seasonId", EpisodeList.serializer()) {
            val episodes = api.episodes(seasonId)
            val playheads = optional { api.playheads(episodes.map { it.id }) } ?: emptyMap()
            EpisodeList(episodes, playheads)
        }

    override suspend fun search(query: String): List<SeriesSummary> {
        session.ensureRemoteSession()
        return api.search(query)
    }

    override suspend fun setInWatchlist(seriesId: String, inWatchlist: Boolean) {
        session.ensureRemoteSession()
        val owner = currentOwner()
        if (inWatchlist) api.addToWatchlist(seriesId) else api.removeFromWatchlist(seriesId)
        // keep the cached detail page consistent with the confirmed server state
        cache.get(owner, "series:$seriesId", SeriesPage.serializer())?.let {
            cache.put(owner, "series:$seriesId", SeriesPage.serializer(), it.copy(inWatchlist = inWatchlist))
        }
    }

    override suspend fun coverColor(seriesId: String) = cache.coverColor(currentOwner(), seriesId)
    override suspend fun saveCoverColor(seriesId: String, argb: Int) = cache.saveCoverColor(currentOwner(), seriesId, argb)
    override suspend fun lastSeason(seriesId: String) = prefs.lastSeason(currentOwner(), seriesId)
    override suspend fun saveLastSeason(seriesId: String, seasonId: String) =
        prefs.setLastSeason(currentOwner(), seriesId, seasonId)

    // ---- home ----

    /**
     * Every section is loaded independently. A failing section never breaks the page:
     * it keeps its cached content (if any) and is marked in [HomeFeed.failures].
     * "Weiterschauen" falls back to the watchlist's playheads when the watch history
     * is unavailable (e.g. HTTP 403 for this account/profile).
     */
    private suspend fun loadHome(): HomeFeed = coroutineScope {
        val owner = currentOwner()
        val cached = cache.get(owner, "home", HomeFeed.serializer())

        val popularR = async { attempt { api.browse(sortBy = "popularity", count = 26) } }
        val historyR = async { attempt { continueWatching(owner) } }
        val watchlistR = async { attempt { api.watchlist(count = 40) } }
        val popular = popularR.await()
        val history = historyR.await()
        val watchlistItems = watchlistR.await()

        // whole page fails only if nothing at all could be loaded
        if (popular.isFailure && history.isFailure && watchlistItems.isFailure) {
            throw popular.exceptionOrNull()!!
        }

        val failures = mutableListOf<SectionFailure>()

        val watchlist = watchlistItems.fold(
            onSuccess = { items ->
                val ids = items.map { it.seriesId }.distinct()
                val hydrated = optional { api.seriesBatch(ids) }.orEmpty().associateBy { it.id }
                ids.map { id -> hydrated[id] ?: SeriesSummary(id, items.first { it.seriesId == id }.seriesTitle) }
            },
            onFailure = { e ->
                failures += SectionFailure(HomeSection.Watchlist, e.kind())
                cached?.watchlist.orEmpty()
            },
        )

        val fromWatchlist = watchlistItems.getOrNull().orEmpty()
            .filter { !it.neverWatched && it.episode != null }
            .mapNotNull { item ->
                val ph = item.playhead ?: return@mapNotNull null
                if (ph.fullyWatched || ph.positionSeconds <= 0) return@mapNotNull null
                ContinueItem(item.episode!!, watchlist.firstOrNull { it.id == item.seriesId }?.posterTall ?: Artwork.None, ph)
            }
        val posters = watchlist.associateBy { it.id }
        val continueWatching = history.fold(
            onSuccess = { items -> items.map { c -> if (c.seriesPoster.isEmpty) c.copy(seriesPoster = posters[c.episode.seriesId]?.posterTall ?: c.seriesPoster) else c } },
            onFailure = { e ->
                val kind = e.kind()
                when {
                    fromWatchlist.isNotEmpty() -> fromWatchlist.take(15)
                    kind == FailureKind.Forbidden -> emptyList() // not available here: hide section
                    else -> {
                        failures += SectionFailure(HomeSection.ContinueWatching, kind)
                        cached?.continueWatching.orEmpty()
                    }
                }
            },
        )

        val (hero, rest) = popular.fold(
            onSuccess = { list ->
                val hero = list.filter { !it.posterWide.isEmpty }.take(6).ifEmpty { list.take(6) }
                hero to list.filterNot { s -> hero.any { it.id == s.id } }
            },
            onFailure = { e ->
                failures += SectionFailure(HomeSection.Popular, e.kind())
                (cached?.hero.orEmpty()) to (cached?.popular.orEmpty())
            },
        )

        HomeFeed(hero = hero, continueWatching = continueWatching, watchlist = watchlist, popular = rest, failures = failures)
    }

    /**
     * "Weiterschauen" from the same source and merge as "Gesehen" (watch history + local
     * progress, deduplicated across dubs): the most recently watched series, each resolved via
     * `up_next/{seriesId}` – see [ContinueWatchingLogic]. Only the newest history pages are read.
     */
    private suspend fun continueWatching(owner: Owner): List<ContinueItem> {
        val cloud = api.watchHistoryAll(pageSize = 100, maxPages = 3) { items ->
            items.map { it.episode.seriesId }.distinct().size >= ContinueWatchingLogic.MAX_SERIES
        }
        val history = LibraryLogic.mergeHistory(cloud, progress.localAll(owner, cloud.map { it.episode.id }))
        val gate = Semaphore(5)
        return ContinueWatchingLogic.build(
            history,
            upNext = { seriesId -> gate.withPermit { api.upNext(seriesId) } },
            after = { episodeId -> gate.withPermit { api.upNext(episodeId) } },
            creditsStartMs = { episodeId -> gate.withPermit { creditsStartMs(episodeId) } },
            parallel = { jobs -> coroutineScope { jobs.map { job -> async { job() } }.awaitAll() } },
        )
    }

    private fun Throwable.kind(): FailureKind = when (this) {
        is ApiException.Forbidden, is ApiException.NotFound -> FailureKind.Forbidden
        is ApiException.Offline, is ApiException.Timeout -> FailureKind.Offline
        is ApiException.Server, is ApiException.RateLimited -> FailureKind.Server
        else -> FailureKind.Other
    }

    /** Like [optional] but keeps the error for per-section handling. */
    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException.SessionExpired) {
        throw e
    } catch (e: ApiException.StaleSession) {
        throw e
    } catch (e: ApiException) {
        Result.failure(e)
    }

    // ---- helpers ----

    /** Optional sub-requests: ignore ordinary failures, but never swallow session problems. */
    private suspend fun <T> optional(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException.SessionExpired) {
        throw e
    } catch (e: ApiException.StaleSession) {
        throw e
    } catch (e: ApiException) {
        null
    }

    private fun <T> cached(key: String, serializer: KSerializer<T>, load: suspend () -> T): Flow<Snapshot<T>> = flow {
        val owner = currentOwner()
        val cachedValue = cache.get(owner, key, serializer)
        emit(Snapshot(cachedValue, refreshing = true, owner = owner))
        refresh(owner, cachedValue, key, serializer, load)
    }

    private suspend fun <T> FlowCollector<Snapshot<T>>.refresh(
        owner: Owner,
        cachedValue: T?,
        key: String,
        serializer: KSerializer<T>,
        load: suspend () -> T,
    ) {
        try {
            session.ensureRemoteSession()
            val fresh = load()
            if (currentOwner() != owner) throw ApiException.StaleSession()
            cache.put(owner, key, serializer, fresh)
            emit(Snapshot(fresh, refreshing = false, owner = owner))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException.StaleSession) {
            throw CancellationException("owner changed")
        } catch (e: Exception) {
            emit(Snapshot(cachedValue, refreshing = false, error = e, owner = owner))
        }
    }
}
