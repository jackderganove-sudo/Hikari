package dev.emil.hikari.debug

import androidx.compose.runtime.Composable
import org.koin.core.module.Module

/**
 * Developer tools. The implementation `BuildDebugTools` lives in `src/debug`
 * (API structure screen, credential override); `src/release` ships a no-op, so
 * none of the debug UI or recording code is compiled into release builds.
 */
interface DebugTools {
    /** Must bind a [dev.emil.hikari.core.api.ResponseShapeRecorder]. */
    val koinModule: Module
    val available: Boolean

    @Composable
    fun SettingsSection(onOpenApiShapes: () -> Unit)

    @Composable
    fun ApiShapesScreen(onBack: () -> Unit)

    /** Player debug numbers (resolution, bitrate, codec, Widevine level, buffer). */
    @Composable
    fun PlayerOverlay(stats: dev.emil.hikari.ui.player.PlayerStats, modifier: androidx.compose.ui.Modifier)
}
