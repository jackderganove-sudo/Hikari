package dev.emil.hikari.ui.detail

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import dev.emil.hikari.R
import dev.emil.hikari.core.data.repository.EpisodeList
import dev.emil.hikari.core.data.repository.SeriesPage
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.Season
import dev.emil.hikari.ui.components.ArtworkImage
import dev.emil.hikari.ui.components.CardShape
import dev.emil.hikari.ui.components.ErrorState
import dev.emil.hikari.ui.components.EmptyState
import dev.emil.hikari.ui.components.Skeleton
import dev.emil.hikari.ui.components.StaleBanner
import dev.emil.hikari.ui.components.UiState
import dev.emil.hikari.ui.components.hikariGlow
import dev.emil.hikari.ui.components.pressScale
import dev.emil.hikari.ui.components.sharedArtwork
import dev.emil.hikari.ui.components.staggeredEntrance
import dev.emil.hikari.ui.nav.DetailRoute
import dev.emil.hikari.ui.theme.CoverTheme
import dev.emil.hikari.ui.theme.LocalHikariMotion
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun DetailScreen(route: DetailRoute, onBack: () -> Unit, vm: DetailViewModel = koinViewModel()) {
    val seed by vm.coverSeed.collectAsStateWithLifecycle()
    CoverTheme(seed?.let { Color(it) }) {
        DetailContent(route, vm, onBack)
    }
}

@Composable
private fun DetailContent(route: DetailRoute, vm: DetailViewModel, onBack: () -> Unit) {
    val page by vm.page.collectAsStateWithLifecycle()
    val episodes by vm.episodes.collectAsStateWithLifecycle()
    val selectedSeason by vm.selectedSeason.collectAsStateWithLifecycle()
    val inWatchlist by vm.inWatchlist.collectAsStateWithLifecycle()
    val watchlistBusy by vm.watchlistBusy.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val watchlistFailed = stringResource(R.string.detail_watchlist_failed)
    val notConfigured = stringResource(R.string.anilist_not_configured)
    val context = androidx.compose.ui.platform.LocalContext.current

    LaunchedEffect(Unit) {
        vm.eventFlow.collect { e ->
            when (e) {
                DetailEvent.WatchlistFailed -> {
                    snackbar.currentSnackbarData?.dismiss()
                    snackbar.showSnackbar(watchlistFailed)
                }
                is DetailEvent.Play -> dev.emil.hikari.ui.player.PlayerActivity.start(context, e.episode, e.playhead, e.coverSeed)
            }
        }
    }

    val mappingSheet by vm.aniList.sheet.collectAsStateWithLifecycle()
    mappingSheet?.let { sheet ->
        dev.emil.hikari.ui.anilist.AniListMappingSheet(sheet, vm.aniList::search, vm.aniList::choose, vm.aniList::dismissSheet)
    }

    val loaded = (page as? UiState.Content)?.value
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar, Modifier.navigationBarsPadding()) },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0),
    ) { padding ->
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        val scrolled by remember { androidx.compose.runtime.derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 500 } }
        val scrimAlpha by androidx.compose.animation.core.animateFloatAsState(if (scrolled) 0.94f else 0f, LocalHikariMotion.current.effects(), label = "scrim")
        Box(Modifier.fillMaxSize().padding(padding)) {
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 32.dp)) {
                item(key = "header") {
                    Header(
                        route = route,
                        page = loaded,
                        inWatchlist = inWatchlist,
                        watchlistBusy = watchlistBusy,
                        watchlistEnabled = loaded != null,
                        onToggleWatchlist = vm::toggleWatchlist,
                        onCover = vm::onCoverBitmap,
                        aniListBadge = {
                            val badge by vm.aniList.badge.collectAsStateWithLifecycle()
                            val scope = androidx.compose.runtime.rememberCoroutineScope()
                            dev.emil.hikari.ui.anilist.AniListBadge(
                                badge,
                                onClick = {
                                    if (badge == dev.emil.hikari.ui.anilist.AniListBadgeState.Reconnect || badge == dev.emil.hikari.ui.anilist.AniListBadgeState.Connect) {
                                        scope.launch {
                                            val url = vm.aniListLoginUrl()
                                            if (url == null) snackbar.showSnackbar(notConfigured)
                                            else dev.emil.hikari.ui.anilist.openAniListLogin(context, url)
                                        }
                                    } else {
                                        vm.aniList.openSheet()
                                    }
                                },
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        },
                    )
                }
                when (val p = page) {
                    UiState.Loading -> item { DetailSkeleton() }
                    is UiState.Error -> item { ErrorState(p.info, vm::retry) }
                    UiState.Empty -> Unit
                    is UiState.Content -> {
                        item(key = "stale") { StaleBanner(p.staleError, vm::retry) }
                        item(key = "synopsis") { Synopsis(p.value) }
                        if (p.value.seasons.size > 1) {
                            item(key = "seasons") { SeasonSelector(p.value.seasons, selectedSeason, vm::selectSeason) }
                        }
                        episodeItems(episodes, vm::retryEpisodes, vm::onEpisodeClick)
                    }
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .androidxStatusScrim(scrimAlpha, MaterialTheme.colorScheme.background),
            )
            FilledIconButton(
                onClick = onBack,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                modifier = Modifier.statusBarsPadding().padding(12.dp),
            ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
        }
    }
}

