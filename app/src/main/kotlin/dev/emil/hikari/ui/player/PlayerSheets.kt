package dev.emil.hikari.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.emil.hikari.R
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.ui.components.ArtworkImage
import java.util.Locale

enum class PlayerSheet { Settings, Quality, Audio, Subtitles, Speed, Episodes, Upscale }

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

@Composable
fun PlayerSheets(
    sheet: PlayerSheet,
    state: PlayerUiState,
    onDismiss: () -> Unit,
    onNavigate: (PlayerSheet) -> Unit,
    onQuality: (Int) -> Unit,
    onAudio: (String) -> Unit,
    onSubtitle: (SubtitleChoice) -> Unit,
    onSpeed: (Float) -> Unit,
    onEpisode: (Episode) -> Unit,
    onUpscaleMode: (dev.emil.hikari.core.data.playback.UpscaleMode) -> Unit = {},
    onUpscaleFilter: (dev.emil.hikari.core.data.playback.UpscaleFilter) -> Unit = {},
    onSharpness: (Float) -> Unit = {},
    onCompare: (Boolean) -> Unit = {},
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        when (sheet) {
            PlayerSheet.Settings -> {
                SheetTitle(R.string.player_settings)
                NavRow(Icons.Rounded.HighQuality, R.string.player_quality, qualityLabel(state.selectedQuality)) { onNavigate(PlayerSheet.Quality) }
                if (state.audioOptions.size > 1) {
                    NavRow(Icons.Rounded.Language, R.string.player_audio, languageName(state.audioLocale)) { onNavigate(PlayerSheet.Audio) }
                }
                NavRow(Icons.Rounded.Subtitles, R.string.player_subtitles, subtitleLabel(state.subtitle)) { onNavigate(PlayerSheet.Subtitles) }
                NavRow(Icons.Rounded.Speed, R.string.player_speed, "${state.speed}×") { onNavigate(PlayerSheet.Speed) }
                NavRow(
                    Icons.Rounded.AutoFixHigh,
                    R.string.upscale_title,
                    state.upscale.active?.label ?: stringResource(if (state.upscale.mode == dev.emil.hikari.core.data.playback.UpscaleMode.Off) R.string.upscale_off else R.string.upscale_standby),
                ) { onNavigate(PlayerSheet.Upscale) }
            }
            PlayerSheet.Upscale -> {
                SheetTitle(R.string.upscale_title)
                UpscaleSheetContent(state.upscale, onUpscaleMode, onUpscaleFilter, onSharpness, onCompare)
            }
            PlayerSheet.Quality -> {
                SheetTitle(R.string.player_quality)
                ChoiceRow(stringResource(R.string.player_quality_auto), state.selectedQuality == 0) { onQuality(0) }
                // only resolutions Media3 actually reports for this stream/device
                state.qualities.forEach { h -> ChoiceRow("${h}p", state.selectedQuality == h) { onQuality(h) } }
            }
            PlayerSheet.Audio -> {
                SheetTitle(R.string.player_audio)
                state.audioOptions.forEach { l -> ChoiceRow(languageName(l), l == state.audioLocale) { onAudio(l) } }
            }
            PlayerSheet.Subtitles -> {
                SheetTitle(R.string.player_subtitles)
                state.subtitleOptions.forEach { c -> ChoiceRow(subtitleLabel(c), c == state.subtitle) { onSubtitle(c) } }
            }
            PlayerSheet.Speed -> {
                SheetTitle(R.string.player_speed)
                SPEEDS.forEach { s -> ChoiceRow(if (s == 1f) stringResource(R.string.player_speed_normal) else "${s}×", s == state.speed) { onSpeed(s) } }
            }
            PlayerSheet.Episodes -> {
                SheetTitle(R.string.player_episodes)
                LazyColumn(Modifier.fillMaxWidth()) {
                    items(state.seasonEpisodes, key = { it.id }) { e ->
                        val current = e.id == state.episode.id
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = !current) { onEpisode(e) }.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.width(120.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp))) {
                                ArtworkImage(e.thumbnail.best(320), null, Modifier.fillMaxSize())
                            }
                            Spacer(Modifier.width(12.dp))
                            androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.detail_episode_n, e.episodeNumber.ifBlank { "–" }),
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(e.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            if (current) Icon(Icons.Rounded.Check, stringResource(R.string.player_now_playing), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.padding(bottom = 24.dp))
    }
}

@Composable
private fun SheetTitle(res: Int) {
    Text(stringResource(res), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
}

@Composable
private fun NavRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, value: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(label)) },
        supportingContent = { Text(value) },
        leadingContent = { Icon(icon, null) },
        trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) },
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        trailingContent = { if (selected) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary) },
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun qualityLabel(h: Int) = if (h == 0) stringResource(R.string.player_quality_auto) else "${h}p"

@Composable
private fun subtitleLabel(c: SubtitleChoice): String = when (c) {
    SubtitleChoice.Off -> stringResource(R.string.player_subtitles_off)
    is SubtitleChoice.Hard -> languageName(c.locale)
    is SubtitleChoice.Soft -> languageName(c.locale) + " · " + stringResource(R.string.player_subtitles_soft)
}

fun languageName(locale: String): String =
    runCatching { Locale.forLanguageTag(locale).let { it.getDisplayName(Locale.getDefault()) }.replaceFirstChar { it.uppercase() } }
        .getOrDefault(locale).ifBlank { locale }
