package dev.emil.hikari.core.data.playback

import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.data.cache.LocalPlayhead
import dev.emil.hikari.core.data.cache.PlayheadDao
import dev.emil.hikari.core.data.session.Owner
import dev.emil.hikari.core.model.FailureKind
import dev.emil.hikari.core.model.Playhead
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface SyncState {
    data object Idle : SyncState
    data object LocalOnly : SyncState
    data class Synced(val atMs: Long) : SyncState
    /** The account did not confirm the position – shown in the player, never hidden. */
    data class Failed(val kind: FailureKind) : SyncState
}

/** Pushes a playhead to the account; demo uses a no-op. */
fun interface PlayheadSync {
    suspend fun push(contentId: String, playheadSeconds: Long)
}

/**
 * Local watch positions per owner plus account sync. A position only counts as synced after the
 * account confirmed it.
 */
class ProgressRepository(
    private val dao: PlayheadDao,
    private val clock: Clock = Clock.System,
) {
    private val _sync = MutableStateFlow<SyncState>(SyncState.Idle)
    val syncState: StateFlow<SyncState> = _sync.asStateFlow()

    suspend fun local(owner: Owner, contentId: String): LocalPlayhead? = dao.get(owner.key, contentId)

    suspend fun localAll(owner: Owner, ids: List<String>): Map<String, LocalPlayhead> =
        if (ids.isEmpty()) emptyMap() else dao.getAll(owner.key, ids).associateBy { it.contentId }

    suspend fun saveLocal(owner: Owner, contentId: String, positionMs: Long, durationMs: Long, creditsStartMs: Long?): LocalPlayhead {
        val previous = dao.get(owner.key, contentId)
        val entry = LocalPlayhead(
            ownerKey = owner.key,
            contentId = contentId,
            positionMs = positionMs.coerceAtLeast(0),
            durationMs = durationMs.coerceAtLeast(0),
            watched = isWatched(positionMs, durationMs, creditsStartMs) || (previous?.watched == true && positionMs >= (previous.positionMs)),
            synced = false,
            updatedAtMs = clock.now().toEpochMilliseconds(),
        )
        dao.put(entry)
        return entry
    }

    /** Sends the latest local value of [contentId]; returns false (and reports it) on failure. */
    suspend fun push(owner: Owner, contentId: String, sync: PlayheadSync?): Boolean {
        if (sync == null || owner.isDemo) {
            _sync.value = SyncState.LocalOnly
            return true
        }
        val entry = dao.get(owner.key, contentId) ?: return true
        if (entry.synced) return true
        return try {
            sync.push(contentId, entry.positionMs / 1000)
            dao.markSynced(owner.key, contentId, entry.updatedAtMs)
            _sync.value = SyncState.Synced(clock.now().toEpochMilliseconds())
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            _sync.value = SyncState.Failed(e.toFailureKind())
            false
        }
    }

    companion object {
        /** Watched from 90 % or from the start of the credits. */
        fun isWatched(positionMs: Long, durationMs: Long, creditsStartMs: Long?): Boolean =
            (durationMs > 0 && positionMs >= durationMs * 9 / 10) ||
                (creditsStartMs != null && creditsStartMs > 0 && positionMs >= creditsStartMs)

        /**
         * Where to start: local position (newest on this device) or the account's playhead;
         * watched or nearly finished episodes start from the beginning.
         */
        fun resumePositionMs(local: LocalPlayhead?, account: Playhead?, durationMs: Long): Long {
            val ms = when {
                local != null -> if (local.watched) 0 else local.positionMs
                account != null -> if (account.fullyWatched) 0 else account.positionSeconds * 1000
                else -> 0
            }
            return if (durationMs > 0 && ms >= durationMs - 15_000) 0 else ms.coerceAtLeast(0)
        }
    }
}

internal fun ApiException.toFailureKind(): FailureKind = when (this) {
    is ApiException.Offline, is ApiException.Timeout -> FailureKind.Offline
    is ApiException.Forbidden, is ApiException.NotFound -> FailureKind.Forbidden
    is ApiException.Server, is ApiException.RateLimited -> FailureKind.Server
    else -> FailureKind.Other
}

/**
 * Throttles progress writes for one playing episode: local every 12 s, account at most every
 * 45 s while playing, and immediately on pause, seek end and stop.
 */
class ProgressTracker(
    private val repo: ProgressRepository,
    private val owner: Owner,
    private val contentId: String,
    private val sync: PlayheadSync?,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val localEverySeconds: Int = 12,
    private val syncEverySeconds: Int = 45,
) {
    private var lastLocal: TimeMark? = null
    private var lastSync: TimeMark? = null
    var creditsStartMs: Long? = null

    /** Call about once per second while the player is active. */
    suspend fun onTick(positionMs: Long, durationMs: Long, playing: Boolean) {
        if (!playing) return
        val now = timeSource.markNow()
        if (lastLocal == null) { lastLocal = now; lastSync = now }
        if (lastLocal!!.elapsedNow() >= localEverySeconds.seconds) {
            repo.saveLocal(owner, contentId, positionMs, durationMs, creditsStartMs)
            lastLocal = timeSource.markNow()
        }
        if (lastSync!!.elapsedNow() >= syncEverySeconds.seconds) {
            repo.saveLocal(owner, contentId, positionMs, durationMs, creditsStartMs)
            repo.push(owner, contentId, sync)
            lastSync = timeSource.markNow()
            lastLocal = lastSync
        }
    }

    /** Pause, seek end and stop: save and sync right away. */
    suspend fun flush(positionMs: Long, durationMs: Long) {
        repo.saveLocal(owner, contentId, positionMs, durationMs, creditsStartMs)
        repo.push(owner, contentId, sync)
        lastLocal = timeSource.markNow()
        lastSync = lastLocal
    }
}
