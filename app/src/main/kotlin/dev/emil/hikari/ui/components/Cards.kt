package dev.emil.hikari.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import dev.emil.hikari.R
import dev.emil.hikari.core.model.ContinueItem
import dev.emil.hikari.core.model.SeriesSummary

val CardShape = RoundedCornerShape(20.dp)

/** Image with a shimmering placeholder and a soft fallback on error. */
@Composable
fun ArtworkImage(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    var state by remember(url) { mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty) }
    Box(modifier) {
        if (state !is AsyncImagePainter.State.Success) {
            if (state is AsyncImagePainter.State.Error || url == null) {
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.linearGradient(listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.tertiaryContainer)),
                    ),
                )
            } else {
                Skeleton(Modifier.fillMaxSize(), RoundedCornerShape(0.dp))
            }
        }
        if (url != null) {
            AsyncImage(
                model = url,
                contentDescription = contentDescription,
                contentScale = contentScale,
                onState = { state = it },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Portrait series card (2:3). [sharedKey] links it to the detail header. */
@Composable
fun PosterCard(
    series: SeriesSummary,
    sharedKey: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp? = 132.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    Column(modifier.then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth()).pressScale(interaction)) {
        Surface(
            onClick = onClick,
            shape = CardShape,
            interactionSource = interaction,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .sharedArtwork(sharedKey),
        ) {
            ArtworkImage(series.posterTall.best(360), series.title, Modifier.fillMaxSize())
        }
        Spacer(Modifier.height(8.dp))
        Text(
            series.title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

/** Landscape continue-watching card with progress and remaining time. */
@Composable
fun ContinueCard(item: ContinueItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val minutesLeft = ((item.remainingSeconds + 59) / 60).toInt()
    Surface(
        onClick = onClick,
        shape = CardShape,
        interactionSource = interaction,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.width(264.dp).pressScale(interaction),
    ) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                ArtworkImage(item.episode.thumbnail.best(480) ?: item.seriesPoster.best(480), item.episode.title, Modifier.fillMaxSize())
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.7f)),
                    ),
                )
                Text(
                    if (item.isNextEpisode) stringResource(R.string.home_next_episode) else stringResource(R.string.remaining_minutes, minutesLeft),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                )
            }
            LinearProgressIndicator(
                progress = { if (item.isNextEpisode) 0f else item.progress },
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp).height(5.dp),
            )
            Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
                Text(
                    item.episode.seriesTitle,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(
                        item.episode.episodeNumber.takeIf { it.isNotBlank() }?.let { stringResource(R.string.detail_episode_n, it) },
                        item.episode.title,
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .width(6.dp)
                .height(22.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.primary)
                .hikariGlow(RoundedCornerShape(3.dp), radius = 8.dp),
        )
        Text(title, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
fun DemoBadge(modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.tertiary,
        contentColor = MaterialTheme.colorScheme.onTertiary,
        shape = RoundedCornerShape(50),
        modifier = modifier.hikariGlow(RoundedCornerShape(50), color = MaterialTheme.colorScheme.tertiary, radius = 10.dp),
    ) {
        Text(
            stringResource(R.string.demo_badge).uppercase(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}
