package dev.emil.hikari.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.AutoFixOff
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.emil.hikari.R
import dev.emil.hikari.core.api.playback.SkipType
import dev.emil.hikari.core.data.playback.SyncState
import dev.emil.hikari.debug.BuildDebugTools
import dev.emil.hikari.ui.components.ArtworkImage
import dev.emil.hikari.ui.components.hikariGlow
import dev.emil.hikari.ui.components.pressScale
import dev.emil.hikari.ui.theme.LocalHikariMotion
import kotlinx.coroutines.delay

@Composable
fun PlayerScreen(
    vm: PlayerViewModel,
    isInPip: Boolean,
    onClose: () -> Unit,
    onEnterPip: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val motion = LocalHikariMotion.current
    var controlsVisible by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var zoomed by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var sheet by remember { mutableStateOf<PlayerSheet?>(null) }
    var scrubbing by remember { mutableStateOf<Float?>(null) }

    // keep the screen on only while actually playing
    val view = LocalView.current
    LaunchedEffect(state.isPlaying) { view.keepScreenOn = state.isPlaying }
    LaunchedEffect(state.phase) { if (state.phase == PlayerPhase.Closed) onClose() }

    // auto-hide controls while playing
    LaunchedEffect(controlsVisible, state.isPlaying, interactionTick, sheet, scrubbing) {
        if (controlsVisible && state.isPlaying && sheet == null && scrubbing == null) {
            delay(3_500)
            controlsVisible = false
        }
    }
    fun poke() { interactionTick++ }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // ---- video ----
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val screenAspect = maxWidth / maxHeight
            val fill = if (zoomed && !isInPip) maxOf(screenAspect / state.videoAspect, state.videoAspect / screenAspect) else 1f
            vm.videoOutput.Render(
                vm.player,
                Modifier
                    .aspectRatio(state.videoAspect, matchHeightConstraintsFirst = screenAspect > state.videoAspect)
                    .graphicsLayer { scaleX = fill; scaleY = fill },
            )
            // subtitles on top of the video (libass overlay / Media3 cues), not zoomed with it
            SubtitleOverlay(
                player = vm.player,
                assHandler = vm.assHandler,
                keepOriginal = state.settings.keepOriginalSubStyle,
                scale = state.settings.subtitleScale,
                bottomMarginDp = state.settings.subtitleBottomMarginDp,
                modifier = Modifier.aspectRatio(state.videoAspect, matchHeightConstraintsFirst = screenAspect > state.videoAspect),
            )
        }

        if (isInPip) return@Box

        // ---- gestures ----
        PlayerGestures(
            enabled = !locked && state.phase == PlayerPhase.Ready,
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            doubleTapSeconds = state.doubleTapSeconds,
            onTap = { controlsVisible = !controlsVisible; poke() },
            onSeekBy = { vm.seekBy(it); poke() },
            onSeekTo = { vm.seekTo(it); poke() },
            onFastHold = vm::setTemporarySpeed,
            onZoom = { zoomed = it },
        )
        if (locked) {
            // tap anywhere reveals the unlock button
            Box(Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { controlsVisible = true; poke() })
        }

        if (state.isBuffering && state.phase == PlayerPhase.Ready) {
            LoadingIndicator(Modifier.size(64.dp).align(Alignment.Center), color = Color.White)
        }

        // ---- phase overlays ----
        when (val phase = state.phase) {
            PlayerPhase.Loading, PlayerPhase.NeedsPin -> LoadingOverlay(state)
            is PlayerPhase.Failed -> ErrorOverlay(stringResource(phase.message), phase.retryable, onRetry = vm::retry, onClose = onClose)
            else -> Unit
        }

        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            // resume chip
            AnimatedVisibility(
                state.showResumeChip && !locked,
                enter = fadeIn() + slideInHorizontally { -it }, exit = fadeOut() + slideOutHorizontally { -it },
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 24.dp, bottom = 120.dp),
            ) {
                OutlinedButton(onClick = vm::restartFromBeginning, colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)) {
                    Icon(Icons.Rounded.Replay, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.player_from_start))
                }
            }

            // skip button (manual or auto countdown)
            val skip = state.skip
            AnimatedVisibility(
                (skip is SkipPrompt.Button || skip is SkipPrompt.Auto) && !locked && !state.showNext,
                enter = scaleIn(motion.spatial()) + fadeIn(), exit = scaleOut() + fadeOut(),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = 120.dp),
            ) {
                val segment = (skip as? SkipPrompt.Button)?.segment ?: (skip as? SkipPrompt.Auto)?.segment
                if (segment != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (state.autoSkipSeconds != null) {
                            TextButton(onClick = { vm.cancelAutoSkip() }, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
                                Text(stringResource(R.string.cancel))
                            }
                        }
                        val interaction = remember { MutableInteractionSource() }
                        Button(
                            onClick = { vm.cancelAutoSkip(dismiss = false); vm.skip(segment.type, segment.endMs) },
                            interactionSource = interaction,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.pressScale(interaction).hikariGlow(RoundedCornerShape(50), pulse = true),
                        ) {
                            Text(
                                stringResource(skipLabel(segment.type)) +
                                    (state.autoSkipSeconds?.let { " ($it)" } ?: ""),
                            )
                        }
                    }
                }
            }

            // next episode card
            AnimatedVisibility(
                state.showNext && state.next != null && !locked,
                enter = slideInHorizontally(motion.spatial()) { it } + fadeIn(),
                exit = slideOutHorizontally { it } + fadeOut(),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = 110.dp),
            ) {
                state.next?.let { next ->
                    NextEpisodeCard(next.episode, state.nextCountdown, onPlay = vm::playNext, onDismiss = { vm.cancelNextCountdown() })
                }
            }

            // upscaling paused by battery/heat: short visible notice, never silent
            AnimatedVisibility(
                state.upscale.hint != null,
                enter = slideInVertically(motion.spatial()) { -it } + fadeIn(),
                exit = slideOutVertically { -it } + fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = if (state.aniListPrompt != null) 80.dp else 16.dp),
            ) {
                state.upscale.hint?.let { reason ->
                    Row(
                        Modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.75f)).padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.AutoFixOff, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(upscaleHintText(reason), color = Color.White, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            // hold-to-compare while controls are visible and a filter runs
            if (state.upscale.active != null && controlsVisible && !locked && sheet == null) {
                CompareButton(
                    state.upscale.comparing,
                    vm::setComparing,
                    Modifier.align(Alignment.TopEnd).padding(top = 72.dp, end = 24.dp),
                )
            }

            // AniList question (mode "Nachfragen" / rewatch)
            AnimatedVisibility(
                state.aniListPrompt != null && !locked,
                enter = slideInVertically(motion.spatial()) { -it } + fadeIn(),
                exit = slideOutVertically { -it } + fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 16.dp),
            ) {
                AniListPrompt(state.aniListPrompt, onYes = vm::confirmAniList, onNo = vm::dismissAniList)
            }

            // sync failure is visible, never hidden
            if (state.sync is SyncState.Failed && controlsVisible) {
                Row(
                    Modifier.align(Alignment.TopEnd).padding(top = 72.dp, end = 24.dp).clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.CloudOff, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.player_sync_failed), color = Color.White, style = MaterialTheme.typography.labelMedium)
                }
            }

            if (state.phase == PlayerPhase.Ready) BuildDebugTools.PlayerOverlay(state.stats, Modifier.align(Alignment.TopStart).padding(top = 72.dp, start = 16.dp))
        }

        // ---- controls ----
        AnimatedVisibility(
            controlsVisible && state.phase == PlayerPhase.Ready,
            enter = fadeIn(motion.effects()), exit = fadeOut(motion.effects()),
        ) {
            if (locked) {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    FilledIconButton(
                        onClick = { locked = false; poke() },
                        modifier = Modifier.align(Alignment.CenterStart).padding(start = 24.dp).size(56.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.White.copy(alpha = 0.2f), contentColor = Color.White),
                    ) { Icon(Icons.Rounded.LockOpen, stringResource(R.string.player_unlock)) }
                }
            } else {
                Controls(
                    state = state,
                    scrubbing = scrubbing,
                    onScrub = { scrubbing = it; poke() },
                    onScrubEnd = { scrubbing?.let { f -> vm.seekTo((f * state.durationMs).toLong()) }; scrubbing = null },
                    onTogglePlay = { vm.togglePlay(); poke() },
                    onSeekBy = { vm.seekBy(it); poke() },
                    onClose = onClose,
                    onPip = onEnterPip,
                    onLock = { locked = true; controlsVisible = false },
                    onSettings = { sheet = PlayerSheet.Settings },
                    onEpisodes = { sheet = PlayerSheet.Episodes },
                    onNext = state.next?.let { { vm.playNext() } },
                )
            }
        }

        sheet?.let { s ->
            PlayerSheets(
                sheet = s,
                state = state,
                onDismiss = { sheet = null; poke() },
                onNavigate = { sheet = it },
                onQuality = { vm.selectQuality(it); sheet = null },
                onAudio = { vm.selectAudio(it); sheet = null },
                onSubtitle = { vm.selectSubtitle(it); sheet = null },
                onSpeed = { vm.setSpeed(it); sheet = null },
                onEpisode = { vm.playEpisode(it); sheet = null },
                onUpscaleMode = vm::setUpscaleMode,
                onUpscaleFilter = vm::setUpscaleFilter,
                onSharpness = vm::setFsrSharpness,
                onCompare = vm::setComparing,
            )
        }
    }
}

