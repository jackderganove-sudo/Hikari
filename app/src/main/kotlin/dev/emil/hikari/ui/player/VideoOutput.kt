package dev.emil.hikari.ui.player

import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW

/**
 * Where decoded frames go. Phase 2 uses [SurfaceVideoOutput]: a SurfaceView keeps the secure
 * output path, so Widevine L1 can play its full resolution. Phase 3 (upscaling) plugs in a
 * TextureView/GL output that needs Widevine forced to L3 – [requiresL3] tells the engine.
 */
interface VideoOutput {
    val name: String

    /** True if frames must be readable by the app (GL post-processing) → secure path impossible. */
    val requiresL3: Boolean

    @Composable
    fun Render(player: Player, modifier: Modifier)
}

object SurfaceVideoOutput : VideoOutput {
    override val name = "SurfaceView (sicher)"
    override val requiresL3 = false

    @OptIn(UnstableApi::class)
    @Composable
    override fun Render(player: Player, modifier: Modifier) {
        PlayerSurface(player = player, modifier = modifier, surfaceType = SURFACE_TYPE_SURFACE_VIEW)
    }
}

/** Not used yet; placeholder of the Phase 3 path (TextureView, frames reachable for GL). */
object TextureVideoOutput : VideoOutput {
    override val name = "TextureView"
    override val requiresL3 = true

    @OptIn(UnstableApi::class)
    @Composable
    override fun Render(player: Player, modifier: Modifier) {
        PlayerSurface(player = player, modifier = modifier, surfaceType = SURFACE_TYPE_TEXTURE_VIEW)
    }
}
