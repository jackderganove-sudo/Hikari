package dev.emil.hikari.anilist

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.emil.hikari.core.data.anilist.AniListService
import dev.emil.hikari.core.data.anilist.AuthRedirect
import dev.emil.hikari.core.data.playback.ApplicationScope
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.SessionState
import dev.emil.hikari.core.data.session.owner
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * App-side glue for AniList: refreshes the connection on profile changes, flushes the queue at
 * app start, hands OAuth redirects to the service once a profile is active (the PIN pad may come
 * first after a cold start) and schedules a network-constrained worker while writes are pending.
 */
/** Background mapping of the library right after connecting AniList. */
sealed interface AutoMapState {
    data object Idle : AutoMapState
    data class Running(val done: Int, val total: Int) : AutoMapState
    data class Finished(val summary: dev.emil.hikari.core.data.anilist.MappingSummary) : AutoMapState
}

class AniListCoordinator(
    private val context: Context,
    private val service: AniListService,
    private val session: SessionManager,
    private val app: ApplicationScope,
) {
    private val pendingRedirect = MutableStateFlow<AuthRedirect?>(null)
    private val _loginResults = Channel<AniListService.LoginResult>(Channel.BUFFERED)
    val loginResults: Flow<AniListService.LoginResult> = _loginResults.receiveAsFlow()

    private val _autoMap = MutableStateFlow<AutoMapState>(AutoMapState.Idle)
    val autoMap: kotlinx.coroutines.flow.StateFlow<AutoMapState> = _autoMap
    private var autoMapJob: kotlinx.coroutines.Job? = null

    /** Maps history + watchlist in the background (existing mappings are kept). */
    fun startAutoMap() {
        if (autoMapJob?.isActive == true) return
        autoMapJob = app.scope.launch {
            _autoMap.value = AutoMapState.Running(0, 0)
            val summary = try {
                service.autoMapLibrary { done, total -> _autoMap.value = AutoMapState.Running(done, total) }
            } catch (e: CancellationException) {
                _autoMap.value = AutoMapState.Idle
                throw e
            } catch (e: Exception) {
                service.mappingSummary()
            }
            _autoMap.value = AutoMapState.Finished(summary)
        }
    }

    fun start() {
        app.scope.launch {
            session.state.map { it.owner }.distinctUntilChanged().collect { owner ->
                autoMapJob?.cancel()
                _autoMap.value = AutoMapState.Idle
                runCatching { service.refreshConnection() }
                if (owner != null && !owner.isDemo) flushNow()
            }
        }
        app.scope.launch {
            combine(pendingRedirect.filterNotNull(), session.state.map { it.owner?.takeIf { o -> !o.isDemo } }.filterNotNull()) { r, _ -> r }
                .collect { redirect ->
                    pendingRedirect.value = null
                    val result = try {
                        service.completeLogin(redirect)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AniListService.LoginResult.Failed("error")
                    }
                    _loginResults.trySend(result)
                    if (result is AniListService.LoginResult.Success) {
                        flushNow()
                        startAutoMap()
                    }
                }
        }
    }

    /** Called by [AniListAuthActivity]; processed as soon as a (non-demo) profile is active. */
    fun deliverRedirect(redirect: AuthRedirect) {
        pendingRedirect.value = redirect
    }

    /** Sends what is due now; anything left (offline, Retry-After, backoff) goes to WorkManager. */
    suspend fun flushNow() {
        runCatching { service.flushQueue() }
        if (runCatching { service.queueSize() }.getOrDefault(0) > 0) scheduleWorker()
    }

    fun flushInBackground() {
        app.scope.launch { flushNow() }
    }

    private fun scheduleWorker() {
        val request = OneTimeWorkRequestBuilder<AniListSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(30, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS)
            .build()
        runCatching { WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request) }
    }

    companion object {
        const val WORK_NAME = "anilist-sync"
    }
}

/** Retries the AniList queue for the active profile once the network is back. */
class AniListSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params), KoinComponent {
    private val service: AniListService by inject()
    private val session: SessionManager by inject()

    override suspend fun doWork(): Result {
        // a cold start for this worker has no UI that restores the session
        if (session.state.value == SessionState.Restoring) runCatching { session.restore() }
        withTimeoutOrNull(10_000) { session.state.first { it != SessionState.Restoring } }
        session.state.value.owner?.takeIf { !it.isDemo } ?: return Result.success() // PIN/sign-out: next app start
        service.refreshConnection()
        runCatching { service.flushQueue() }
        return if (service.queueSize() > 0 && runAttemptCount < 8) Result.retry() else Result.success()
    }
}
