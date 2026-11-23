package dev.emil.hikari.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.emil.hikari.ui.theme.LocalHikariMotion

/**
 * Subtle glow behind accent/focused elements. Intensity animates with [active];
 * in "Voll" the glow breathes gently, in "Reduziert" it is off.
 */
@Composable
fun Modifier.hikariGlow(
    shape: Shape,
    active: Boolean = true,
    color: Color = MaterialTheme.colorScheme.primary,
    radius: Dp = 18.dp,
    pulse: Boolean = false,
): Modifier {
    val motion = LocalHikariMotion.current
    if (!motion.glow) return this
    val target by animateFloatAsState(if (active) 1f else 0f, motion.effects(), label = "glow")
    val breathing = if (pulse && motion.glowPulse) {
        val t = rememberInfiniteTransition(label = "glowPulse")
        t.animateFloat(0.55f, 1f, infiniteRepeatable(tween(1800), RepeatMode.Reverse), label = "pulse").value
    } else 1f
    return this.dropShadow(shape) {
        this.radius = radius.toPx()
        this.color = color
        this.alpha = 0.55f * target * breathing
    }
}

/** Press feedback: compress on press, spring back past rest in "Voll". */
@Composable
fun Modifier.pressScale(interaction: InteractionSource, extraFocus: Boolean = true): Modifier {
    val motion = LocalHikariMotion.current
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val target = when {
        pressed -> motion.pressedScale
        focused && extraFocus && !motion.isReduced -> 1.04f
        else -> 1f
    }
    val scale by animateFloatAsState(target, motion.spatial(), label = "press")
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

/** Staggered entrance: fades and lifts items in by index, once per composition. */
@Composable
fun Modifier.staggeredEntrance(index: Int): Modifier {
    val motion = LocalHikariMotion.current
    if (motion.isReduced) return this
    val delay = (index.coerceAtMost(8)) * motion.staggerMillis
    val state = remember { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        state.animateTo(1f, tween(durationMillis = if (motion.isFull) 520 else 300, delayMillis = delay))
    }
    return graphicsLayer {
        alpha = state.value
        translationY = (1f - state.value) * 24.dp.toPx()
    }
}
