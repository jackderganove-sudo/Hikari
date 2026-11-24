package dev.emil.hikari.core.data.playback

import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.api.HikariJson
import dev.emil.hikari.core.api.playback.PlayInfo
import dev.emil.hikari.core.api.playback.PlaybackApi
import dev.emil.hikari.core.api.playback.VideoToken
import dev.emil.hikari.core.data.platform.SecretStore
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** App-wide scope for work that must outlive screens (stream release, cleanup). */
class ApplicationScope(val scope: CoroutineScope)

/** Lease transport; [PlaybackApi] in production, fakes in tests. */
interface StreamLeaseBackend {
    suspend fun open(contentId: String): PlayInfo
    suspend fun keepAlive(info: PlayInfo, playheadSeconds: Long)
    suspend fun release(info: PlayInfo)
    suspend fun releaseOrphan(contentId: String, token: VideoToken, accountId: String)
}

class PlaybackApiLeaseBackend(private val api: PlaybackApi) : StreamLeaseBackend {
    override suspend fun open(contentId: String) = api.play(contentId)
    override suspend fun keepAlive(info: PlayInfo, playheadSeconds: Long) = api.keepAlive(info, playheadSeconds)
    override suspend fun release(info: PlayInfo) = api.release(info)
    override suspend fun releaseOrphan(contentId: String, token: VideoToken, accountId: String) =
        api.releaseOrphan(contentId, token, accountId)
}

@Serializable
internal data class StoredLease(val contentId: String, val token: VideoToken, val accountId: String)

/** Remembers the active lease encrypted (Keystore, no-backup) so a killed app can release it later. */
class LeaseStore(private val secrets: SecretStore) {
    internal suspend fun save(info: PlayInfo) = secrets.write(
        KEY,
        HikariJson.encodeToString(StoredLease.serializer(), StoredLease(info.contentId, info.token, info.accountId)).encodeToByteArray(),
    )

    internal suspend fun read(): StoredLease? = secrets.read(KEY)?.let {
        runCatching { HikariJson.decodeFromString(StoredLease.serializer(), it.decodeToString()) }.getOrNull()
    }

    suspend fun clear() = secrets.delete(KEY)

    private companion object {
        const val KEY = "active_stream_lease"
    }
}

/**
 * Owns at most one stream lease at a time.
 * - [open] first releases the previous lease and waits for it (stream limit).
 * - Keepalive runs while the player is alive, with the current playhead.
 * - [release] runs in the application scope under [NonCancellable], so leaving the screen or a
 *   cancelled caller can't skip it; only our own token is ever released.
 * - Pauses longer than `maximumPauseSeconds` (or a rejected keepalive) mark the lease as expired;
 *   [needsReopen] tells the player to silently open a fresh one at the same position.
 */
class StreamSessionController(
    private val backend: StreamLeaseBackend,
    private val app: ApplicationScope,
    private val store: LeaseStore,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val mutex = Mutex()
    private var active: PlayInfo? = null
    private var keepAliveJob: Job? = null
    private var pausedAt: TimeMark? = null
    private var expired = false

    val current: PlayInfo? get() = active

    suspend fun open(contentId: String): PlayInfo = mutex.withLock {
        releaseLocked()
        val info = backend.open(contentId)
        active = info
        expired = false
        pausedAt = null
        runCatching { store.save(info) }
        info
    }

    /** Starts the keepalive loop in [scope] (the player's scope); replaces a running loop. */
    fun startKeepAlive(scope: CoroutineScope, playheadSeconds: () -> Long) {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (isActive) {
                val info = active ?: break
                delay(info.session.renewSeconds.seconds)
                val still = active ?: break
                if (still.token != info.token) continue
                try {
                    backend.keepAlive(still, playheadSeconds())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiException.Offline) {
                    // transient: try again next round
                } catch (e: ApiException.Timeout) {
                } catch (e: ApiException) {
                    expired = true // lease gone server-side → reopen silently on next play
                }
            }
        }
    }

    fun onPaused() {
        if (pausedAt == null) pausedAt = timeSource.markNow()
    }

    fun onResumed() {
        val p = pausedAt ?: return
        val info = active
        if (info != null && p.elapsedNow() > info.session.maximumPauseSeconds.seconds) expired = true
        pausedAt = null
    }

    /** True if the current lease can't be trusted any more (long pause or rejected keepalive). */
    fun needsReopen(): Boolean {
        val info = active ?: return false
        val p = pausedAt
        return expired || (p != null && p.elapsedNow() > info.session.maximumPauseSeconds.seconds)
    }

    /** Releases the lease; safe to call repeatedly and from any scope. */
    suspend fun release() = withContext(NonCancellable) {
        mutex.withLock { releaseLocked() }
    }

    /** Fire-and-forget release in the application scope (onStop, PiP closed, back). */
    fun releaseAsync(): Job = app.scope.launch(NonCancellable) { release() }

    /**
     * App start: releases a lease left over by a killed/crashed run – once, and only for the
     * account that owns it – then forgets it.
     */
    suspend fun releaseOrphan(currentAccountId: String?) = withContext(NonCancellable) {
        val lease = store.read() ?: return@withContext
        try {
            if (currentAccountId != null && lease.accountId == currentAccountId) {
                runCatching { backend.releaseOrphan(lease.contentId, lease.token, lease.accountId) }
            }
        } finally {
            store.clear()
        }
    }

    private suspend fun releaseLocked() {
        keepAliveJob?.cancel()
        keepAliveJob = null
        val info = active ?: return
        active = null
        pausedAt = null
        try {
            backend.release(info)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // best effort; the server also expires idle leases
        }
        runCatching { store.clear() }
    }
}
