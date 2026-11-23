package dev.emil.hikari.debug

import androidx.compose.runtime.Composable
import dev.emil.hikari.core.api.ResponseShapeRecorder
import org.koin.dsl.module

/** Release: no recorder, no debug UI. */
object BuildDebugTools : DebugTools {
    override val koinModule = module { single { ResponseShapeRecorder.None } }
    override val available = false

    @Composable
    override fun SettingsSection(onOpenApiShapes: () -> Unit) = Unit

    @Composable
    override fun ApiShapesScreen(onBack: () -> Unit) = Unit
}
