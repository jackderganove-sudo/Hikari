package dev.emil.hikari.ui.anilist

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.SyncProblem
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.emil.hikari.R
import dev.emil.hikari.core.api.anilist.AniListMedia
import dev.emil.hikari.core.api.anilist.AniListStatus
import dev.emil.hikari.core.data.anilist.AniListConnection
import dev.emil.hikari.core.data.anilist.AniListService
import dev.emil.hikari.core.data.anilist.MatchCandidate
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.Season
import dev.emil.hikari.ui.components.ArtworkImage
import dev.emil.hikari.ui.components.hikariGlow
import dev.emil.hikari.ui.components.pressScale
import dev.emil.hikari.ui.components.staggeredEntrance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface AniListBadgeState {
    data object Hidden : AniListBadgeState
    /** Not connected: small "Mit AniList verbinden" chip. */
    data object Connect : AniListBadgeState
    data object Reconnect : AniListBadgeState
    data object Loading : AniListBadgeState
    data class Mapped(val media: AniListMedia) : AniListBadgeState
    data class NeedsCheck(val media: AniListMedia) : AniListBadgeState
    data object Unmapped : AniListBadgeState
}

sealed interface CandidateList {
    data object Loading : CandidateList
    data object Failed : CandidateList
    data class Loaded(val items: List<MatchCandidate>) : CandidateList
}

data class MappingSheetState(val seasonTitle: String, val currentMediaId: Int?, val candidates: CandidateList)

/**
 * AniList badge and mapping sheet for the season shown on the detail page.
 * Lives in the DetailViewModel's scope; [bind] is called whenever season/episodes/connection change.
 */
class AniListSeasonController(private val service: AniListService, private val scope: CoroutineScope) {
    private data class Target(val seriesId: String, val seriesTitle: String, val season: Season, val episodes: List<Episode>)

    private val _badge = MutableStateFlow<AniListBadgeState>(AniListBadgeState.Hidden)
    val badge: StateFlow<AniListBadgeState> = _badge.asStateFlow()
    private val _sheet = MutableStateFlow<MappingSheetState?>(null)
    val sheet: StateFlow<MappingSheetState?> = _sheet.asStateFlow()

    private var target: Target? = null
    private var badgeJob: Job? = null
    private var searchJob: Job? = null

    fun bind(connection: AniListConnection, seriesId: String, seriesTitle: String, season: Season?, episodes: List<Episode>?) {
        badgeJob?.cancel()
        when (connection) {
            AniListConnection.Disconnected -> {
                _badge.value = if (service.available) AniListBadgeState.Connect else AniListBadgeState.Hidden
                target = null
                return
            }
            AniListConnection.NeedsReconnect -> { _badge.value = AniListBadgeState.Reconnect; return }
            is AniListConnection.Connected -> Unit
        }
        if (season == null || episodes == null) { _badge.value = AniListBadgeState.Loading; return }
        val t = Target(seriesId, seriesTitle, season, episodes)
        target = t
        loadBadge(t)
    }

    private fun loadBadge(t: Target) {
        badgeJob?.cancel()
        _badge.value = AniListBadgeState.Loading
        badgeJob = scope.launch {
            _badge.value = try {
                val mapping = service.mappingFor(t.seriesId, t.seriesTitle, t.season, t.episodes)
                val media = mapping?.media
                when {
                    media == null -> AniListBadgeState.Unmapped
                    else -> {
                        // fresh list entry (status/progress may have changed elsewhere)
                        val fresh = runCatching { service.mediaById(media.id, refresh = true) }.getOrDefault(media)
                        if (mapping.needsConfirmation) AniListBadgeState.NeedsCheck(fresh) else AniListBadgeState.Mapped(fresh)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AniListBadgeState.Unmapped
            }
        }
    }

    fun openSheet() {
        val t = target ?: return
        val current = (badge.value as? AniListBadgeState.Mapped)?.media?.id ?: (badge.value as? AniListBadgeState.NeedsCheck)?.media?.id
        _sheet.value = MappingSheetState(t.season.title.ifBlank { t.seriesTitle }, current, CandidateList.Loading)
        search(null)
    }

    fun search(query: String?) {
        val t = target ?: return
        searchJob?.cancel()
        _sheet.update { it?.copy(candidates = CandidateList.Loading) }
        searchJob = scope.launch {
            val result = try {
                CandidateList.Loaded(service.candidates(service.seasonInfo(t.seriesId, t.seriesTitle, t.season, t.episodes), query?.trim()?.takeIf { it.isNotEmpty() }))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CandidateList.Failed
            }
            _sheet.update { it?.copy(candidates = result) }
        }
    }

    /** [media] null = "Keine Zuordnung". Accepting the suggested match counts as "confirmed". */
    fun choose(media: AniListMedia?) {
        val t = target ?: return
        val source = if (media != null && media.id == _sheet.value?.currentMediaId) "confirmed" else "manual"
        _sheet.value = null
        scope.launch {
            service.setMapping(t.seriesId, t.season.id, media, source)
            loadBadge(t)
        }
    }

    fun dismissSheet() {
        searchJob?.cancel()
        _sheet.value = null
    }
}

// ---- UI ----

@Composable
fun AniListBadge(state: AniListBadgeState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (state == AniListBadgeState.Hidden) return
    if (state == AniListBadgeState.Connect) {
        androidx.compose.material3.AssistChip(
            onClick = onClick,
            label = { Text(stringResource(R.string.anilist_connect_chip)) },
            leadingIcon = { Icon(Icons.Rounded.Link, null, Modifier.size(16.dp)) },
            modifier = modifier,
        )
        return
    }
    val interaction = remember { MutableInteractionSource() }
    val attention = state is AniListBadgeState.NeedsCheck || state == AniListBadgeState.Reconnect
    Surface(
        onClick = onClick,
        enabled = state != AniListBadgeState.Loading,
        interactionSource = interaction,
        shape = RoundedCornerShape(50),
        color = when (state) {
            AniListBadgeState.Reconnect -> MaterialTheme.colorScheme.errorContainer
            is AniListBadgeState.NeedsCheck -> MaterialTheme.colorScheme.tertiaryContainer
            else -> MaterialTheme.colorScheme.secondaryContainer
        },
        border = if (state is AniListBadgeState.Unmapped) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
        modifier = modifier
            .pressScale(interaction)
            .hikariGlow(RoundedCornerShape(50), active = attention, pulse = attention, radius = 10.dp),
    ) {
        AnimatedContent(targetState = state, transitionSpec = { fadeIn().togetherWith(fadeOut()) }, label = "anilistBadge") { s ->
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("AL", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                when (s) {
                    AniListBadgeState.Loading -> {
                        LoadingIndicator(Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.anilist_badge_loading), style = MaterialTheme.typography.labelMedium)
                    }
                    AniListBadgeState.Reconnect -> {
                        Icon(Icons.Rounded.SyncProblem, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.anilist_reconnect), style = MaterialTheme.typography.labelMedium)
                    }
                    AniListBadgeState.Unmapped -> {
                        Icon(Icons.Rounded.Link, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.anilist_badge_none), style = MaterialTheme.typography.labelMedium)
                    }
                    is AniListBadgeState.NeedsCheck -> Text(stringResource(R.string.anilist_badge_check), style = MaterialTheme.typography.labelMedium)
                    is AniListBadgeState.Mapped -> MappedLabel(s.media)
                    AniListBadgeState.Hidden, AniListBadgeState.Connect -> Unit
                }
            }
        }
    }
}

