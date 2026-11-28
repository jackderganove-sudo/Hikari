package dev.emil.hikari.ui.library

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.zIndex
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.emil.hikari.R
import dev.emil.hikari.core.data.library.LibraryHistoryEntry
import dev.emil.hikari.core.data.library.LibraryWatchlistItem
import dev.emil.hikari.core.data.library.WatchedSeries
import dev.emil.hikari.core.model.Playhead
import dev.emil.hikari.ui.components.ArtworkImage
import dev.emil.hikari.ui.components.CardShape
import dev.emil.hikari.ui.components.EmptyState
import dev.emil.hikari.ui.components.ErrorInfo
import dev.emil.hikari.ui.components.ErrorState
import dev.emil.hikari.ui.components.MaterialShapesCookie
import dev.emil.hikari.ui.components.Skeleton
import dev.emil.hikari.ui.components.StaleBanner
import dev.emil.hikari.ui.components.UiState
import dev.emil.hikari.ui.components.hikariGlow
import dev.emil.hikari.ui.components.pressScale
import dev.emil.hikari.ui.components.sharedArtwork
import dev.emil.hikari.ui.components.staggeredEntrance
import dev.emil.hikari.ui.nav.DetailRoute
import dev.emil.hikari.ui.nav.LocalSnackbar
import dev.emil.hikari.ui.player.PlayerActivity
import dev.emil.hikari.ui.theme.LocalHikariMotion
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.compose.viewmodel.koinViewModel

private const val UNDO_WINDOW_MS = 5_000L

@Composable
fun LibraryScreen(onOpenSeries: (DetailRoute) -> Unit, vm: LibraryViewModel = koinViewModel()) {
    val tab by vm.tab.collectAsStateWithLifecycle()
    val motion = LocalHikariMotion.current
    val snackbar = LocalSnackbar.current
    val removeFailed = stringResource(R.string.library_remove_failed)
    LaunchedEffect(Unit) { vm.removalErrors.collect { snackbar.showSnackbar(removeFailed) } }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onResume() }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Text(
            stringResource(R.string.library_title),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 12.dp),
        )
        TabToggle(tab, vm::selectTab)
        AnimatedContent(
            targetState = tab,
            transitionSpec = { fadeIn(motion.effects()).togetherWith(fadeOut(motion.effects())) },
            label = "libraryTab",
            modifier = Modifier.weight(1f),
        ) { t ->
            when (t) {
                LibraryTab.Watchlist -> WatchlistTab(vm, onOpenSeries)
                LibraryTab.History -> HistoryTab(vm)
                LibraryTab.Watched -> WatchedTab(vm, onOpenSeries)
            }
        }
    }
}

@Composable
private fun TabToggle(selected: LibraryTab, onSelect: (LibraryTab) -> Unit) {
    val options = listOf(
        LibraryTab.Watchlist to R.string.library_tab_watchlist,
        LibraryTab.History to R.string.library_tab_history,
        LibraryTab.Watched to R.string.library_tab_watched,
    )
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { i, (value, label) ->
            val checked = value == selected
            ToggleButton(
                checked = checked,
                onCheckedChange = { onSelect(value) },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                modifier = Modifier
                    .weight(1f)
                    .hikariGlow(RoundedCornerShape(50), active = checked, radius = 10.dp)
                    .semantics { role = Role.Tab },
            ) { Text(stringResource(label), maxLines = 1) }
        }
    }
}

/** Pull-to-refresh + state switch shared by the three tabs. */
@Composable
private fun <T> RefreshableList(
    state: UiState<T>,
    emptyText: String,
    onRefresh: () -> Unit,
    content: @Composable (T, ErrorInfo?) -> Unit,
) {
    val pull = rememberPullToRefreshState()
    val refreshing = (state as? UiState.Content)?.refreshing == true
    // the big indicator only answers a pull; background refreshes (cache shown, network
    // loading) get a thin bar instead of a spinner on top of the first card
    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(refreshing) { if (!refreshing) pulled = false }
    PullToRefreshBox(
        isRefreshing = refreshing && pulled,
        onRefresh = { pulled = true; onRefresh() },
        state = pull,
        indicator = {
            PullToRefreshDefaults.LoadingIndicator(state = pull, isRefreshing = refreshing && pulled, modifier = Modifier.align(Alignment.TopCenter))
        },
        modifier = Modifier.fillMaxSize(),
    ) {
        androidx.compose.animation.AnimatedVisibility(
            refreshing && !pulled,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).zIndex(1f),
        ) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(3.dp), strokeCap = StrokeCap.Round, gapSize = 0.dp)
        }
        when (state) {
            UiState.Loading -> ListSkeleton()
            UiState.Empty -> LazyColumn(Modifier.fillMaxSize()) { item { EmptyState(emptyText, Modifier.padding(top = 48.dp)) } }
            is UiState.Error -> LazyColumn(Modifier.fillMaxSize()) { item { ErrorState(state.info, onRefresh, Modifier.padding(top = 48.dp)) } }
            is UiState.Content -> content(state.value, state.staleError)
        }
    }
}

