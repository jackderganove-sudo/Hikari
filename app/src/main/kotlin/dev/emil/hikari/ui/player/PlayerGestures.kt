package dev.emil.hikari.ui.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.emil.hikari.ui.theme.LocalHikariMotion
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class DragMode { None, Brightness, Volume, Seek }

/**
 * Gesture surface over the video. Kept inside `WindowInsets.systemGestures` so it never competes
 * with the system back/home swipes. Disabled while the controls are locked.
 */
@Composable
fun PlayerGestures(
    enabled: Boolean,
    positionMs: Long,
    durationMs: Long,
    doubleTapSeconds: Int,
    onTap: () -> Unit,
    onSeekBy: (Int) -> Unit,
    onSeekTo: (Long) -> Unit,
    onFastHold: (Boolean) -> Unit,
    onZoom: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val motion = LocalHikariMotion.current
    val scope = rememberCoroutineScope()
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    var burst by remember { mutableStateOf<SeekBurst?>(null) }
    var burstJob by remember { mutableStateOf<Job?>(null) }
    var dragMode by remember { mutableStateOf(DragMode.None) }
    var dragLevel by remember { mutableFloatStateOf(0f) }
    var seekPreviewMs by remember { mutableLongStateOf(0L) }
    var fastHold by remember { mutableStateOf(false) }
    val ripple = remember { Animatable(0f) }
    val pos by rememberUpdatedState(positionMs)
    val dur by rememberUpdatedState(durationMs)
    val step by rememberUpdatedState(doubleTapSeconds)

    fun handleDoubleTap(side: Side) {
        val now = System.currentTimeMillis()
        burst = accumulateSeek(burst, side, now, step)
        onSeekBy(if (side == Side.Left) -step else step)
        haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
        scope.launch {
            ripple.snapTo(0f)
            if (!motion.isReduced) ripple.animateTo(1f, tween(450))
        }
        burstJob?.cancel()
        burstJob = scope.launch { delay(900); burst = null }
    }

    BoxWithConstraints(modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemGestures)) {
        val widthPx = constraints.maxWidth.toFloat()
        val heightPx = constraints.maxHeight.toFloat()

        Box(
            Modifier
                .fillMaxSize()
                .then(
                    if (!enabled) Modifier else Modifier
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { onTap() },
                                onDoubleTap = { o -> handleDoubleTap(if (o.x < widthPx / 2) Side.Left else Side.Right) },
                                onPress = {
                                    val hold = scope.launch {
                                        delay(550)
                                        fastHold = true
                                        onFastHold(true)
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                    tryAwaitRelease()
                                    hold.cancel()
                                    if (fastHold) { fastHold = false; onFastHold(false) }
                                },
                            )
                        }
                        .pointerInput(Unit) {
                            var startX = 0f
                            var accX = 0f
                            var accY = 0f
                            detectDragGestures(
                                onDragStart = { o ->
                                    startX = o.x; accX = 0f; accY = 0f; dragMode = DragMode.None
                                },
                                onDragEnd = {
                                    if (dragMode == DragMode.Seek) onSeekTo(seekPreviewMs)
                                    dragMode = DragMode.None
                                },
                                onDragCancel = { dragMode = DragMode.None },
                                onDrag = { change, delta ->
                                    change.consume()
                                    accX += delta.x; accY += delta.y
                                    if (dragMode == DragMode.None && (abs(accX) > 24f || abs(accY) > 24f)) {
                                        dragMode = when {
                                            abs(accX) > abs(accY) -> DragMode.Seek.also { seekPreviewMs = pos }
                                            startX < widthPx / 2 -> DragMode.Brightness.also { dragLevel = currentBrightness(context) }
                                            else -> DragMode.Volume.also {
                                                dragLevel = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() /
                                                    audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                            }
                                        }
                                    }
                                    when (dragMode) {
                                        DragMode.Seek -> seekPreviewMs = (pos + swipeSeekOffsetMs(accX / widthPx, dur)).coerceIn(0, dur.coerceAtLeast(0))
                                        DragMode.Brightness -> {
                                            dragLevel = (dragLevel - delta.y / heightPx).coerceIn(0.01f, 1f)
                                            (context as? Activity)?.window?.let { w ->
                                                w.attributes = w.attributes.apply { screenBrightness = dragLevel }
                                            }
                                        }
                                        DragMode.Volume -> {
                                            dragLevel = (dragLevel - delta.y / heightPx).coerceIn(0f, 1f)
                                            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (dragLevel * max).toInt(), 0)
                                        }
                                        DragMode.None -> Unit
                                    }
                                },
                            )
                        }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                var zoom = 1f
                                do {
                                    val event = awaitPointerEvent()
                                    if (event.changes.size >= 2) zoom *= event.calculateZoom()
                                } while (event.changes.any { it.pressed })
                                if (zoom > 1.12f) onZoom(true) else if (zoom < 0.88f) onZoom(false)
                            }
                        },
                ),
        )

        // double-tap ripple + running sum
        burst?.let { b ->
            Box(
                Modifier
                    .fillMaxHeight()
                    .width(maxWidth * 0.4f)
                    .align(if (b.side == Side.Left) Alignment.CenterStart else Alignment.CenterEnd)
                    .drawBehind {
                        val center = Offset(if (b.side == Side.Left) 0f else size.width, size.height / 2)
                        drawCircle(Color.White.copy(alpha = 0.18f * (1f - ripple.value * 0.5f)), radius = size.height * (0.55f + 0.25f * ripple.value), center = center)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(if (b.side == Side.Left) Icons.Rounded.FastRewind else Icons.Rounded.FastForward, null, tint = Color.White, modifier = Modifier.size(36.dp))
                    Text("${if (b.side == Side.Left) "−" else "+"}${b.totalSeconds} s", color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
            }
        }

        // swipe indicators
        AnimatedVisibility(
            visible = dragMode == DragMode.Brightness || dragMode == DragMode.Volume,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center),
        ) {
            LevelPill(if (dragMode == DragMode.Brightness) Icons.Rounded.BrightnessMedium else Icons.Rounded.VolumeUp, dragLevel)
        }
        AnimatedVisibility(
            visible = dragMode == DragMode.Seek,
            enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut(),
            modifier = Modifier.align(Alignment.Center),
        ) {
            val delta = seekPreviewMs - positionMs
            Box(Modifier.clip(RoundedCornerShape(20.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 20.dp, vertical = 12.dp)) {
                Text(
                    "${formatTime(seekPreviewMs)}  (${if (delta >= 0) "+" else "−"}${formatTime(abs(delta))})",
                    color = Color.White, style = MaterialTheme.typography.titleLarge,
                )
            }
        }
        AnimatedVisibility(fastHold, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp)) {
            Row(
                Modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Rounded.FastForward, null, tint = Color.White, modifier = Modifier.size(20.dp))
                Text("2×", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun LevelPill(icon: androidx.compose.ui.graphics.vector.ImageVector, level: Float) {
    Row(
        Modifier.clip(RoundedCornerShape(24.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, tint = Color.White)
        LinearProgressIndicator(
            progress = { level },
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
            drawStopIndicator = {},
            modifier = Modifier.width(140.dp).height(6.dp),
        )
    }
}

private fun currentBrightness(context: Context): Float {
    val window = (context as? Activity)?.window
    val own = window?.attributes?.screenBrightness ?: -1f
    if (own >= 0f) return own
    return runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f)
}
