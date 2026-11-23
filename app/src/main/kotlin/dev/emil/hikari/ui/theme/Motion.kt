package dev.emil.hikari.ui.theme

import android.provider.Settings
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.emil.hikari.core.data.prefs.MotionLevel

/**
 * Central motion tokens. Every animation in the app reads its spec from here so the
 * "Voll / Normal / Reduziert" setting (and the system's "remove animations") apply everywhere.
 */
@Immutable
class HikariMotion(val level: MotionLevel, val forcedBySystem: Boolean = false) {
    val isReduced: Boolean get() = level == MotionLevel.Reduced
    val isFull: Boolean get() = level == MotionLevel.Full

    /** Shared elements and large spatial transitions. */
    val sharedElements: Boolean get() = !isReduced

    /** Position/size changes: bouncy in Full, critically damped in Normal, instant in Reduced. */
    fun <T> spatial(): FiniteAnimationSpec<T> = when (level) {
        MotionLevel.Full -> spring(dampingRatio = 0.62f, stiffness = 420f)
        MotionLevel.Normal -> spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 600f)
        MotionLevel.Reduced -> snap()
    }

    /** Slower spatial spring for big artwork. */
    fun <T> spatialSlow(): FiniteAnimationSpec<T> = when (level) {
        MotionLevel.Full -> spring(dampingRatio = 0.75f, stiffness = 220f)
        MotionLevel.Normal -> spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 340f)
        MotionLevel.Reduced -> snap()
    }

    /** Color/alpha changes; never bouncy. */
    fun <T> effects(): FiniteAnimationSpec<T> = when (level) {
        MotionLevel.Full -> tween(durationMillis = 420)
        MotionLevel.Normal -> tween(durationMillis = 260)
        MotionLevel.Reduced -> tween(durationMillis = 90)
    }

    val pressedScale: Float
        get() = when (level) {
            MotionLevel.Full -> 0.92f
            MotionLevel.Normal -> 0.97f
            MotionLevel.Reduced -> 1f
        }

    val glow: Boolean get() = !isReduced
    val glowPulse: Boolean get() = isFull
    val staggerMillis: Int get() = if (isFull) 45 else if (level == MotionLevel.Normal) 20 else 0
    val heroAutoAdvance: Boolean get() = !isReduced
}

val LocalHikariMotion = staticCompositionLocalOf { HikariMotion(MotionLevel.Full) }

/** Resolves the effective motion level; the system "remove animations" setting wins. */
@Composable
fun rememberEffectiveMotion(setting: MotionLevel): HikariMotion {
    val context = LocalContext.current
    var systemOff by remember { mutableStateOf(animationsDisabled(context)) }
    LifecycleResumeEffect(Unit) {
        systemOff = animationsDisabled(context)
        onPauseOrDispose { }
    }
    return remember(setting, systemOff) {
        if (systemOff) HikariMotion(MotionLevel.Reduced, forcedBySystem = true) else HikariMotion(setting)
    }
}

private fun animationsDisabled(context: android.content.Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