// ---- watchlist ----

@Composable
private fun WatchlistTab(vm: LibraryViewModel, onOpenSeries: (DetailRoute) -> Unit) {
    val state by vm.watchlist.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val undoLabel = stringResource(R.string.library_undo)
    val res = androidx.compose.ui.platform.LocalResources.current
    RefreshableList(state, stringResource(R.string.library_empty_watchlist), vm::refresh) { items, stale ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
            item(key = "stale") { StaleBanner(stale, vm::refresh) }
            itemsIndexed(items, key = { _, it -> it.series.id }) { i, item ->
                SwipeToRemove(
                    onRemove = {
                        // ignored if the box reports the same dismissal twice
                        if (vm.remove(item)) scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            val text = res.getString(R.string.library_removed, item.series.title)
                            // the snackbar lives exactly as long as the undo window
                            val result = withTimeoutOrNull(UNDO_WINDOW_MS) {
                                snackbar.showSnackbar(text, actionLabel = undoLabel, duration = SnackbarDuration.Indefinite)
                            }
                            if (result == SnackbarResult.ActionPerformed) vm.undo(item)
                        }
                    },
                    modifier = Modifier.animateItem(),
                ) {
                    WatchlistRow(item, Modifier.staggeredEntrance(i)) {
                        val key = "cover-library-${item.series.id}"
                        onOpenSeries(
                            DetailRoute(
                                item.series.id, item.series.title, item.series.posterTall.best(600), item.series.posterWide.best(1280), key,
                                seasonId = item.nextEpisode?.seasonId?.ifBlank { null },
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SwipeToRemove(onRemove: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = rememberSwipeToDismissBoxState()
    SwipeToDismissBox(
        state = state,
        modifier = modifier,
        onDismiss = { onRemove() },
        backgroundContent = {
            // Only while the user actually drags: otherwise the red layer shows through the
            // cards during their fade-in and through semi-transparent content.
            val swiping = state.dismissDirection != SwipeToDismissBoxValue.Settled
            val progress = if (swiping) state.progress else 0f
            val scale by animateFloatAsState(if (progress > 0.4f) 1.15f else 0.8f, LocalHikariMotion.current.spatial(), label = "trash")
            val alpha by animateFloatAsState(if (swiping) (progress * 3f).coerceIn(0f, 1f) else 0f, LocalHikariMotion.current.effects(), label = "swipeBg")
            if (alpha <= 0.01f) return@SwipeToDismissBox
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { this.alpha = alpha }
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = 24.dp),
                contentAlignment = if (state.dismissDirection == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Icon(
                    Icons.Rounded.DeleteOutline,
                    stringResource(R.string.library_remove_hint),
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.graphicsLayer { scaleX = scale; scaleY = scale },
                )
            }
        },
    ) { content() }
}

@Composable
private fun WatchlistRow(item: LibraryWatchlistItem, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val next = item.nextEpisode
    val progress = next?.durationMs?.takeIf { it > 0 }?.let { (item.positionMs.toFloat() / it).coerceIn(0f, 1f) } ?: 0f
    Surface(
        onClick = onClick,
        interactionSource = interaction,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().pressScale(interaction, extraFocus = false),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = CardShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.width(72.dp).aspectRatio(2f / 3f).sharedArtwork("cover-library-${item.series.id}"),
            ) { ArtworkImage(item.series.posterTall.best(240), null, Modifier.fillMaxSize()) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(item.series.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (next != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.library_next, episodeLabel(next.episodeNumber, next.title)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (progress > 0f) {
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        strokeCap = StrokeCap.Round,
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                        modifier = Modifier.fillMaxWidth().height(4.dp),
                    )
                }
            }
        }
    }
}

// ---- history ----

@Composable
private fun HistoryTab(vm: LibraryViewModel) {
    val pinRequired by vm.pinRequired.collectAsStateWithLifecycle()
    if (pinRequired) {
        PinHint(vm::enterPin)
        return
    }
    val state by vm.history.collectAsStateWithLifecycle()
    val context = LocalContext.current
    RefreshableList(state, stringResource(R.string.library_empty_history), vm::refresh) { entries, stale ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
            item(key = "stale") { StaleBanner(stale, vm::refresh) }
            itemsIndexed(entries, key = { _, e -> e.episode.id }) { i, entry ->
                HistoryRow(entry, Modifier.animateItem().staggeredEntrance(i)) {
                    val playhead = Playhead(entry.episode.id, entry.positionMs / 1000, entry.watched)
                    PlayerActivity.start(context, entry.episode, playhead, null)
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(entry: LibraryHistoryEntry, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val episode = entry.episode
    Surface(
        onClick = onClick,
        interactionSource = interaction,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().pressScale(interaction, extraFocus = false),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(144.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp))) {
                ArtworkImage(episode.thumbnail.best(320), null, Modifier.fillMaxSize())
                Box(
                    Modifier.align(Alignment.Center).size(36.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.PlayArrow, null, tint = Color.White) }
                if (entry.progress > 0f && !entry.watched) {
                    LinearProgressIndicator(
                        progress = { entry.progress },
                        strokeCap = StrokeCap.Round,
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                        trackColor = Color.Black.copy(alpha = 0.4f),
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(6.dp).height(4.dp),
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(episode.seriesTitle, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        episodeLabel(episode.episodeNumber, episode.title),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (entry.watched) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Rounded.CheckCircle, stringResource(R.string.detail_watched), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    listOfNotNull(
                        relativeTime(entry.playedAtMs),
                        if (entry.fromLocal) stringResource(R.string.library_local_progress) else null,
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PinHint(onEnterPin: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.staggeredEntrance(0).size(88.dp).clip(MaterialShapesCookie).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Lock, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer) }
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.state_pin_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.staggeredEntrance(1))
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.state_pin_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.staggeredEntrance(2),
        )
        Spacer(Modifier.height(20.dp))
        val interaction = remember { MutableInteractionSource() }
        Button(
            onClick = onEnterPin,
            interactionSource = interaction,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.staggeredEntrance(3).pressScale(interaction).hikariGlow(RoundedCornerShape(50), pulse = true),
        ) { Text(stringResource(R.string.library_enter_pin)) }
    }
}

// ---- watched series ----

@Composable
private fun WatchedTab(vm: LibraryViewModel, onOpenSeries: (DetailRoute) -> Unit) {
    val pinRequired by vm.pinRequired.collectAsStateWithLifecycle()
    if (pinRequired) {
        PinHint(vm::enterPin)
        return
    }
    val state by vm.watched.collectAsStateWithLifecycle()
    RefreshableList(state, stringResource(R.string.library_empty_watched), vm::refresh) { series, stale ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
            item(key = "stale") { StaleBanner(stale, vm::refresh) }
            itemsIndexed(series, key = { _, s -> s.seriesId }) { i, s ->
                WatchedRow(s, Modifier.animateItem().staggeredEntrance(i)) {
                    onOpenSeries(DetailRoute(s.seriesId, s.title, null, s.artwork.best(1280), null, seasonId = s.latest.episode.seasonId.ifBlank { null }))
                }
            }
        }
    }
}

@Composable
private fun WatchedRow(series: WatchedSeries, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        interactionSource = interaction,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().pressScale(interaction, extraFocus = false),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(120.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp))) {
                ArtworkImage(series.artwork.best(320), null, Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(series.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text(
                    watchedSummary(series),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Normal,
                )
            }
        }
    }
}

// ---- helpers ----

/** "4 von 12 Folgen gesehen · 1 angefangen · Gestern" */
@Composable
private fun watchedSummary(series: WatchedSeries): String {
    val total = series.totalEpisodes?.takeIf { it >= series.episodesWatched }
    val seen = when {
        series.episodesWatched == 0 -> null
        total != null -> pluralStringResource(R.plurals.library_episodes_of, total, series.episodesWatched, total)
        else -> pluralStringResource(R.plurals.library_episodes_watched, series.episodesWatched, series.episodesWatched)
    }
    val started = series.episodesStarted.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.library_episodes_started, it, it) }
    return listOfNotNull(seen, started, relativeTime(series.lastPlayedMs).takeIf { it.isNotEmpty() }).joinToString(" · ")
}

@Composable
private fun episodeLabel(number: String, title: String): String =
    listOfNotNull(number.takeIf { it.isNotBlank() }?.let { stringResource(R.string.detail_episode_n, it) }, title.takeIf { it.isNotBlank() })
        .joinToString(" · ")

private fun relativeTime(ms: Long): String =
    if (ms <= 0) "" else DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

@Composable
private fun ListSkeleton() {
    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
        repeat(5) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth()) {
                Skeleton(Modifier.width(120.dp).aspectRatio(16f / 9f))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Skeleton(Modifier.width(80.dp).height(14.dp))
                    Spacer(Modifier.height(8.dp))
                    Skeleton(Modifier.fillMaxWidth().height(16.dp))
                }
            }
        }
    }
}
