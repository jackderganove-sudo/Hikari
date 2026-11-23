package dev.emil.hikari.ui.home

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.emil.hikari.R
import dev.emil.hikari.core.model.FailureKind
import dev.emil.hikari.core.model.HomeFeed
import dev.emil.hikari.core.model.HomeSection
import dev.emil.hikari.ui.components.ErrorInfo
import dev.emil.hikari.ui.components.SectionError
import dev.emil.hikari.core.model.SeriesSummary
import dev.emil.hikari.ui.components.ArtworkImage
import dev.emil.hikari.ui.components.ContinueCard
import dev.emil.hikari.ui.components.DemoBadge
import dev.emil.hikari.ui.components.PosterCard
import dev.emil.hikari.ui.components.SectionHeader
import dev.emil.hikari.ui.components.Skeleton
import dev.emil.hikari.ui.components.StaleBanner
import dev.emil.hikari.ui.components.StateContainer
import dev.emil.hikari.ui.components.hikariGlow
import dev.emil.hikari.ui.components.pressScale
import dev.emil.hikari.ui.components.sharedArtwork
import dev.emil.hikari.ui.components.staggeredEntrance
import dev.emil.hikari.ui.nav.DetailRoute
import dev.emil.hikari.ui.theme.LocalHikariMotion
import kotlin.math.absoluteValue
import kotlinx.coroutines.delay
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun HomeScreen(isDemo: Boolean, onOpenSeries: (DetailRoute) -> Unit, vm: HomeViewModel = koinViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    StateContainer(
        state = state,
        onRetry = vm::refresh,
        emptyText = stringResource(R.string.home_empty),
        loading = { HomeSkeleton() },
    ) { content ->
        val pullState = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = content.refreshing,
            onRefresh = vm::refresh,
            state = pullState,
            indicator = {
                PullToRefreshDefaults.LoadingIndicator(
                    state = pullState,
                    isRefreshing = content.refreshing,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 48.dp),
                )
            },
        ) {
            HomeContent(content.value, isDemo, content.staleError, vm::refresh, onOpenSeries)
        }
    }
}

@Composable
private fun HomeContent(
    feed: HomeFeed,
    isDemo: Boolean,
    staleError: dev.emil.hikari.ui.components.ErrorInfo?,
    onRetry: () -> Unit,
    onOpenSeries: (DetailRoute) -> Unit,
) {
    val listState = rememberLazyListState()
    val scrolledPastHero by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 900 }
    }
    val scrimAlpha by animateFloatAsState(if (scrolledPastHero) 0.92f else 0f, LocalHikariMotion.current.effects(), label = "scrim")
    Box(Modifier.fillMaxSize()) {
    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.fillMaxSize()) {
        if (feed.hero.isNotEmpty()) {
            item(key = "hero") {
                Box {
                    HeroCarousel(feed.hero, onOpenSeries)
                    if (isDemo) {
                        DemoBadge(Modifier.align(Alignment.TopEnd).padding(top = 48.dp, end = 16.dp))
                    }
                }
            }
        } else {
            item { Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars)) }
        }
        item(key = "stale") { StaleBanner(staleError, onRetry) }

        val continueFailure = feed.failureOf(HomeSection.ContinueWatching)?.takeIf { it != FailureKind.Forbidden }
        if (feed.continueWatching.isNotEmpty() || continueFailure != null) {
            item(key = "continue-h") { SectionHeader(stringResource(R.string.home_continue), Modifier.staggeredEntrance(1)) }
        }
        if (feed.continueWatching.isNotEmpty()) {
            item(key = "continue") {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(feed.continueWatching, key = { it.episode.id }) { item ->
                        ContinueCard(
                            item,
                            onClick = {
                                onOpenSeries(
                                    DetailRoute(
                                        item.episode.seriesId,
                                        item.episode.seriesTitle,
                                        item.seriesPoster.best(480),
                                        seasonId = item.episode.seasonId.ifBlank { null },
                                    ),
                                )
                            },
                            modifier = Modifier.staggeredEntrance(2),
                        )
                    }
                }
            }
        }
        continueFailure?.let { kind ->
            item(key = "continue-error") { SectionError(ErrorInfo.from(kind), onRetry, Modifier.padding(top = 8.dp)) }
        }
        seriesRow("watchlist", R.string.home_watchlist, feed.watchlist, feed.failureOf(HomeSection.Watchlist), onRetry, onOpenSeries)
        seriesRow("popular", R.string.home_popular, feed.popular, feed.failureOf(HomeSection.Popular), onRetry, onOpenSeries)
    }
    // keeps the status bar readable once content scrolls under it
    Box(
        Modifier
            .fillMaxWidth()
            .windowInsetsTopHeight(WindowInsets.statusBars)
            .graphicsLayer { alpha = scrimAlpha }
            .background(MaterialTheme.colorScheme.background),
    )
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.seriesRow(
    key: String,
    title: Int,
    series: List<SeriesSummary>,
    failure: FailureKind?,
    onRetry: () -> Unit,
    onOpenSeries: (DetailRoute) -> Unit,
) {
    val shownFailure = failure?.takeIf { it != FailureKind.Forbidden }
    if (series.isEmpty() && shownFailure == null) return
    item(key = "$key-h") { SectionHeader(stringResource(title), Modifier.staggeredEntrance(3)) }
    shownFailure?.let { kind -> item(key = "$key-error") { SectionError(ErrorInfo.from(kind), onRetry, Modifier.padding(bottom = 8.dp)) } }
    if (series.isEmpty()) return
    item(key = key) {
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(series, key = { it.id }) { s ->
                val sharedKey = "cover-$key-${s.id}"
                PosterCard(
                    s,
                    sharedKey = sharedKey,
                    onClick = { onOpenSeries(s.toRoute(sharedKey)) },
                    modifier = Modifier.staggeredEntrance(4),
                )
            }
        }
    }
}