@Composable
private fun Header(
    route: DetailRoute,
    page: SeriesPage?,
    inWatchlist: Boolean,
    watchlistBusy: Boolean,
    watchlistEnabled: Boolean,
    onToggleWatchlist: () -> Unit,
    onCover: (android.graphics.Bitmap) -> Unit,
    aniListBadge: @Composable () -> Unit = {},
) {
    val summary = page?.detail?.summary
    val title = summary?.title ?: route.title
    val backdrop = summary?.posterWide?.best(1280) ?: route.backdropUrl ?: route.posterUrl
    val poster = summary?.posterTall?.best(600) ?: route.posterUrl
    val backdropKey = route.sharedKey?.takeIf { it.startsWith("backdrop") }
    val posterKey = route.sharedKey?.takeIf { it.startsWith("cover") }
    val context = LocalContext.current

    Box(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 11f).sharedArtwork(backdropKey, renderInOverlay = false)) {
            ArtworkImage(backdrop, null, Modifier.fillMaxSize())
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.3f),
                        0.3f to Color.Transparent,
                        1f to MaterialTheme.colorScheme.background,
                    ),
                ),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 150.dp, start = 20.dp, end = 20.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Surface(
                shape = CardShape,
                shadowElevation = 8.dp,
                modifier = Modifier
                    .width(124.dp)
                    .aspectRatio(2f / 3f)
                    .hikariGlow(CardShape, radius = 24.dp)
                    .sharedArtwork(posterKey),
            ) {
                AsyncImage(
                    model = remember(poster) {
                        ImageRequest.Builder(context).data(poster).allowHardware(false).build()
                    },
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    onSuccess = { onCover(it.result.image.toBitmap()) },
                    modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh),
                )
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                summary?.let { s ->
                    val meta = listOfNotNull(
                        page.detail.launchYear?.toString(),
                        s.episodeCount?.let { androidx.compose.ui.res.pluralStringResource(R.plurals.detail_episodes_count, it, it) },
                        s.maturityRatings.firstOrNull()?.let { "FSK $it" },
                    ).joinToString(" · ")
                    if (meta.isNotEmpty()) {
                        Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(12.dp))
                WatchlistButton(inWatchlist, watchlistBusy, watchlistEnabled, onToggleWatchlist)
                aniListBadge()
            }
        }
    }
}

@Composable
private fun WatchlistButton(inWatchlist: Boolean, busy: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val motion = LocalHikariMotion.current
    val interaction = remember { MutableInteractionSource() }
    ToggleButton(
        checked = inWatchlist,
        onCheckedChange = { onClick() },
        enabled = enabled,
        interactionSource = interaction,
        modifier = Modifier
            .pressScale(interaction)
            .hikariGlow(RoundedCornerShape(50), active = inWatchlist),
    ) {
        AnimatedContent(
            targetState = inWatchlist to busy,
            transitionSpec = {
                (scaleIn(motion.spatial(), initialScale = 0.4f) + fadeIn(motion.effects()))
                    .togetherWith(scaleOut(motion.effects(), targetScale = 0.4f) + fadeOut(motion.effects()))
            },
            label = "watchlistIcon",
        ) { (checked, isBusy) ->
            if (isBusy) {
                LoadingIndicator(Modifier.size(ButtonDefaults.IconSize + 4.dp))
            } else {
                Icon(if (checked) Icons.Rounded.Check else Icons.Rounded.Add, null, Modifier.size(ButtonDefaults.IconSize))
            }
        }
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(stringResource(if (inWatchlist) R.string.detail_in_watchlist else R.string.detail_add_watchlist))
    }
}