private fun skipLabel(type: SkipType): Int = when (type) {
    SkipType.Recap -> R.string.player_skip_recap
    SkipType.Intro -> R.string.player_skip_intro
    SkipType.Credits, SkipType.Preview -> R.string.player_skip_credits
}

@Composable
private fun Controls(
    state: PlayerUiState,
    scrubbing: Float?,
    onScrub: (Float) -> Unit,
    onScrubEnd: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeekBy: (Int) -> Unit,
    onClose: () -> Unit,
    onPip: () -> Unit,
    onLock: () -> Unit,
    onSettings: () -> Unit,
    onEpisodes: () -> Unit,
    onNext: (() -> Unit)?,
) {
    val motion = LocalHikariMotion.current
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.65f), 0.3f to Color.Transparent, 0.65f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f)),
        ),
    ) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp, vertical = 8.dp)) {
            // top bar
            Row(Modifier.fillMaxWidth().align(Alignment.TopCenter), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back), tint = Color.White) }
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Text(state.episode.seriesTitle, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(
                            state.episode.seasonNumber?.let { "S$it" },
                            state.episode.episodeNumber.takeIf { it.isNotBlank() }?.let { "F$it" },
                            state.episode.title,
                        ).joinToString(" · "),
                        color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onLock) { Icon(Icons.Rounded.Lock, stringResource(R.string.player_lock), tint = Color.White) }
                IconButton(onClick = onPip) { Icon(Icons.Rounded.PictureInPictureAlt, stringResource(R.string.player_pip), tint = Color.White) }
                IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, stringResource(R.string.player_settings), tint = Color.White) }
            }

            // center transport
            Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                IconButton(onClick = { onSeekBy(-10) }, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Rounded.Replay10, stringResource(R.string.player_back10), tint = Color.White, modifier = Modifier.size(40.dp))
                }
                val interaction = remember { MutableInteractionSource() }
                FilledIconButton(
                    onClick = onTogglePlay,
                    interactionSource = interaction,
                    modifier = Modifier.size(84.dp).pressScale(interaction).hikariGlow(CircleShape, radius = 28.dp, pulse = !state.isPlaying),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.primary),
                ) {
                    AnimatedContent(state.isPlaying, transitionSpec = { (scaleIn(motion.spatial()) + fadeIn()).togetherWith(scaleOut() + fadeOut()) }, label = "play") { playing ->
                        Icon(
                            if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            stringResource(if (playing) R.string.player_pause else R.string.player_play),
                            modifier = Modifier.size(48.dp),
                        )
                    }
                }
                IconButton(onClick = { onSeekBy(10) }, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Rounded.Forward10, stringResource(R.string.player_fwd10), tint = Color.White, modifier = Modifier.size(40.dp))
                }
            }

            // bottom: seek bar + actions
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                val dur = state.durationMs.coerceAtLeast(1)
                val shown = scrubbing ?: (state.positionMs.toFloat() / dur)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(formatTime((shown * dur).toLong()), color = Color.White, style = MaterialTheme.typography.labelLarge)
                    Slider(
                        value = shown.coerceIn(0f, 1f),
                        onValueChange = onScrub,
                        onValueChangeFinished = onScrubEnd,
                        colors = SliderDefaults.colors(inactiveTrackColor = Color.White.copy(alpha = 0.3f)),
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                    )
                    Text(formatTime(state.durationMs), color = Color.White, style = MaterialTheme.typography.labelLarge)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    if (state.speed != 1f) {
                        Text("${state.speed}×", color = Color.White, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 12.dp))
                    }
                    TextButton(onClick = onEpisodes, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
                        Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.player_episodes))
                    }
                    if (onNext != null) {
                        TextButton(onClick = onNext, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
                            Icon(Icons.Rounded.SkipNext, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.player_next))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NextEpisodeCard(
    episode: dev.emil.hikari.core.model.Episode,
    countdown: Int?,
    onPlay: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        color = Color.Black.copy(alpha = 0.75f),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.width(300.dp).hikariGlow(RoundedCornerShape(20.dp), radius = 18.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(stringResource(R.string.player_up_next), color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(112.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp))) {
                    ArtworkImage(episode.thumbnail.best(320), null, Modifier.fillMaxSize())
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.detail_episode_n, episode.episodeNumber.ifBlank { "–" }),
                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
                    )
                    Text(episode.title, color = Color.White, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDismiss, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) { Text(stringResource(R.string.cancel)) }
                Spacer(Modifier.weight(1f))
                Button(onClick = onPlay, shapes = ButtonDefaults.shapes()) {
                    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(countdown?.let { stringResource(R.string.player_next_in, it) } ?: stringResource(R.string.player_play))
                }
            }
        }
    }
}