fun SeriesSummary.toRoute(sharedKey: String?) =
    DetailRoute(id, title, posterTall.best(600), posterWide.best(1280), sharedKey)

@Composable
private fun HeroCarousel(items: List<SeriesSummary>, onOpenSeries: (DetailRoute) -> Unit) {
    val motion = LocalHikariMotion.current
    val pager = rememberPagerState { items.size }
    val dragging by pager.interactionSource.collectIsDraggedAsState()

    // Gentle auto-advance; pauses while the user drags and is off in "Reduziert".
    LaunchedEffect(pager, dragging, motion.heroAutoAdvance) {
        if (!motion.heroAutoAdvance || dragging) return@LaunchedEffect
        while (true) {
            delay(6_500)
            if (!pager.isScrollInProgress) {
                pager.animateScrollToPage((pager.currentPage + 1) % items.size, animationSpec = motion.spatialSlow())
            }
        }
    }

    Column {
        HorizontalPager(
            state = pager,
            key = { items[it].id },
            modifier = Modifier.fillMaxWidth().aspectRatio(0.82f),
        ) { page ->
            HeroPage(items[page], pager, page, onOpenSeries)
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.Center,
        ) {
            repeat(items.size) { i ->
                val selected = pager.currentPage == i
                val width by animateFloatAsState(if (selected) 22f else 8f, motion.spatial(), label = "dot")
                Box(
                    Modifier
                        .padding(horizontal = 3.dp)
                        .height(8.dp)
                        .width(width.dp)
                        .clip(CircleShape)
                        .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
                        .hikariGlow(CircleShape, active = selected, radius = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun HeroPage(series: SeriesSummary, pager: PagerState, page: Int, onOpenSeries: (DetailRoute) -> Unit) {
    val motion = LocalHikariMotion.current
    // read inside graphicsLayer only, so scrolling doesn't recompose the page
    val offset = { pager.currentPage - page + pager.currentPageOffsetFraction }
    val sharedKey = "backdrop-hero-${series.id}"
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                if (!motion.isReduced) {
                    val f = offset().absoluteValue.coerceIn(0f, 1f)
                    val s = lerp(1f, 0.9f, f)
                    scaleX = s; scaleY = s
                    alpha = lerp(1f, 0.6f, f)
                }
            },
    ) {
        ArtworkImage(
            series.posterTall.best(900) ?: series.posterWide.best(1280),
            series.title,
            Modifier
                .fillMaxSize()
                .sharedArtwork(sharedKey)
                .graphicsLayer {
                    // parallax inside the page
                    if (!motion.isReduced) translationX = offset() * size.width * 0.25f
                },
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.35f),
                    0.25f to Color.Transparent,
                    0.55f to Color.Transparent,
                    1f to MaterialTheme.colorScheme.background,
                ),
            ),
        )
        Column(
            Modifier.align(Alignment.BottomStart).padding(horizontal = 24.dp, vertical = 8.dp),
        ) {
            Text(
                series.title,
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (series.description.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    series.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { onOpenSeries(series.toRoute(null).copy(sharedKey = sharedKey, posterUrl = series.posterTall.best(900))) },
                interactionSource = interaction,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .pressScale(interaction)
                    .hikariGlow(RoundedCornerShape(50), pulse = true),
            ) {
                Text(stringResource(R.string.home_details))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(ButtonDefaults.IconSize))
            }
        }
    }
}

@Composable
private fun HomeSkeleton() {
    Column(Modifier.fillMaxSize()) {
        Skeleton(Modifier.fillMaxWidth().aspectRatio(0.82f), RoundedCornerShape(0.dp))
        Spacer(Modifier.height(24.dp))
        Skeleton(Modifier.padding(horizontal = 20.dp).width(160.dp).height(24.dp))
        Spacer(Modifier.height(16.dp))
        Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(3) { Skeleton(Modifier.width(132.dp).aspectRatio(2f / 3f)) }
        }
    }
}