@Composable
private fun MappedLabel(media: AniListMedia) {
    media.meanScore?.let { score ->
        Icon(Icons.Rounded.Star, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(2.dp))
        Text("$score", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(8.dp))
    }
    val entry = media.entry
    val text = if (entry?.status == null) {
        stringResource(R.string.anilist_badge_not_listed)
    } else {
        stringResource(statusLabel(entry.status!!)) + " · " + entry.progress + "/" + (media.episodes?.toString() ?: "?")
    }
    Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

fun statusLabel(status: AniListStatus): Int = when (status) {
    AniListStatus.CURRENT -> R.string.anilist_status_current
    AniListStatus.PLANNING -> R.string.anilist_status_planning
    AniListStatus.COMPLETED -> R.string.anilist_status_completed
    AniListStatus.DROPPED -> R.string.anilist_status_dropped
    AniListStatus.PAUSED -> R.string.anilist_status_paused
    AniListStatus.REPEATING -> R.string.anilist_status_repeating
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AniListMappingSheet(
    state: MappingSheetState,
    onSearch: (String?) -> Unit,
    onChoose: (AniListMedia?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by rememberSaveable { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Text(
                stringResource(R.string.anilist_mapping_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Text(
                stringResource(R.string.anilist_mapping_for, state.seasonTitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.anilist_mapping_search)) },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch(query) }),
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Box(Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 460.dp)) {
                when (val c = state.candidates) {
                    CandidateList.Loading -> LoadingIndicator(Modifier.align(Alignment.Center).size(48.dp))
                    CandidateList.Failed -> Text(
                        stringResource(R.string.anilist_mapping_failed),
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    is CandidateList.Loaded -> if (c.items.isEmpty()) {
                        Text(stringResource(R.string.anilist_mapping_empty), modifier = Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        LazyColumn(contentPadding = PaddingValues(vertical = 4.dp)) {
                            items(c.items, key = { it.media.id }) { candidate ->
                                CandidateRow(candidate, current = candidate.media.id == state.currentMediaId, onClick = { onChoose(candidate.media) })
                            }
                        }
                    }
                }
            }
            OutlinedButton(
                onClick = { onChoose(null) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            ) { Text(stringResource(R.string.anilist_mapping_none)) }
        }
    }
}

@Composable
private fun CandidateRow(candidate: MatchCandidate, current: Boolean, onClick: () -> Unit) {
    val m = candidate.media
    val interaction = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        interactionSource = interaction,
        shape = RoundedCornerShape(20.dp),
        color = if (current) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .staggeredEntrance(0)
            .pressScale(interaction, extraFocus = false),
    ) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(52.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp))) {
                ArtworkImage(m.coverUrl, null, Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(m.displayTitle, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(
                        m.year?.toString(),
                        m.format,
                        m.episodes?.let { androidx.compose.ui.res.pluralStringResource(R.plurals.anilist_episodes_n, it, it) },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 2.dp)) {
                    if (current) Tag(stringResource(R.string.anilist_mapping_current))
                    if (candidate.linkMatch) Tag(stringResource(R.string.anilist_mapping_link))
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(R.string.anilist_confidence, (candidate.confidence * 100).toInt().coerceIn(0, 100)),
                style = MaterialTheme.typography.labelLarge,
                color = if (candidate.confidence >= 0.85) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun Tag(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.tertiaryContainer)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}
