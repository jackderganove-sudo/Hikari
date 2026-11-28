package dev.emil.hikari.core.data.library

import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.api.CrunchyrollApi
import dev.emil.hikari.core.api.HistoryItem
import dev.emil.hikari.core.data.cache.CatalogCache
import dev.emil.hikari.core.data.cache.LocalPlayhead
import dev.emil.hikari.core.data.demo.DemoContent
import dev.emil.hikari.core.data.playback.ApplicationScope
import dev.emil.hikari.core.data.playback.ProgressRepository
import dev.emil.hikari.core.data.repository.Snapshot
import dev.emil.hikari.core.data.session.Owner
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.SessionState
import dev.emil.hikari.core.data.session.owner
import dev.emil.hikari.core.model.Artwork
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.SeriesSummary
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
data class LibraryWatchlistItem(
    val series: SeriesSummary,
    /** Next episode the service suggests (with its saved position). */
    val nextEpisode: Episode? = null,
    val positionMs: Long = 0,
)

@Serializable
data class LibraryHistoryEntry(
    val episode: Episode,
    val positionMs: Long,
    val durationMs: Long,
    val watched: Boolean,
    val playedAtMs: Long,
    /** True if the local position (newer or not yet synced) replaced the cloud value. */
    val fromLocal: Boolean = false,
) {
    val progress: Float get() = if (watched) 1f else if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

@Serializable
data class WatchedSeries(
    val seriesId: String,
    val title: String,
    val artwork: Artwork,
    val lastPlayedMs: Long,
    /** Distinct episodes (all dubs and rewatches count once) at ≥ 90 % / marked watched. */
    val episodesWatched: Int,
    val latest: LibraryHistoryEntry,
    /** Distinct episodes started but not finished. */
    val episodesStarted: Int = 0,
    /** Episodes of the series according to the catalogue (null if unknown). */
    val totalEpisodes: Int? = null,
)

/** Cached history: deduplicated entries plus the series' episode counts. */
@Serializable
data class LibraryHistory(
    val entries: List<LibraryHistoryEntry>,
    val episodeCounts: Map<String, Int> = emptyMap(),
)

/** Pure helpers (unit-tested). */
object LibraryLogic {
    fun parseDate(iso: String): Long = runCatching { Instant.parse(iso).toEpochMilliseconds() }.getOrDefault(0L)

    /**
     * Latest checkpoint per episode; the local position wins if it isn't synced yet or is newer
     * than the cloud's `date_played`.
     */
    fun mergeHistory(cloud: List<HistoryItem>, local: Map<String, LocalPlayhead>): List<LibraryHistoryEntry> =
        dedupe(mergePerVersion(cloud, local))

    /**
     * One entry per episode across all language versions (the history lists every dub of a
     * watched episode) and rewatches: the most recently played version represents it, and it
     * counts as watched if any version is.
     */
    fun dedupe(entries: List<LibraryHistoryEntry>): List<LibraryHistoryEntry> =
        entries.groupBy { it.episode.dedupeKey }.values.map { versions ->
            val latest = versions.maxBy { it.playedAtMs }
            if (!latest.watched && versions.any { it.watched }) latest.copy(watched = true) else latest
        }.sortedByDescending { it.playedAtMs }

    private fun mergePerVersion(cloud: List<HistoryItem>, local: Map<String, LocalPlayhead>): List<LibraryHistoryEntry> =
        cloud.groupBy { it.episode.id }.values.map { items -> items.maxBy { parseDate(it.datePlayed) } }.map { item ->
            val playedAt = parseDate(item.datePlayed)
            val durationMs = item.episode.durationMs
            val l = local[item.episode.id]
            if (l != null && (!l.synced || l.updatedAtMs > playedAt)) {
                LibraryHistoryEntry(item.episode, l.positionMs, l.durationMs.takeIf { it > 0 } ?: durationMs, l.watched, maxOf(l.updatedAtMs, playedAt), fromLocal = true)
            } else {
                val watched = item.playhead.fullyWatched || ProgressRepository.isWatched(item.playhead.positionSeconds * 1000, durationMs, null)
                LibraryHistoryEntry(item.episode, item.playhead.positionSeconds * 1000, durationMs, watched, playedAt)
            }
        }.sortedByDescending { it.playedAtMs }

    fun groupBySeries(history: List<LibraryHistoryEntry>, episodeCounts: Map<String, Int> = emptyMap()): List<WatchedSeries> =
        dedupe(history).groupBy { it.episode.seriesId }.filterKeys { it.isNotBlank() }.map { (seriesId, entries) ->
            val latest = entries.maxBy { it.playedAtMs }
            WatchedSeries(
                seriesId = seriesId,
                title = latest.episode.seriesTitle,
                artwork = latest.episode.thumbnail,
                lastPlayedMs = latest.playedAtMs,
                episodesWatched = entries.count { it.watched },
                latest = latest,
                episodesStarted = entries.count { !it.watched && it.positionMs > 0 },
                totalEpisodes = episodeCounts[seriesId]?.takeIf { it > 0 },
            )
        }.sortedByDescending { it.lastPlayedMs }
}

/**
 * "Meine Liste": watchlist, history and watched series for the active owner, cache-then-network.
 * History is hidden for PIN-protected profiles whose token still lacks PIN validation.
 */
class LibraryRepository(
    private val api: CrunchyrollApi,
    private val session: SessionManager,
    private val cache: CatalogCache,
    private val progress: ProgressRepository,
    private val app: ApplicationScope,
) {
    private val isDemo get() = session.state.value == SessionState.Demo

    fun watchlist(): Flow<Snapshot<List<LibraryWatchlistItem>>> = cached("library:watchlist", ListSerializer(LibraryWatchlistItem.serializer())) { owner ->
        if (owner.isDemo) {
            DemoContent.series.filter { it.id in DemoContent.initialWatchlist }.map { LibraryWatchlistItem(it) }
        } else {
            val confirmedBefore = removedConfirmed.value
            val items = api.watchlistAll()
            removedConfirmed.update { it - confirmedBefore } // fresh server list is the truth now
            val posters = runCatching { api.seriesBatch(items.map { it.seriesId }.distinct()) }.getOrDefault(emptyList()).associateBy { it.id }
            items.map { w ->
                LibraryWatchlistItem(
                    series = posters[w.seriesId] ?: SeriesSummary(w.seriesId, w.seriesTitle),
                    nextEpisode = w.episode,
                    positionMs = (w.playhead?.positionSeconds ?: 0) * 1000,
                )
            }
        }
    }

    fun history(): Flow<Snapshot<LibraryHistory>> = flow {
        val owner = session.state.value.owner ?: return@flow
        if (!owner.isDemo && session.tokens.session.value?.needsProfilePin == true) {
            emit(Snapshot(null, refreshing = false, error = ApiException.ProfilePinRequired(), owner = owner))
            return@flow
        }
        val cachedValue = cache.get(owner, "library:history-v2", LibraryHistory.serializer())
        cached("library:history-v2", LibraryHistory.serializer()) { o ->
            val cloud = if (o.isDemo) demoHistory() else api.watchHistoryAll(onPage = { soFar ->
                // first load (nothing cached): show each page as it arrives instead of waiting for all
                if (cachedValue == null && session.state.value.owner == o) {
                    val partial = LibraryLogic.mergeHistory(soFar, progress.localAll(o, soFar.map { it.episode.id }))
                    emit(Snapshot(LibraryHistory(partial), refreshing = true, owner = o))
                }
            })
            val entries = LibraryLogic.mergeHistory(cloud, progress.localAll(o, cloud.map { it.episode.id }))
            val counts = if (o.isDemo) {
                DemoContent.series.associate { it.id to (it.episodeCount ?: 0) }
            } else {
                runCatching { api.seriesBatch(entries.map { it.episode.seriesId }.filter { it.isNotBlank() }.distinct()) }
                    .getOrDefault(emptyList()).mapNotNull { s -> s.episodeCount?.let { s.id to it } }.toMap()
            }
            LibraryHistory(entries, counts)
        }.collect { emit(it) }
    }

    private fun demoHistory(): List<HistoryItem> = DemoContent.series.flatMap { s ->
        DemoContent.seasons(s.id).take(1).flatMap { season ->
            DemoContent.episodes(season.id).mapNotNull { e ->
                DemoContent.playhead(e)?.let { HistoryItem(e, it, "2026-11-0${(e.id.hashCode() and 7) + 1}T20:00:00Z") }
            }
        }
    }

    suspend fun removeFromWatchlist(seriesId: String) {
        if (isDemo) return
        session.ensureRemoteSession()
        api.removeFromWatchlist(seriesId)
    }

    private fun <T> cached(key: String, serializer: kotlinx.serialization.KSerializer<T>, load: suspend (Owner) -> T): Flow<Snapshot<T>> = flow {
        val owner = session.state.value.owner ?: return@flow
        val cached = cache.get(owner, key, serializer)
        emit(Snapshot(cached, refreshing = true, owner = owner))
        try {
            if (!owner.isDemo) session.ensureRemoteSession()
            val fresh = load(owner)
            if (session.state.value.owner != owner) throw CancellationException("owner changed")
            cache.put(owner, key, serializer, fresh)
            emit(Snapshot(fresh, refreshing = false, owner = owner))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException.StaleSession) {
            throw CancellationException("owner changed")
        } catch (e: Exception) {
            emit(Snapshot(cached, refreshing = false, error = e, owner = owner))
        }
    }

    // ---- swipe-to-remove with undo ----

    private val _pendingRemovals = MutableStateFlow<Set<String>>(emptySet())
    /** Series currently hidden while their undo window runs. */
    val pendingRemovals: StateFlow<Set<String>> = _pendingRemovals.asStateFlow()
    private val _removalErrors = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val removalErrors: SharedFlow<String> = _removalErrors
    // lock-free (common code): atomic updates on an immutable map
    private val removalJobs = MutableStateFlow<Map<String, Job>>(emptyMap())

    /**
     * Hides [seriesId] now and sends the DELETE after [undoWindowMs]. If Hikari is closed within
     * that window, nothing is sent and the series simply stays on the watchlist – intended:
     * an unconfirmed removal must never happen behind the user's back.
     *
     * Idempotent: a second call while the window runs changes nothing (returns false). The pending
     * set is the single source of truth – the job re-checks it before sending, so an undo wins
     * even if its cancellation raced with the job.
     */
    fun scheduleRemoval(seriesId: String, undoWindowMs: Long = 5_000): Boolean {
        var added = false
        _pendingRemovals.update { if (seriesId in it) it else { added = true; it + seriesId } }
        if (!added) return false
        val job = app.scope.launch(start = CoroutineStart.LAZY) {
            delay(undoWindowMs)
            if (seriesId !in _pendingRemovals.value) return@launch // undone meanwhile
            try {
                removeFromWatchlist(seriesId)
                session.state.value.owner?.let { o ->
                    cache.get(o, "library:watchlist", ListSerializer(LibraryWatchlistItem.serializer()))?.let { list ->
                        cache.put(o, "library:watchlist", ListSerializer(LibraryWatchlistItem.serializer()), list.filterNot { it.series.id == seriesId })
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _removalErrors.tryEmit(seriesId) // shows the entry again with an error
                _pendingRemovals.update { it - seriesId }
                return@launch
            }
            removedConfirmed.update { it + seriesId }
            _pendingRemovals.update { it - seriesId }
        }
        removalJobs.update { it + (seriesId to job) }
        job.invokeOnCompletion { removalJobs.update { m -> if (m[seriesId] === job) m - seriesId else m } }
        job.start()
        return true
    }

    /** Series whose removal the service confirmed (hidden until the next refresh). */
    val removedConfirmed = MutableStateFlow<Set<String>>(emptySet())

    fun undoRemoval(seriesId: String) {
        _pendingRemovals.update { it - seriesId } // first: the job checks this before sending
        removalJobs.value[seriesId]?.cancel()
    }
}
