package dev.emil.hikari.ui.player

import android.util.TypedValue
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.kt.withAssSupport

/** Whether the native libass libraries (libasskt → libass → libfribidi) load on this device. */
object LibassSupport {
    val available: Boolean by lazy {
        try {
            System.loadLibrary("asskt")
            true
        } catch (t: Throwable) {
            false
        }
    }
}

/**
 * Subtitles above the video, same size as the video: libass draws ASS into its own overlay
 * (works with the secure SurfaceView), Media3 draws VTT cues. With "Original-Styling" off,
 * [scale] and [bottomMarginDp] apply.
 */
@OptIn(UnstableApi::class)
@Composable
fun SubtitleOverlay(
    player: Player,
    assHandler: AssHandler?,
    keepOriginal: Boolean,
    scale: Float,
    bottomMarginDp: Int,
    modifier: Modifier = Modifier,
) {
    val holder = androidx.compose.runtime.remember { arrayOfNulls<SubtitleView>(1) }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            SubtitleView(ctx).also { sv ->
                assHandler?.let { sv.withAssSupport(it) }
                holder[0] = sv
            }
        },
        update = { sv ->
            holder[0] = sv
            val s = if (keepOriginal) 1f else scale
            sv.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * s)
            sv.setApplyEmbeddedStyles(keepOriginal)
            sv.translationY = if (keepOriginal) 0f else -TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, bottomMarginDp.toFloat(), sv.resources.displayMetrics,
            )
        },
    )
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                holder[0]?.setCues(cueGroup.cues)
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    // libass creates its renderer only when an ASS track appears: apply the scale once it exists
    // (its renderCallback belongs to libass' own overlay view, so it is not taken over here)
    val fontScale = if (keepOriginal) 1f else scale
    androidx.compose.runtime.LaunchedEffect(assHandler, fontScale) {
        if (assHandler == null) return@LaunchedEffect
        var applied: Any? = null
        while (true) {
            val r = assHandler.render
            if (r != null && r !== applied) {
                r.setFontScale(fontScale)
                applied = r
            }
            kotlinx.coroutines.delay(500)
        }
    }
}