@Composable
private fun LoadingOverlay(state: PlayerUiState) {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            LoadingIndicator(Modifier.size(72.dp))
            Spacer(Modifier.height(16.dp))
            Text(state.episode.seriesTitle, color = Color.White, style = MaterialTheme.typography.titleMedium)
            Text(state.episode.title, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ErrorOverlay(message: String, retryable: Boolean, onRetry: () -> Unit, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.9f)), contentAlignment = Alignment.Center) {
        Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(message, color = Color.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onClose, colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)) { Text(stringResource(R.string.back)) }
                if (retryable) Button(onClick = onRetry, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.state_retry)) }
            }
        }
    }
}

@Composable
private fun AniListPrompt(prompt: dev.emil.hikari.core.data.anilist.AniListAction?, onYes: () -> Unit, onNo: () -> Unit) {
    val text = when (prompt) {
        is dev.emil.hikari.core.data.anilist.AniListAction.AskSync -> stringResource(R.string.anilist_ask_sync, prompt.episode)
        is dev.emil.hikari.core.data.anilist.AniListAction.AskRewatch -> stringResource(R.string.anilist_ask_rewatch, prompt.title)
        else -> return
    }
    androidx.compose.material3.Surface(
        shape = RoundedCornerShape(28.dp),
        color = Color.Black.copy(alpha = 0.78f),
        contentColor = Color.White,
        modifier = Modifier.hikariGlow(RoundedCornerShape(28.dp), radius = 14.dp),
    ) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("AL", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = androidx.compose.ui.text.font.FontWeight.Black)
            Spacer(Modifier.width(10.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = onNo, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) { Text(stringResource(R.string.anilist_no)) }
            Button(onClick = onYes, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.anilist_yes)) }
        }
    }
}
