package dev.emil.hikari.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.emil.hikari.R
import dev.emil.hikari.core.data.playback.UpscaleBlock
import dev.emil.hikari.core.data.playback.UpscaleFilter
import dev.emil.hikari.core.data.playback.UpscaleMode
import dev.emil.hikari.ui.components.hikariGlow

/** Player menu → "Bildverbesserung": mode, filter, FSR sharpness, hold-to-compare. */
@Composable
fun UpscaleSheetContent(
    ui: UpscaleUi,
    onMode: (UpscaleMode) -> Unit,
    onFilter: (UpscaleFilter) -> Unit,
    onSharpness: (Float) -> Unit,
    onCompare: (Boolean) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        Choices(
            label = stringResource(R.string.upscale_mode),
            options = listOf(
                UpscaleMode.Off to stringResource(R.string.upscale_off),
                UpscaleMode.Auto to stringResource(R.string.upscale_auto),
                UpscaleMode.Always to stringResource(R.string.upscale_always),
            ),
            selected = ui.mode,
            onSelect = onMode,
        )
        Choices(
            label = stringResource(R.string.upscale_filter),
            options = UpscaleFilter.entries.map { it to it.label },
            selected = ui.filter,
            onSelect = onFilter,
        )
        if (ui.filter == UpscaleFilter.Fsr) {
            Text(stringResource(R.string.upscale_sharpness, String.format(java.util.Locale.GERMANY, "%.1f", ui.sharpness)), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
            // 0 = strongest sharpening (AMD stops); shown inverted so "right" means sharper
            Slider(value = 2f - ui.sharpness, onValueChange = { onSharpness(2f - it) }, valueRange = 0f..2f, steps = 19)
        }
        Text(
            statusText(ui),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, top = 8.dp),
        )
        if (ui.active != null) {
            Spacer(Modifier.height(12.dp))
            CompareButton(ui.comparing, onCompare)
        }
    }
}

/** Press and hold: original (bilinear) image; release: filtered again. */
@Composable
fun CompareButton(comparing: Boolean, onCompare: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .hikariGlow(shape, active = !comparing, radius = 10.dp)
            .clip(shape)
            .background(if (comparing) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    onCompare(true)
                    try { tryAwaitRelease() } finally { onCompare(false) }
                })
            }
            .semantics { role = Role.Button }
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Compare, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(if (comparing) R.string.upscale_comparing else R.string.upscale_hold_compare))
    }
}

@Composable
private fun statusText(ui: UpscaleUi): String = when {
    ui.active != null -> stringResource(R.string.upscale_status_active, ui.active.label)
    ui.mode == UpscaleMode.Off -> stringResource(R.string.upscale_status_off)
    else -> when (ui.block) {
        UpscaleBlock.BatteryLow -> stringResource(R.string.upscale_paused_battery)
        UpscaleBlock.Thermal -> stringResource(R.string.upscale_paused_thermal)
        UpscaleBlock.L3TooLow -> stringResource(R.string.upscale_status_l3_low)
        UpscaleBlock.NotNeeded, null -> stringResource(R.string.upscale_status_not_needed)
    }
}

@Composable
private fun <T> Choices(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            options.forEachIndexed { i, (value, text) ->
                ToggleButton(
                    checked = value == selected,
                    onCheckedChange = { onSelect(value) },
                    shapes = when (i) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
                ) { Text(text, maxLines = 1) }
            }
        }
    }
}

/** Short notice in the player when battery or heat pause upscaling. */
@Composable
fun upscaleHintText(reason: UpscaleBlock): String = when (reason) {
    UpscaleBlock.BatteryLow -> stringResource(R.string.upscale_paused_battery)
    UpscaleBlock.Thermal -> stringResource(R.string.upscale_paused_thermal)
    else -> ""
}
