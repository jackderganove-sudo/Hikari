package dev.emil.hikari.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import dev.emil.hikari.ui.theme.LocalHikariMotion

val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }
val LocalNavAnimatedScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

/**
 * Shared-element bounds for artwork (cover → detail header). No-op when motion is
 * reduced or the screen is not inside the main NavHost.
 */
@Composable
fun Modifier.sharedArtwork(key: String?, renderInOverlay: Boolean = true): Modifier {
    val motion = LocalHikariMotion.current
    val shared = LocalSharedTransitionScope.current
    val animated = LocalNavAnimatedScope.current
    if (key == null || shared == null || animated == null || !motion.sharedElements) return this
    val transform = BoundsTransform { _: Rect, _: Rect -> motion.spatialSlow() }
    return with(shared) {
        this@sharedArtwork.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = animated,
            boundsTransform = transform,
            resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
            renderInOverlayDuringTransition = renderInOverlay,
        )
    }
}

/** Shared text (titles) that morphs between screens. */
@Composable
fun Modifier.sharedText(key: String?): Modifier {
    val motion = LocalHikariMotion.current
    val shared = LocalSharedTransitionScope.current
    val animated = LocalNavAnimatedScope.current
    if (key == null || shared == null || animated == null || !motion.sharedElements) return this
    return with(shared) {
        this@sharedText.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = animated,
            boundsTransform = BoundsTransform { _: Rect, _: Rect -> motion.spatial() },
        )
    }
}
