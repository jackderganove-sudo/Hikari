package dev.emil.hikari.ui.player

import android.app.Application
import android.net.ConnectivityManager
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import dev.emil.hikari.BuildConfig
import dev.emil.hikari.R
import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.api.playback.SkipEvents
import dev.emil.hikari.core.api.playback.SkipType
import dev.emil.hikari.core.api.playback.UpNext
import dev.emil.hikari.core.data.playback.ApplicationScope
import dev.emil.hikari.core.data.playback.PlaybackService
import dev.emil.hikari.core.data.playback.PlaybackSource
import dev.emil.hikari.core.data.playback.PlayerSettings
import dev.emil.hikari.core.data.playback.ProgressTracker
import dev.emil.hikari.core.data.playback.SyncState
import dev.emil.hikari.core.data.prefs.HikariPreferences
import dev.emil.hikari.core.data.session.SessionState
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.Playhead
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import dev.emil.hikari.anilist.AniListCoordinator
import dev.emil.hikari.core.data.anilist.AniListAction
import dev.emil.hikari.core.data.anilist.AniListService
import dev.emil.hikari.core.data.playback.ProgressRepository
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Arguments passed from the detail screen. */
data class PlayerArgs(val episode: Episode, val accountPlayhead: Playhead?, val coverSeed: Int?)

sealed interface PlayerPhase {
    data object Loading : PlayerPhase
    data object NeedsPin : PlayerPhase
    data object Ready : PlayerPhase
    data class Failed(@param:StringRes val message: Int, val retryable: Boolean = true) : PlayerPhase
    data object Closed : PlayerPhase
}

/** Technical numbers for the debug overlay (never URLs or tokens). */
data class PlayerStats(
    val resolution: String = "–",
    val bitrateKbps: Int = 0,
    val videoCodec: String = "–",
    val audioCodec: String = "–",
    val bufferMs: Long = 0,
    val widevineSystem: String = "–",
    val widevineActive: String = "–",
    val offeredHeights: List<Int> = emptyList(),
    val output: String = "",
    val drm: String = "",
    // ---- upscaling / measurement ----
    val upscale: String = "aus",
    val upscaleSize: String = "",
    /** Draw time per frame incl. glFinish (upper bound of the GPU time), null = not measured. */
    val gpuMs: Float? = null,
    val droppedFrames: Int = 0,
    val measureMode: Boolean = false,
)

/** Upscaling state for the player menu and the hint chip. */
data class UpscaleUi(
    val mode: dev.emil.hikari.core.data.playback.UpscaleMode = dev.emil.hikari.core.data.playback.UpscaleMode.Off,
    val filter: dev.emil.hikari.core.data.playback.UpscaleFilter = dev.emil.hikari.core.data.playback.UpscaleFilter.Anime4KFast,
    val sharpness: Float = 0.2f,
    /** Filter currently running (L3). */
    val active: dev.emil.hikari.core.data.playback.UpscaleFilter? = null,
    val block: dev.emil.hikari.core.data.playback.UpscaleBlock? = null,
    /** Short notice "Upscaling pausiert: …" (battery/heat), cleared after a few seconds. */
    val hint: dev.emil.hikari.core.data.playback.UpscaleBlock? = null,
    val comparing: Boolean = false,
)

data class PlayerUiState(
    val episode: Episode,
    val phase: PlayerPhase = PlayerPhase.Loading,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val bufferedMs: Long = 0,
    val speed: Float = 1f,
    val audioLocale: String = "",
    val audioOptions: List<String> = emptyList(),
    val subtitle: SubtitleChoice = SubtitleChoice.Off,
    val subtitleOptions: List<SubtitleChoice> = emptyList(),
    val qualities: List<Int> = emptyList(),
    val selectedQuality: Int = 0,
    val skip: SkipPrompt = SkipPrompt.None,
    val autoSkipSeconds: Int? = null,
    val next: UpNext? = null,
    val showNext: Boolean = false,
    val nextCountdown: Int? = null,
    val showResumeChip: Boolean = false,
    val sync: SyncState = SyncState.Idle,
    val videoAspect: Float = 16f / 9f,
    val stats: PlayerStats = PlayerStats(),
    val seasonEpisodes: List<Episode> = emptyList(),
    val settings: PlayerSettings = PlayerSettings(),
    val doubleTapSeconds: Int = 10,
    /** "Folge 5 bei AniList eintragen?" / "Als Rewatch eintragen?" (mode "Nachfragen"). */
    val aniListPrompt: AniListAction? = null,
    val upscale: UpscaleUi = UpscaleUi(),
)

