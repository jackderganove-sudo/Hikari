package dev.emil.hikari.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material3.toShape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.emil.hikari.R
import dev.emil.hikari.ui.theme.LocalHikariMotion

/** Centered expressive loading indicator. */
@Composable
fun LoadingState(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        LoadingIndicator(Modifier.size(64.dp))
    }
}

@Composable
fun ErrorState(
    info: ErrorInfo,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
) {
    MessageState(
        icon = { Icon(info.icon, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onErrorContainer) },
        iconContainer = MaterialTheme.colorScheme.errorContainer,
        title = stringResource(info.title),
        body = stringResource(info.body),
        modifier = modifier,
        action = onRetry?.let { retry ->
            {
                Button(onClick = retry, shapes = ButtonDefaults.shapes()) {
                    Icon(Icons.Rounded.Refresh, null, Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(actionLabel ?: stringResource(R.string.state_retry))
                }
            }
        },
    )
}

@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    MessageState(
        icon = { Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer) },
        iconContainer = MaterialTheme.colorScheme.secondaryContainer,
        title = stringResource(R.string.state_empty_title),
        body = text,
        modifier = modifier,
        action = action,
    )
}

@Composable
private fun MessageState(
    icon: @Composable () -> Unit,
    iconContainer: Color,
    title: String,
    body: String,
    modifier: Modifier,
    action: (@Composable () -> Unit)?,
) {
    val motion = LocalHikariMotion.current
    val wobble = if (motion.isFull) {
        rememberInfiniteTransition(label = "wobble")
            .animateFloat(-4f, 4f, infiniteRepeatable(tween(1600), androidx.compose.animation.core.RepeatMode.Reverse), label = "w").value
    } else 0f
    Column(
        modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .staggeredEntrance(0)
                .graphicsLayer { rotationZ = wobble }
                .size(88.dp)
                .clip(MaterialShapesCookie)
                .background(iconContainer),
            contentAlignment = Alignment.Center,
        ) { icon() }
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, modifier = Modifier.staggeredEntrance(1))
        Spacer(Modifier.height(8.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.staggeredEntrance(2),
        )
        if (action != null) {
            Spacer(Modifier.height(20.dp))
            Box(Modifier.staggeredEntrance(3)) { action() }
        }
    }
}

/** Thin banner shown above content when cached data is displayed because the refresh failed. */
@Composable
fun StaleBanner(error: ErrorInfo?, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = error != null,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier,
    ) {
        Surface(
            onClick = onRetry,
            color = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(error?.icon ?: Icons.Rounded.CloudOff, null, Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    if (error?.isOffline == true) stringResource(R.string.home_offline_banner) else stringResource(error?.body ?: R.string.state_unknown_body),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Icon(Icons.Rounded.Refresh, stringResource(R.string.state_retry), Modifier.size(20.dp))
            }
        }
    }
}

/** Compact in-place error for a single section (the rest of the screen keeps working). */
@Composable
fun SectionError(info: ErrorInfo, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp).staggeredEntrance(0),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(info.icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.error)
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(info.body),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            androidx.compose.material3.TextButton(onClick = onRetry) { Text(stringResource(R.string.state_retry)) }
        }
    }
}

/** Generic switcher with an animated cross-fade between state kinds. */
@Composable
fun <T> StateContainer(
    state: UiState<T>,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    emptyText: String = "",
    loading: @Composable () -> Unit = { LoadingState() },
    content: @Composable (UiState.Content<T>) -> Unit,
) {
    val motion = LocalHikariMotion.current
    AnimatedContent(
        targetState = state,
        contentKey = { it::class },
        transitionSpec = {
            (fadeIn(motion.effects()) + scaleIn(motion.spatial(), initialScale = if (motion.isFull) 0.96f else 1f))
                .togetherWith(fadeOut(motion.effects()))
        },
        modifier = modifier,
        label = "state",
    ) { s ->
        when (s) {
            UiState.Loading -> loading()
            UiState.Empty -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { EmptyState(emptyText) }
            is UiState.Error -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ErrorState(s.info, onRetry) }
            is UiState.Content -> content(s)
        }
    }
}

/** Shimmering placeholder block. */
@Composable
fun Skeleton(modifier: Modifier, shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(16.dp)) {
    val motion = LocalHikariMotion.current
    val base = MaterialTheme.colorScheme.surfaceContainerHigh
    val highlight = MaterialTheme.colorScheme.surfaceContainerHighest
    val x = if (motion.isReduced) 0f else rememberInfiniteTransition(label = "shimmer")
        .animateFloat(-1f, 2f, infiniteRepeatable(tween(1400)), label = "x").value
    Box(
        modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    0f to base,
                    ((x - 0.3f).coerceIn(0f, 1f)) to base,
                    (x.coerceIn(0f, 1f)) to highlight,
                    ((x + 0.3f).coerceIn(0f, 1f)) to base,
                    1f to base,
                ),
            ),
    )
}

/** Rounded "cookie" silhouette from the expressive shape set. */
val MaterialShapesCookie: androidx.compose.ui.graphics.Shape
    @Composable get() = androidx.compose.material3.MaterialShapes.Cookie9Sided.toShape()