@Composable
private fun Synopsis(page: SeriesPage) {
    val s = page.detail.summary
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (s.isSimulcast) Tag(stringResource(R.string.detail_simulcast))
            if (s.audioLocales.size > 1 || page.seasons.any { it.isDubbed }) Tag(stringResource(R.string.detail_dub))
            if (s.subtitleLocales.isNotEmpty()) Tag(stringResource(R.string.detail_sub))
        }
        if (s.description.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(
                s.description,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .animateContentSize(LocalHikariMotion.current.spatial())
                    .clickable { expanded = !expanded },
            )
            Text(
                stringResource(if (expanded) R.string.detail_less else R.string.detail_more),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 6.dp).clickable { expanded = !expanded },
            )
        }
    }
}

@Composable
private fun Tag(text: String) {
    AssistChip(onClick = {}, label = { Text(text) }, enabled = true)
}

@Composable
private fun SeasonSelector(seasons: List<Season>, selected: String?, onSelect: (String) -> Unit) {
    Column {
        Text(
            stringResource(R.string.detail_seasons),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(selected) {
            val index = seasons.indexOfFirst { it.id == selected }
            if (index > 0) rowState.animateScrollToItem(index)
        }
        LazyRow(state = rowState, contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(seasons, key = { it.id }) { season ->
                val checked = season.id == selected
                ToggleButton(
                    checked = checked,
                    onCheckedChange = { onSelect(season.id) },
                    modifier = Modifier.hikariGlow(RoundedCornerShape(50), active = checked, radius = 12.dp),
                ) {
                    Text(stringResource(R.string.detail_season_n, season.displayNumber.ifBlank { season.seasonNumber.toString() }))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.episodeItems(
    state: UiState<EpisodeList>,
    onRetry: () -> Unit,
    onClick: (Episode) -> Unit,
) {
    when (state) {
        UiState.Loading -> items(4, key = { "ep-skeleton-$it" }) { EpisodeSkeleton() }
        UiState.Empty -> item(key = "ep-empty") { EmptyState(stringResource(R.string.detail_no_episodes)) }
        is UiState.Error -> item(key = "ep-error") { ErrorState(state.info, onRetry) }
        is UiState.Content -> {
            item(key = "ep-stale") { StaleBanner(state.staleError, onRetry) }
            itemsIndexed(state.value.episodes, key = { _, e -> e.id }) { i, episode ->
                EpisodeRow(
                    episode,
                    progress = state.value.progressOf(episode),
                    watched = state.value.playheads[episode.id]?.fullyWatched == true,
                    onClick = { onClick(episode) },
                    modifier = Modifier.animateItem().staggeredEntrance(i),
                )
            }
        }
    }
}

@Composable
private fun EpisodeRow(episode: Episode, progress: Float, watched: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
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
                    Modifier.align(Alignment.Center).size(36.dp).clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.PlayArrow, null, tint = Color.White) }
                if (progress > 0f) {
                    LinearProgressIndicator(
                        progress = { progress },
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.detail_episode_n, episode.episodeNumber.ifBlank { "–" }),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                    if (watched) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Rounded.CheckCircle, stringResource(R.string.detail_watched), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }
                Text(episode.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(
                    listOfNotNull(
                        (episode.durationMs / 60_000).toInt().takeIf { it > 0 }?.let { stringResource(R.string.detail_minutes, it) },
                        if (episode.isPremiumOnly) stringResource(R.string.detail_premium) else null,
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DetailSkeleton() {
    Column(Modifier.padding(20.dp)) {
        Skeleton(Modifier.fillMaxWidth().height(18.dp))
        Spacer(Modifier.height(8.dp))
        Skeleton(Modifier.fillMaxWidth(0.8f).height(18.dp))
        Spacer(Modifier.height(24.dp))
        repeat(3) { EpisodeSkeleton(); Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun EpisodeSkeleton() {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth()) {
        Skeleton(Modifier.width(144.dp).aspectRatio(16f / 9f))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Skeleton(Modifier.width(60.dp).height(14.dp))
            Spacer(Modifier.height(8.dp))
            Skeleton(Modifier.fillMaxWidth().height(16.dp))
        }
    }
}

/** Status bar + back-button band that fades in once content scrolls under it. */
@Composable
private fun Modifier.androidxStatusScrim(alpha: Float, color: Color): Modifier = this
    .windowInsetsTopHeight(androidx.compose.foundation.layout.WindowInsets.statusBars.add(androidx.compose.foundation.layout.WindowInsets(top = 64.dp)))
    .graphicsLayer { this.alpha = alpha }
    .background(Brush.verticalGradient(0.6f to color, 1f to color.copy(alpha = 0f)))
