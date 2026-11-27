package dev.emil.hikari.core.data.library

import dev.emil.hikari.core.api.UpNextEntry
import dev.emil.hikari.core.data.playback.ProgressRepository
import dev.emil.hikari.core.model.ContinueItem
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.Playhead

/** Result of `discover/up_next/{seriesId}` for one series. */
sealed interface UpNextResult {
    data class Found(val entry: UpNextEntry) : UpNextResult
    /** The service has nothing to continue with (finished series). */
    data object Nothing : UpNextResult
    /** Request failed – fall back to the history alone. */
    data object Failed : UpNextResult
}

sealed interface ContinueDecision {
    data class Resume(val episode: Episode, val positionMs: Long) : ContinueDecision
    data class Next(val episode: Episode) : ContinueDecision
    /** [episode] is finished: the card shows the one after it (`up_next/{episodeId}`), or nothing. */
    data class NeedFollowing(val episode: Episode) : ContinueDecision
    data object Done : ContinueDecision
}

/**
 * "Weiterschauen" from the same deduplicated history as "Gesehen" (pure, unit-tested):
 * one card per unfinished series, newest first.
 */
object ContinueWatchingLogic {
    /** How many recently watched series are considered (each costs one `up_next` request). */
    const val MAX_SERIES = 25

    /** Episode order within a series (season, then sequence). */
    fun isLater(a: Episode, b: Episode): Boolean =
        compareValuesBy(a, b, { it.seasonNumber ?: 0 }, { it.sequenceNumber }) > 0

    /** The most recently played entry of every series, newest series first. */
    fun latestPerSeries(history: List<LibraryHistoryEntry>): List<LibraryHistoryEntry> =
        LibraryLogic.dedupe(history).filter { it.episode.seriesId.isNotBlank() }
            .groupBy { it.episode.seriesId }.values.map { it.maxBy { e -> e.playedAtMs } }
            .sortedByDescending { it.playedAtMs }

    /**
     * Which episode to show for one series.
     * - The service's up_next answer is authoritative, except for local progress that is newer
     *   than the cloud (not synced yet) – that wins.
     * - Finished (fully watched or ≥ 90 %) → the following episode ([ContinueDecision.NeedFollowing]).
     * - Started → resume with remaining time; not started → "Nächste Folge".
     */
    fun decide(latest: LibraryHistoryEntry, upNext: UpNextResult, history: List<LibraryHistoryEntry>): ContinueDecision {
        val byKey = LibraryLogic.dedupe(history).associateBy { it.episode.dedupeKey }
        val latestUnsynced = latest.fromLocal

        val (episode, positionMs, watched) = when (upNext) {
            UpNextResult.Failed -> Triple(latest.episode, latest.positionMs, latest.watched)
            UpNextResult.Nothing -> {
                if (latestUnsynced && !latest.watched && latest.positionMs > 0) return ContinueDecision.Resume(latest.episode, latest.positionMs)
                return ContinueDecision.Done
            }
            is UpNextResult.Found -> {
                val e = upNext.entry
                val local = byKey[e.episode.dedupeKey]
                // The service points back to an earlier, barely started episode although later
                // ones are finished (e.g. episode 1 opened by mistake): continue after the furthest
                // finished one. A real rewatch with noticeable progress stays a resume card.
                val furthest = byKey.values.filter { it.watched && it.episode.seriesId == e.episode.seriesId }
                    .maxWithOrNull { a, b -> if (isLater(a.episode, b.episode)) 1 else if (isLater(b.episode, a.episode)) -1 else 0 }
                val pos = maxOf(e.playhead.positionSeconds * 1000, local?.positionMs ?: 0)
                if (furthest != null && isLater(furthest.episode, e.episode) && !e.playhead.fullyWatched &&
                    (e.episode.durationMs <= 0 || pos < e.episode.durationMs / 10)
                ) return ContinueDecision.NeedFollowing(furthest.episode)
                when {
                    // watched further on this device than the cloud knows. Briefly opening an
                    // earlier episode (rewatch, peek) must not pull the card back.
                    latestUnsynced && latest.episode.dedupeKey != e.episode.dedupeKey && isLater(latest.episode, e.episode) &&
                        latest.playedAtMs > (local?.playedAtMs ?: 0) ->
                        Triple(latest.episode, latest.positionMs, latest.watched)
                    local != null && local.fromLocal -> Triple(e.episode, local.positionMs, local.watched)
                    else -> {
                        val pos = e.playhead.positionSeconds * 1000
                        Triple(e.episode, pos, e.playhead.fullyWatched || ProgressRepository.isWatched(pos, e.episode.durationMs, null))
                    }
                }
            }
        }
        return when {
            watched -> ContinueDecision.NeedFollowing(episode)
            positionMs > 0 -> ContinueDecision.Resume(episode, positionMs)
            else -> ContinueDecision.Next(episode)
        }
    }

    /** The episode after a finished one, if it belongs to the same series and is really another episode. */
    fun following(finished: Episode, next: UpNextEntry?): ContinueDecision =
        if (next == null || next.episode.seriesId != finished.seriesId || next.episode.dedupeKey == finished.dedupeKey) {
            ContinueDecision.Done
        } else {
            ContinueDecision.Next(next.episode)
        }

    fun toItem(decision: ContinueDecision, lastPlayedMs: Long): ContinueItem? = when (decision) {
        is ContinueDecision.Resume -> ContinueItem(
            episode = decision.episode,
            playhead = Playhead(decision.episode.id, decision.positionMs / 1000, fullyWatched = false),
            lastPlayedMs = lastPlayedMs,
        )
        is ContinueDecision.Next -> ContinueItem(
            episode = decision.episode,
            playhead = Playhead(decision.episode.id, 0, fullyWatched = false),
            isNextEpisode = true,
            lastPlayedMs = lastPlayedMs,
        )
        else -> null
    }

    /**
     * Whole list. [upNext] answers `up_next/{seriesId}`, [after] answers `up_next/{episodeId}`;
     * both may throw (→ fallback / hidden).
     */
    suspend fun build(
        history: List<LibraryHistoryEntry>,
        upNext: suspend (seriesId: String) -> UpNextEntry?,
        after: suspend (episodeId: String) -> UpNextEntry?,
        maxSeries: Int = MAX_SERIES,
        /** Credits start of an episode (skip events); being past it counts as watched, like in the player. */
        creditsStartMs: suspend (episodeId: String) -> Long? = { null },
        parallel: suspend (List<suspend () -> ContinueItem?>) -> List<ContinueItem?> = { jobs -> jobs.map { it() } },
    ): List<ContinueItem> {
        val jobs = latestPerSeries(history).take(maxSeries).map { latest ->
            suspend {
                val result = try {
                    upNext(latest.episode.seriesId)?.let { UpNextResult.Found(it) } ?: UpNextResult.Nothing
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    UpNextResult.Failed
                }
                var decision = decide(latest, result, history)
                if (decision is ContinueDecision.Resume) {
                    val resume = decision
                    val credits = try { creditsStartMs(resume.episode.id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
                    if (ProgressRepository.isWatched(resume.positionMs, resume.episode.durationMs, credits)) {
                        decision = ContinueDecision.NeedFollowing(resume.episode)
                    }
                }
                if (decision is ContinueDecision.NeedFollowing) {
                    val finished = decision.episode
                    decision = try {
                        following(finished, after(finished.id))
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ContinueDecision.Done
                    }
                }
                toItem(decision, latest.playedAtMs)
            }
        }
        return parallel(jobs).filterNotNull().sortedByDescending { it.lastPlayedMs }
    }
}
