package dev.emil.hikari.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import dev.emil.hikari.core.data.prefs.AppSettings
import dev.emil.hikari.core.data.prefs.ThemeMode

/** Hikari's own seed: a luminous violet (used without Material You). */
val HikariSeed = Color(0xFF6B4EFF)

@Immutable
data class Appearance(val isDark: Boolean, val trueBlack: Boolean)

val LocalAppearance = staticCompositionLocalOf { Appearance(isDark = false, trueBlack = false) }

@Composable
fun HikariTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = when (settings.themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val trueBlack = dark && settings.trueBlack
    val context = LocalContext.current
    val scheme = remember(dark, trueBlack, settings.dynamicColor) {
        val base = if (settings.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else {
            dynamicColorScheme(seedColor = HikariSeed, isDark = dark, isAmoled = false, style = PaletteStyle.Expressive)
        }
        if (trueBlack) base.toTrueBlack() else base
    }
    val motion = rememberEffectiveMotion(settings.motion)
    val animated = animateColorScheme(scheme, motion)

    // System bar icons follow the app theme, not the system night mode.
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }

    CompositionLocalProvider(
        LocalHikariMotion provides motion,
        LocalAppearance provides Appearance(dark, trueBlack),
    ) {
        MaterialExpressiveTheme(
            colorScheme = animated,
            motionScheme = if (motion.isFull) MotionScheme.expressive() else MotionScheme.standard(),
            typography = HikariTypography,
            content = content,
        )
    }
}

/** Pure black surfaces for OLED, keeping containers slightly raised so cards stay visible. */
fun ColorScheme.toTrueBlack(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0A0A0C),
    surfaceContainer = Color(0xFF111114),
    surfaceContainerHigh = Color(0xFF18181C),
    surfaceContainerHighest = Color(0xFF202026),
)

/** Animates the colour roles that are visible on large areas (theme, cover scheme changes). */
@Composable
fun animateColorScheme(target: ColorScheme, motion: HikariMotion = LocalHikariMotion.current): ColorScheme {
    val spec = motion.effects<Color>()
    @Composable fun a(c: Color): Color = animateColorAsState(c, spec, label = "scheme").value
    return target.copy(
        primary = a(target.primary),
        onPrimary = a(target.onPrimary),
        primaryContainer = a(target.primaryContainer),
        onPrimaryContainer = a(target.onPrimaryContainer),
        secondary = a(target.secondary),
        onSecondary = a(target.onSecondary),
        secondaryContainer = a(target.secondaryContainer),
        onSecondaryContainer = a(target.onSecondaryContainer),
        tertiary = a(target.tertiary),
        tertiaryContainer = a(target.tertiaryContainer),
        onTertiaryContainer = a(target.onTertiaryContainer),
        background = a(target.background),
        onBackground = a(target.onBackground),
        surface = a(target.surface),
        onSurface = a(target.onSurface),
        onSurfaceVariant = a(target.onSurfaceVariant),
        surfaceContainerLow = a(target.surfaceContainerLow),
        surfaceContainer = a(target.surfaceContainer),
        surfaceContainerHigh = a(target.surfaceContainerHigh),
        surfaceContainerHighest = a(target.surfaceContainerHighest),
        outline = a(target.outline),
        outlineVariant = a(target.outlineVariant),
    )
}

/**
 * Re-themes [content] from an artwork seed colour (detail pages). Falls back to the
 * surrounding theme until the seed is known and animates the switch.
 */
@Composable
fun CoverTheme(seed: Color?, content: @Composable () -> Unit) {
    val appearance = LocalAppearance.current
    val base = MaterialTheme.colorScheme
    val target = remember(seed, appearance, base) {
        if (seed == null) base
        else dynamicColorScheme(
            seedColor = seed,
            isDark = appearance.isDark,
            isAmoled = false,
            // Vibrant keeps the cover's hue; Expressive rotates it too far for artwork-derived themes.
            style = PaletteStyle.Vibrant,
        ).let { if (appearance.trueBlack) it.toTrueBlack() else it }
    }
    MaterialTheme(colorScheme = animateColorScheme(target), typography = MaterialTheme.typography, content = content)
}