@OptIn(UnstableApi::class)
class PlayerViewModel(
    application: Application,
    private val service: PlaybackService,
    private val prefs: HikariPreferences,
    private val app: ApplicationScope,
    private val aniList: AniListService,
    private val aniListCoordinator: AniListCoordinator,
    private val args: PlayerArgs,
) : AndroidViewModel(application) {

    private val initialAppSettings = runCatchingBlockingSettings()
    private val forceL3 = BuildConfig.DEBUG && initialAppSettings.debugForceL3
    /** Debug measurement mode: no progress sync (local or cloud), no AniList sync. */
    private val measureMode = BuildConfig.DEBUG && initialAppSettings.debugMeasureMode
    val upscaler = dev.emil.hikari.ui.player.upscale.UpscaleController().also { it.timing = BuildConfig.DEBUG }
    private var activeFilter: dev.emil.hikari.core.data.playback.UpscaleFilter? = null
    private var device = dev.emil.hikari.core.data.playback.DeviceConditions()
    private var l1SourceHeight = 0
    private var l3MaxHeight: Int? = initialAppSettings.l3MaxHeight.takeIf { it > 0 }
    private var droppedFrames = 0
    private var hintJob: Job? = null
    private val displayLong: Int
    private val displayShort: Int
    private val engine = PlayerEngine(application, service, forceL3)
    val player: ExoPlayer = engine.build()
    val videoOutput: VideoOutput = SurfaceVideoOutput
    val assHandler get() = engine.assHandler

    private val _state = MutableStateFlow(PlayerUiState(args.episode))
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var source: PlaybackSource? = null
    private var skipEvents: SkipEvents = SkipEvents.None
    private var tracker: ProgressTracker? = null
    private val dismissedSkips = mutableSetOf<SkipType>()
    private var nextDismissed = false
    private var released = false
    private var resumeWhenForeground = false
    private var loadJob: Job? = null
    private var autoSkipJob: Job? = null
    private var nextJob: Job? = null
    private var silentReopenAttempted = false
    private val aniListStarted = mutableSetOf<String>()
    private val aniListWatched = mutableSetOf<String>()
    private var aniListPromptJob: Job? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isPlaying = isPlaying) }
            if (isPlaying) service.controller.onResumed() else if (player.playbackState == Player.STATE_READY) {
                service.controller.onPaused()
                flushProgress()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // after a long pause the lease may be gone: reopen silently before resuming
            if (playWhenReady && service.controller.needsReopen() && source != null) {
                player.pause()
                reopenSilently(resume = true)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            _state.update { it.copy(isBuffering = playbackState == Player.STATE_BUFFERING) }
            if (playbackState == Player.STATE_ENDED) onEnded()
        }

        override fun onTracksChanged(tracks: Tracks) = updateQualities(tracks)

        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                _state.update { it.copy(videoAspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height) }
            }
        }

        override fun onPlayerError(error: PlaybackException) = handlePlayerError(error)
    }

    init {
        val metrics = application.resources.displayMetrics
        displayLong = maxOf(metrics.widthPixels, metrics.heightPixels)
        displayShort = minOf(metrics.widthPixels, metrics.heightPixels)
        player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onDroppedVideoFrames(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                this@PlayerViewModel.droppedFrames += droppedFrames
            }
        })
        // battery / heat (+ debug simulation) → re-evaluate upscaling
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                dev.emil.hikari.ui.player.upscale.DeviceConditionsMonitor.observe(application),
                prefs.settings,
            ) { real, app ->
                real.copy(
                    batteryPercent = if (BuildConfig.DEBUG && app.debugSimulateLowBattery) 10 else real.batteryPercent,
                    charging = real.charging && !(BuildConfig.DEBUG && app.debugSimulateLowBattery),
                    thermalStatus = if (BuildConfig.DEBUG && app.debugSimulateHot) 4 else real.thermalStatus,
                )
            }.collect { device = it; evaluateUpscale() }
        }
        viewModelScope.launch {
            upscaler.stats.collect { u ->
                _state.update {
                    it.copy(
                        stats = it.stats.copy(
                            upscale = if (activeFilter == null) "aus" else u.error?.let { e -> "${u.filter} (Fehler: $e)" } ?: "${u.filter} · ${u.passes} Pässe",
                            upscaleSize = if (activeFilter == null) "" else "${u.inputW}×${u.inputH} → ${u.outputW}×${u.outputH}",
                            gpuMs = if (activeFilter == null) null else u.gpuMs,
                        ),
                    )
                }
            }
        }
        player.addListener(listener)
        viewModelScope.launch {
            val app = prefs.settings.first()
            _state.update { it.copy(doubleTapSeconds = app.doubleTapSeconds) }
        }
        viewModelScope.launch { service.progress.syncState.collect { s -> _state.update { it.copy(sync = s) } } }
        start(args.episode, args.accountPlayhead, startAtMs = null)
        viewModelScope.launch { tickLoop() }
    }

    private fun runCatchingBlockingSettings() = kotlinx.coroutines.runBlocking { prefs.settings.first() }

    // ---- start / PIN ----

    private fun start(episode: Episode, accountPlayhead: Playhead?, startAtMs: Long?) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update {
                PlayerUiState(
                    episode = episode,
                    phase = PlayerPhase.Loading,
                    doubleTapSeconds = it.doubleTapSeconds,
                    sync = it.sync,
                    seasonEpisodes = it.seasonEpisodes.takeIf { list -> list.any { e -> e.id == episode.id } } ?: emptyList(),
                )
            }
            dismissedSkips.clear(); nextDismissed = false; silentReopenAttempted = false
            skipEvents = SkipEvents.None

            if (service.needsProfilePin) {
                _state.update { it.copy(phase = PlayerPhase.NeedsPin) }
                service.requestPin()
                // wait until the PIN pad is gone; still unvalidated → the user cancelled
                service.sessionState.first { it !is SessionState.PinRequired && it !is SessionState.Restoring }
                if (service.needsProfilePin) {
                    _state.update { it.copy(phase = PlayerPhase.Closed) }
                    return@launch
                }
            }

            val owner = service.owner
            val settings = owner?.let { service.preferences.load(it) } ?: PlayerSettings()
            _state.update { it.copy(settings = settings, upscale = it.upscale.copy(mode = settings.upscaleMode, filter = settings.upscaleFilter, sharpness = settings.fsrSharpness)) }
            upscaler.sharpness = dev.emil.hikari.core.data.playback.UpscalePolicy.rcasConstant(settings.fsrSharpness)
            try {
                var src = service.open(episode)
                val wantedAudio = settings.audioLocale
                if (wantedAudio != null && !src.audioLocale.equals(wantedAudio, true)) {
                    src.versions.firstOrNull { it.audioLocale.equals(wantedAudio, true) }?.let { v ->
                        src = service.open(episode, v.guid)
                    }
                }
                val startMs = startAtMs ?: service.resumePositionMs(episode, accountPlayhead)
                // measurement mode: nothing is written – no local progress, no cloud playhead
                tracker = if (measureMode) null else service.tracker(episode)
                applySource(src, startMs, play = true, settings = settings)
                _state.update { it.copy(phase = PlayerPhase.Ready, showResumeChip = startMs > 0) }
                droppedFrames = 0
                evaluateUpscale()
                // the lease keepalive carries the position – not sent in measurement mode
                if (!measureMode) service.controller.startKeepAlive(viewModelScope) { player.currentPosition / 1000 }
                _state.update { it.copy(stats = it.stats.copy(measureMode = measureMode)) }
                launch { delay(8_000); _state.update { it.copy(showResumeChip = false) } }
                launch { loadSideData(episode, src) }
                if (!measureMode && aniListStarted.add(episode.id)) launch { handleAniList(aniList.onEpisodeStarted(episode)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(phase = PlayerPhase.Failed(messageFor(e), retryable = e !is ApiException.OutdatedToken)) }
            }
        }
    }

    /** Skip events, next episode and season list never block playback. */
    private suspend fun loadSideData(episode: Episode, src: PlaybackSource) {
        viewModelScope.launch {
            val guid = src.lease.contentId.takeIf { it != episode.id }
            skipEvents = service.skipEvents(episode, guid)
            tracker?.creditsStartMs = skipEvents.creditsStartMs
        }
        viewModelScope.launch {
            val next = runCatching { service.upNext(episode) }.getOrNull()
            _state.update { it.copy(next = next) }
        }
        viewModelScope.launch {
            if (_state.value.seasonEpisodes.isEmpty()) {
                val list = service.seasonEpisodes(episode)
                _state.update { it.copy(seasonEpisodes = list) }
            }
        }
    }

    private fun applySource(src: PlaybackSource, positionMs: Long, play: Boolean, settings: PlayerSettings = _state.value.settings) {
        source = src
        engine.currentSource = src
        val appLocale = Locale.getDefault().let { if (it.country.isNullOrBlank()) it.language else "${it.language}-${it.country}" }
        val choice = chooseSubtitles(
            settings.subtitleLocale, appLocale, src.hardSubs.keys, src.lease.softSubs.map { it.locale }.toSet(), src.audioLocale,
            preferSoft = settings.preferSoftSubs, libassAvailable = engine.assHandler != null,
        )
        loadVariant(src, choice, positionMs, play)
        _state.update {
            it.copy(
                audioLocale = src.audioLocale,
                audioOptions = src.versions.map { v -> v.audioLocale }.distinct(),
                subtitle = choice,
                subtitleOptions = listOf(SubtitleChoice.Off) +
                    src.hardSubs.keys.sorted().map { l -> SubtitleChoice.Hard(l) } +
                    src.lease.softSubs.map { s -> s.locale }
                        // with libass the soft ASS track is a real alternative to the hardsub stream
                        .filter { l -> engine.assHandler != null || l !in src.hardSubs.keys }
                        .sorted().map { l -> SubtitleChoice.Soft(l) },
                stats = it.stats.copy(
                    widevineSystem = PlayerEngine.systemWidevineLevel(),
                    output = videoOutput.name,
                    drm = src.drm.name + when { forceL3 -> " (L3 erzwungen)"; engine.useL3 -> " (L3 fürs Upscaling)"; else -> "" },
                ),
            )
        }
        applyQualityLimit(settings)
    }

    private fun loadVariant(src: PlaybackSource, choice: SubtitleChoice, positionMs: Long, play: Boolean) {
        val url = when (choice) {
            is SubtitleChoice.Hard -> src.hardSubs[choice.locale] ?: src.manifestUrl
            else -> src.manifestUrl
        }
        val soft = (choice as? SubtitleChoice.Soft)?.let { c -> src.lease.softSubs.firstOrNull { it.locale == c.locale } }
        player.setMediaItem(engine.mediaItem(src, url, soft), positionMs)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredTextLanguage(soft?.locale)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, soft == null)
            .build()
        player.prepare()
        player.playWhenReady = play
    }

    // ---- ticks: progress, skip, next ----

    private suspend fun tickLoop() {
        var lastProgressTick = 0L
        while (viewModelScope.isActiveSafe()) {
            delay(250)
            if (_state.value.phase != PlayerPhase.Ready) continue
            val pos = player.currentPosition
            val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: _state.value.episode.durationMs
            val s = _state.value
            val skip = decideSkip(pos, skipEvents, s.settings, dismissedSkips, hasNextEpisode = s.next != null)
            val showNext = s.next != null && !nextDismissed && showNextCard(pos, dur, skipEvents)
            _state.update {
                it.copy(
                    positionMs = pos,
                    durationMs = dur,
                    bufferedMs = player.bufferedPosition,
                    skip = skip,
                    showNext = showNext,
                    stats = if (BuildConfig.DEBUG) collectStats(it.stats) else it.stats,
                )
            }
            if (skip is SkipPrompt.Auto && autoSkipJob == null) startAutoSkip(skip)
            if (skip !is SkipPrompt.Auto) cancelAutoSkip(dismiss = false)
            if (showNext && s.settings.autoplayNext && nextJob == null) startNextCountdown()
            if (!showNext) cancelNextCountdown(dismiss = false)

            val ep = s.episode
            if (!measureMode && ep.id !in aniListWatched && ProgressRepository.isWatched(pos, dur, skipEvents.creditsStartMs)) {
                aniListWatched += ep.id
                viewModelScope.launch { handleAniList(aniList.onEpisodeWatched(ep)) }
            }

            if (System.currentTimeMillis() - lastProgressTick >= 1_000) {
                lastProgressTick = System.currentTimeMillis()
                tracker?.onTick(pos, dur, player.isPlaying)
            }
        }
    }

    private fun kotlinx.coroutines.CoroutineScope.isActiveSafe() = coroutineContext.isActive

    // ---- AniList ----

    private fun handleAniList(action: AniListAction) {
        when (action) {
            AniListAction.None -> Unit
            AniListAction.Queued -> aniListCoordinator.flushInBackground() // leftovers go to WorkManager
            is AniListAction.AskSync, is AniListAction.AskRewatch -> {
                _state.update { it.copy(aniListPrompt = action) }
                aniListPromptJob?.cancel()
                aniListPromptJob = viewModelScope.launch {
                    delay(15_000)
                    _state.update { it.copy(aniListPrompt = null) }
                }
            }
        }
    }

    fun confirmAniList() {
        val prompt = _state.value.aniListPrompt ?: return
        dismissAniList()
        // app scope: the write must not die with the player
        app.scope.launch {
            when (prompt) {
                is AniListAction.AskSync -> aniList.confirm(prompt)
                is AniListAction.AskRewatch -> aniList.confirmRewatch(prompt)
                else -> Unit
            }
            aniListCoordinator.flushNow()
        }
    }

    fun dismissAniList() {
        aniListPromptJob?.cancel()
        _state.update { it.copy(aniListPrompt = null) }
    }

    private fun startAutoSkip(prompt: SkipPrompt.Auto) {
        autoSkipJob = viewModelScope.launch {
            for (n in 3 downTo 1) {
                _state.update { it.copy(autoSkipSeconds = n) }
                delay(1_000)
            }
            _state.update { it.copy(autoSkipSeconds = null) }
            skip(prompt.segment.type, prompt.segment.endMs)
            autoSkipJob = null
        }
    }

    fun cancelAutoSkip(dismiss: Boolean = true) {
        val job = autoSkipJob ?: return
        if (dismiss) (_state.value.skip as? SkipPrompt.Auto)?.let { dismissedSkips += it.segment.type }
        job.cancel()
        autoSkipJob = null
        _state.update { it.copy(autoSkipSeconds = null) }
    }

    fun skip(type: SkipType, toMs: Long) {
        dismissedSkips += type
        seekTo(toMs)
    }

    private fun startNextCountdown() {
        nextJob = viewModelScope.launch {
            for (n in 10 downTo 1) {
                _state.update { it.copy(nextCountdown = n) }
                delay(1_000)
            }
            nextJob = null
            playNext()
        }
    }

    fun cancelNextCountdown(dismiss: Boolean = true) {
        nextJob?.cancel()
        nextJob = null
        if (dismiss) nextDismissed = true
        _state.update { it.copy(nextCountdown = null, showNext = if (dismiss) false else it.showNext) }
    }

    private fun onEnded() {
        flushProgress()
        val s = _state.value
        if (s.next != null && s.settings.autoplayNext && !nextDismissed) playNext()
    }

    fun playNext() {
        val next = _state.value.next ?: return
        cancelNextCountdown(dismiss = false)
        playEpisode(next.episode, next.playhead)
    }

    fun playEpisode(episode: Episode, accountPlayhead: Playhead? = null) {
        flushProgress()
        player.stop()
        start(episode, accountPlayhead, startAtMs = null)
    }

    // ---- user actions ----

    fun togglePlay() {
        if (player.isPlaying) player.pause() else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }

    fun seekTo(ms: Long) {
        val dur = _state.value.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
        player.seekTo(ms.coerceIn(0, dur))
        flushProgress()
    }

    fun seekBy(seconds: Int) = seekTo(player.currentPosition + seconds * 1000L)

    fun restartFromBeginning() {
        _state.update { it.copy(showResumeChip = false) }
        seekTo(0)
    }

    fun setSpeed(speed: Float) {
        player.setPlaybackSpeed(speed.coerceIn(0.5f, 2f))
        _state.update { it.copy(speed = speed) }
    }

    /** Long-press 2x: temporary, doesn't change the chosen speed. */
    fun setTemporarySpeed(fast: Boolean) = player.setPlaybackSpeed(if (fast) 2f else _state.value.speed)

    fun selectAudio(locale: String) {
        val src = source ?: return
        val version = src.versions.firstOrNull { it.audioLocale == locale } ?: return
        if (locale == src.audioLocale) return
        val position = player.currentPosition
        val playing = player.playWhenReady
        flushProgress()
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(isBuffering = true) }
            try {
                player.stop()
                val newSource = service.open(src.episode, version.guid) // releases the old lease first
                applySource(newSource, position, playing)
                service.controller.startKeepAlive(viewModelScope) { player.currentPosition / 1000 }
                saveSettings { it.copy(audioLocale = locale) }
                skipEvents = service.skipEvents(src.episode, version.guid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(phase = PlayerPhase.Failed(messageFor(e))) }
            }
        }
    }

    fun selectSubtitle(choice: SubtitleChoice) {
        val src = source ?: return
        val position = player.currentPosition
        loadVariant(src, choice, position, player.playWhenReady) // same lease, other manifest
        _state.update { it.copy(subtitle = choice) }
        saveSettings {
            it.copy(
                subtitleLocale = when (choice) {
                    SubtitleChoice.Off -> PlayerSettings.SUBTITLES_OFF
                    is SubtitleChoice.Hard -> choice.locale
                    is SubtitleChoice.Soft -> choice.locale
                },
            )
        }
    }

    /** 0 = Auto. Track override, no re-prepare, position stays. */
    fun selectQuality(height: Int) {
        val builder = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        if (height > 0) {
            val group = player.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
            if (group != null) {
                val index = (0 until group.length)
                    .filter { group.isTrackSupported(it) && group.getTrackFormat(it).height == height }
                    .maxByOrNull { group.getTrackFormat(it).bitrate }
                if (index != null) builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
            }
            builder.setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
        }
        player.trackSelectionParameters = builder.build()
        _state.update { it.copy(selectedQuality = height) }
        val metered = isMetered()
        saveSettings { if (metered) it.copy(qualityMobile = height) else it.copy(qualityWifi = height) }
        if (height == 0) applyQualityLimit(_state.value.settings.let { if (metered) it.copy(qualityMobile = 0) else it.copy(qualityWifi = 0) })
    }

    private fun applyQualityLimit(settings: PlayerSettings) {
        val cap = if (isMetered()) settings.qualityMobile else settings.qualityWifi
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(if (cap > 0) Int.MAX_VALUE else Int.MAX_VALUE, if (cap > 0) cap else Int.MAX_VALUE)
            .build()
        _state.update { it.copy(selectedQuality = cap) }
    }

    private fun isMetered(): Boolean = runCatching {
        getApplication<Application>().getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
    }.getOrDefault(false)

    private fun updateQualities(tracks: Tracks) {
        val heights = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { g ->
            (0 until g.length).filter { g.isTrackSupported(it) }.map { g.getTrackFormat(it).height }
        }.filter { it > 0 }.distinct().sortedDescending()
        _state.update { it.copy(qualities = heights, stats = it.stats.copy(offeredHeights = heights)) }
        val best = heights.maxOrNull() ?: return
        if (engine.useL3) {
            // what the service offers under L3 feeds the "Automatisch" rule from now on
            if (l3MaxHeight != best) {
                l3MaxHeight = best
                app.scope.launch { runCatching { prefs.setL3MaxHeight(best) } }
            }
        } else {
            val cap = _state.value.selectedQuality
            l1SourceHeight = if (cap > 0) heights.filter { it <= cap }.maxOrNull() ?: best else best
            evaluateUpscale()
        }
    }

    private fun saveSettings(transform: (PlayerSettings) -> PlayerSettings) {
        val updated = transform(_state.value.settings)
        _state.update { it.copy(settings = updated) }
        val owner = service.owner ?: return
        app.scope.launch { runCatching { service.preferences.save(owner, updated) } }
    }

    fun retry() {
        start(_state.value.episode, args.accountPlayhead.takeIf { _state.value.episode.id == args.episode.id }, startAtMs = player.currentPosition.takeIf { it > 0 })
    }

    // ---- lifecycle ----

    /** Activity stopped without PiP: save, pause and release the lease. */
    fun onBackground() {
        if (released || source == null) return
        resumeWhenForeground = player.playWhenReady
        flushProgress()
        player.pause()
        player.stop()
        released = true
        service.controller.releaseAsync()
    }

    /** Back in the foreground: reacquire a lease at the saved position. */
    fun onForeground() {
        if (!released) return
        released = false
        val episode = _state.value.episode
        start(episode, null, startAtMs = _state.value.positionMs).also {
            if (!resumeWhenForeground) viewModelScope.launch {
                delay(50); player.playWhenReady = false
            }
        }
    }

    private fun reopenSilently(resume: Boolean) {
        val src = source ?: return
        val position = player.currentPosition
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
                val fresh = service.open(src.episode, src.lease.contentId.takeIf { it != src.episode.id })
                applySource(fresh, position, resume)
                if (!measureMode) service.controller.startKeepAlive(viewModelScope) { player.currentPosition / 1000 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(phase = PlayerPhase.Failed(messageFor(e))) }
            }
        }
    }

    private fun handlePlayerError(error: PlaybackException) {
        // one silent retry with a fresh lease (expired token / manifest), then a clear message
        if (!silentReopenAttempted && source != null && error.errorCode in REOPENABLE) {
            silentReopenAttempted = true
            reopenSilently(resume = true)
            return
        }
        _state.update { it.copy(phase = PlayerPhase.Failed(messageFor(error))) }
    }

    private fun flushProgress() {
        val t = tracker ?: return
        val pos = player.currentPosition
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: _state.value.episode.durationMs
        if (pos <= 0 && dur <= 0) return
        app.scope.launch { withContext(NonCancellable) { runCatching { t.flush(pos, dur) } } }
    }

    private fun collectStats(prev: PlayerStats): PlayerStats {
        val v = player.videoFormat
        val a = player.audioFormat
        return prev.copy(
            resolution = v?.let { "${it.width}×${it.height}" } ?: "–",
            bitrateKbps = (v?.bitrate ?: 0).coerceAtLeast(0) / 1000,
            videoCodec = v?.codecs ?: v?.sampleMimeType ?: "–",
            audioCodec = a?.codecs ?: a?.sampleMimeType ?: "–",
            bufferMs = player.totalBufferedDuration,
            widevineActive = engine.activeSecurityLevel ?: "–",
            droppedFrames = droppedFrames,
        )
    }

    // ---- upscaling ----

    /** Applies [UpscalePolicy] to the current situation; switches L1 ↔ L3 by reopening at the same position. */
    private fun evaluateUpscale() {
        val s = _state.value
        if (source == null || s.phase != PlayerPhase.Ready) return
        val decision = dev.emil.hikari.core.data.playback.UpscalePolicy.decide(
            mode = s.settings.upscaleMode,
            filter = s.settings.upscaleFilter,
            sourceHeight = l1SourceHeight.takeIf { it > 0 } ?: (player.videoFormat?.height ?: 0),
            displayHeight = displayShort,
            l3MaxHeight = l3MaxHeight,
            device = device,
        )
        val previousBlock = s.upscale.block
        _state.update { it.copy(upscale = it.upscale.copy(block = decision.block)) }
        // a short, visible notice when battery/heat stop upscaling (never silently)
        val pauseReason = decision.block?.takeIf {
            s.settings.upscaleMode != dev.emil.hikari.core.data.playback.UpscaleMode.Off &&
                (it == dev.emil.hikari.core.data.playback.UpscaleBlock.BatteryLow || it == dev.emil.hikari.core.data.playback.UpscaleBlock.Thermal)
        }
        if (pauseReason != null && pauseReason != previousBlock) showUpscaleHint(pauseReason)

        val wantL3 = decision.useL3 || forceL3
        val wantFilter = decision.filter
        val needsDrm = source?.drm != dev.emil.hikari.core.data.playback.DrmKind.None
        val levelChanges = needsDrm && wantL3 != engine.useL3
        when {
            levelChanges && wantL3 -> {
                // L1 → L3: frames of the secure decoder must never reach the GL pipeline, so the
                // L1 stream stops before the effect is set; then reopen at the same position
                val resume = player.playWhenReady
                player.stop()
                engine.useL3 = true
                if (wantFilter != activeFilter) setEffect(wantFilter)
                reopenSilently(resume)
            }
            levelChanges -> {
                // L3 → L1: remove the effect first, then reopen with the device's level
                val resume = player.playWhenReady
                if (wantFilter != activeFilter) setEffect(wantFilter)
                engine.useL3 = false
                reopenSilently(resume)
            }
            wantFilter != activeFilter -> setEffect(wantFilter)
        }
    }

    private fun setEffect(filter: dev.emil.hikari.core.data.playback.UpscaleFilter?) {
        // L1 never calls setVideoEffects until upscaling was used once (secure path untouched)
        if (filter == null && activeFilter == null) return
        activeFilter = filter
        val effects = filter?.let { listOf(dev.emil.hikari.ui.player.upscale.UpscaleEffect(getApplication(), it, displayLong, displayShort, upscaler)) }.orEmpty()
        player.setVideoEffects(effects)
        _state.update { it.copy(upscale = it.upscale.copy(active = filter)) }
    }

    private fun showUpscaleHint(reason: dev.emil.hikari.core.data.playback.UpscaleBlock) {
        hintJob?.cancel()
        _state.update { it.copy(upscale = it.upscale.copy(hint = reason)) }
        hintJob = viewModelScope.launch {
            delay(5_000)
            _state.update { it.copy(upscale = it.upscale.copy(hint = null)) }
        }
    }

    fun setUpscaleMode(mode: dev.emil.hikari.core.data.playback.UpscaleMode) {
        saveSettings { it.copy(upscaleMode = mode) }
        _state.update { it.copy(upscale = it.upscale.copy(mode = mode)) }
        evaluateUpscale()
    }

    fun setUpscaleFilter(filter: dev.emil.hikari.core.data.playback.UpscaleFilter) {
        saveSettings { it.copy(upscaleFilter = filter) }
        _state.update { it.copy(upscale = it.upscale.copy(filter = filter)) }
        evaluateUpscale()
    }

    fun setFsrSharpness(stops: Float) {
        val v = dev.emil.hikari.core.data.playback.UpscalePolicy.clampSharpness(stops)
        upscaler.sharpness = dev.emil.hikari.core.data.playback.UpscalePolicy.rcasConstant(v) // live, no restart
        _state.update { it.copy(upscale = it.upscale.copy(sharpness = v)) }
        saveSettings { it.copy(fsrSharpness = v) }
    }

    /** Hold-to-compare: while pressed the filter is bypassed (plain bilinear image). */
    fun setComparing(pressed: Boolean) {
        upscaler.bypass = pressed
        _state.update { it.copy(upscale = it.upscale.copy(comparing = pressed)) }
    }

    override fun onCleared() {
        flushProgress()
        service.controller.releaseAsync()
        player.removeListener(listener)
        player.release()
        runCatching { engine.assHandler?.release() }
        super.onCleared()
    }

    companion object {
        private val REOPENABLE = setOf(
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        )

        @StringRes
        fun messageFor(e: Throwable): Int = when (e) {
            is ApiException.TooManyStreams -> R.string.player_error_streams
            is ApiException.OutdatedToken -> R.string.player_error_outdated
            is ApiException.Forbidden -> R.string.player_error_forbidden
            is ApiException.Offline, is ApiException.Timeout -> R.string.state_offline_body
            is ApiException.SessionExpired -> R.string.state_unauthorized_body
            is PlaybackException -> when (e.errorCode) {
                in 6000..6999 -> R.string.player_error_drm
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> R.string.state_offline_body
                in 4000..4999 -> R.string.player_error_decoder
                else -> R.string.player_error_generic
            }
            else -> R.string.player_error_generic
        }
    }
}
