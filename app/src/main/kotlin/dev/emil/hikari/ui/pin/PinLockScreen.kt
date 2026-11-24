package dev.emil.hikari.ui.pin

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.rounded.Start
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.emil.hikari.R
import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.SessionState
import dev.emil.hikari.core.model.Profile
import dev.emil.hikari.ui.components.ArtworkImage
import dev.emil.hikari.ui.theme.LocalAppearance
import dev.emil.hikari.ui.theme.LocalHikariMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/** Crunchyroll profile PINs have 4 digits; the pad submits automatically at this length. */
private const val PIN_LENGTH = 4
private const val PIN_MAX = 8

data class PinUiState(
    val busy: Boolean = false,
    @param:StringRes val error: Int? = null,
    /** Increments on every failed attempt (shake + clear). */
    val errorTick: Int = 0,
)

class PinLockViewModel(private val session: SessionManager) : ViewModel() {
    private val _state = MutableStateFlow(PinUiState())
    val state = _state.asStateFlow()

    /** One attempt per call; [pin] is wiped by the session layer. */
    fun submit(profile: Profile, pin: CharArray) {
        if (_state.value.busy) {
            pin.fill('\u0000')
            return
        }
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                session.selectProfile(profile, pin)
                _state.update { it.copy(busy = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException.WrongProfilePin) {
                fail(R.string.pin_wrong)
            } catch (e: ApiException.ProfilePinRequired) {
                fail(R.string.pin_wrong)
            } catch (e: ApiException.RateLimited) {
                fail(R.string.pin_rate_limited)
            } catch (e: ApiException.Offline) {
                fail(R.string.pin_offline)
            } catch (e: ApiException.Timeout) {
                fail(R.string.pin_offline)
            } catch (e: ApiException.SessionExpired) {
                _state.update { it.copy(busy = false) } // session layer switches to the login screen
            } catch (e: Exception) {
                fail(R.string.state_unknown_body)
            }
        }
    }

    fun cancel() {
        viewModelScope.launch { session.cancelPin() }
    }

    fun logout() {
        viewModelScope.launch { session.logout() }
    }

    private fun fail(@StringRes message: Int) =
        _state.update { it.copy(busy = false, error = message, errorTick = it.errorTick + 1) }
}

/** PIN digits in a fixed array that is overwritten on every clear – never a String. */
@Stable
private class PinBuffer {
    private val digits = CharArray(PIN_MAX)
    var count by mutableIntStateOf(0)
        private set

    fun add(d: Char): Boolean {
        if (count >= PIN_MAX) return false
        digits[count] = d
        count++
        return true
    }

    fun backspace() {
        if (count > 0) {
            count--
            digits[count] = '\u0000'
        }
    }

    fun clear() {
        digits.fill('\u0000')
        count = 0
    }

    /** Copies the PIN out and clears the buffer. */
    fun take(): CharArray = digits.copyOf(count).also { clear() }
}

/**
 * Full-screen PIN lock in the style of the Pixel lock screen. Shown instead of the whole app
 * while [SessionState.PinRequired] is active, so no catalogue content is visible before the PIN.
 */
@Composable
fun PinLockScreen(lock: SessionState.PinRequired, vm: PinLockViewModel = koinViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val motion = LocalHikariMotion.current
    val haptics = LocalHapticFeedback.current
    val buffer = remember { PinBuffer() }
    val shake = remember { Animatable(0f) }
    val focus = remember { FocusRequester() }

    fun submitIfComplete(force: Boolean = false) {
        if (state.busy) return
        if (buffer.count == PIN_LENGTH || (force && buffer.count >= PIN_LENGTH)) {
            vm.submit(lock.profile, buffer.take())
        }
    }

    fun press(d: Char) {
        if (state.busy) return
        if (buffer.add(d)) haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
        submitIfComplete()
    }

    LaunchedEffect(state.errorTick) {
        if (state.errorTick > 0) {
            buffer.clear()
            haptics.performHapticFeedback(HapticFeedbackType.Reject)
            if (!motion.isReduced) shake.animateTo(0f, spring(dampingRatio = 0.25f, stiffness = 900f), initialVelocity = 2600f)
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    DisposableEffect(Unit) { onDispose { buffer.clear() } }
    BackHandler(enabled = lock.canCancel && !state.busy) { vm.cancel() }

    Box(
        Modifier
            .fillMaxSize()
            .pinBackground()
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val digit = digitFor(e.key)
                when {
                    digit != null -> { press(digit); true }
                    e.key == Key.Backspace || e.key == Key.Delete -> { buffer.backspace(); true }
                    e.key == Key.Enter || e.key == Key.NumPadEnter -> { submitIfComplete(force = true); true }
                    else -> false
                }
            },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            val gapH = 24.dp
            val gapV = 18.dp
            val keySize: Dp = min(
                min((min(maxWidth * 0.82f, 340.dp) - gapH * 2) / 3, 88.dp),
                (maxHeight * 0.52f - gapV * 3) / 4,
            )

            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.weight(0.7f))
                Header(lock.profile)
                Spacer(Modifier.weight(0.8f))

                // entered digits / progress / error
                Box(
                    Modifier
                        .height(40.dp)
                        .graphicsLayer { translationX = shake.value * 0.15f * density }
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = "${buffer.count} von $PIN_LENGTH"
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedContent(
                        targetState = state.busy,
                        transitionSpec = { fadeIn(motion.effects()).togetherWith(fadeOut(motion.effects())) },
                        label = "pinBusy",
                    ) { busy ->
                        if (busy) {
                            LoadingIndicator(Modifier.size(40.dp))
                        } else {
                            PinDots(buffer.count, isError = state.error != null && buffer.count == 0)
                        }
                    }
                }
                Box(Modifier.height(44.dp), contentAlignment = Alignment.Center) {
                    androidx.compose.animation.AnimatedVisibility(visible = state.error != null, enter = fadeIn(motion.effects()), exit = fadeOut(motion.effects())) {
                        Text(
                            state.error?.let { stringResource(it) }.orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 32.dp),
                        )
                    }
                }
                Spacer(Modifier.weight(0.6f))

                Keypad(
                    keySize = keySize,
                    gapH = gapH,
                    gapV = gapV,
                    enabled = !state.busy,
                    canSubmit = buffer.count >= PIN_LENGTH,
                    onDigit = ::press,
                    onBackspace = {
                        buffer.backspace()
                        haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                    },
                    onClear = {
                        buffer.clear()
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onSubmit = { submitIfComplete(force = true) },
                )

                Spacer(Modifier.height(20.dp))
                TextButton(
                    onClick = { if (lock.canCancel) vm.cancel() else vm.logout() },
                    enabled = !state.busy,
                ) {
                    Text(
                        stringResource(if (lock.canCancel) R.string.cancel else R.string.settings_logout),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun Header(profile: Profile) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (profile.avatarUrl != null) {
            Box(Modifier.size(56.dp).clip(CircleShape)) {
                ArtworkImage(profile.avatarUrl, null, Modifier.fillMaxSize())
            }
            Spacer(Modifier.height(16.dp))
        }
        Text(
            stringResource(R.string.pin_enter),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (profile.name.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.pin_for_profile, profile.name),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PinDots(count: Int, isError: Boolean) {
    val motion = LocalHikariMotion.current
    val color by animateColorAsState(
        if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        motion.effects(),
        label = "dotColor",
    )
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { i ->
            key(i) {
                val scale = remember { Animatable(if (motion.isReduced) 1f else 0f) }
                LaunchedEffect(Unit) { scale.animateTo(1f, motion.spatial()) }
                Box(
                    Modifier
                        .size(13.dp)
                        .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
                        .clip(CircleShape)
                        .background(color),
                )
            }
        }
    }
}

@Composable
private fun Keypad(
    keySize: Dp,
    gapH: Dp,
    gapV: Dp,
    enabled: Boolean,
    canSubmit: Boolean,
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    onSubmit: () -> Unit,
) {
    val rows = listOf("123", "456", "789")
    Column(verticalArrangement = Arrangement.spacedBy(gapV), horizontalAlignment = Alignment.CenterHorizontally) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(gapH)) {
                row.forEach { d -> DigitKey(d, keySize, enabled) { onDigit(d) } }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(gapH), verticalAlignment = Alignment.CenterVertically) {
            PinKey(
                size = keySize,
                enabled = enabled,
                filled = false,
                description = stringResource(R.string.pin_key_delete),
                onClick = onBackspace,
                onLongClick = onClear,
            ) {
                Icon(Icons.AutoMirrored.Outlined.Backspace, null, Modifier.size(28.dp))
            }
            DigitKey('0', keySize, enabled) { onDigit('0') }
            val active = canSubmit && enabled
            PinKey(
                size = keySize,
                enabled = active,
                filled = active,
                accent = true,
                description = stringResource(R.string.pin_submit),
                onClick = onSubmit,
            ) {
                Icon(
                    Icons.Rounded.Start,
                    null,
                    Modifier.size(30.dp).graphicsLayer { alpha = if (active) 1f else 0.45f },
                )
            }
        }
    }
}

@Composable
private fun DigitKey(d: Char, size: Dp, enabled: Boolean, onClick: () -> Unit) {
    PinKey(size = size, enabled = enabled, filled = true, description = d.toString(), onClick = onClick) {
        Text(
            d.toString(),
            fontSize = (size.value * 0.36f).sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PinKey(
    size: Dp,
    enabled: Boolean,
    filled: Boolean,
    description: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    accent: Boolean = false,
    content: @Composable () -> Unit,
) {
    val motion = LocalHikariMotion.current
    val dark = LocalAppearance.current.isDark
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val base = when {
        !filled -> Color.Transparent
        accent -> MaterialTheme.colorScheme.primaryContainer
        dark -> Color.White.copy(alpha = 0.12f)
        else -> Color.White.copy(alpha = 0.62f)
    }
    val pressedColor = when {
        !filled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
        dark -> Color.White.copy(alpha = 0.26f)
        else -> Color.White.copy(alpha = 0.95f)
    }
    val container by animateColorAsState(if (pressed && enabled) pressedColor else base, tween(90), label = "key")
    val scale by androidx.compose.animation.core.animateFloatAsState(
        if (pressed && enabled && !motion.isReduced) 0.92f else 1f,
        motion.spatial(),
        label = "keyScale",
    )
    Box(
        Modifier
            .size(size)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape)
            .background(container)
            .combinedClickable(
                interactionSource = interaction,
                indication = ripple(),
                enabled = enabled,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface,
        ) { content() }
    }
}

/** Soft, slowly drifting pastel backdrop derived from the theme (like the Pixel lock screen). */
@Composable
private fun Modifier.pinBackground(): Modifier {
    val motion = LocalHikariMotion.current
    val appearance = LocalAppearance.current
    val scheme = MaterialTheme.colorScheme
    val strength = when {
        appearance.trueBlack -> 0.35f
        appearance.isDark -> 0.6f
        else -> 0.95f
    }
    val drift = if (motion.isFull) {
        rememberInfiniteTransition(label = "pinBg").animateFloat(
            0f, 1f, infiniteRepeatable(tween(14_000, easing = LinearEasing), RepeatMode.Reverse), label = "drift",
        ).value
    } else 0.5f
    val blobs = listOf(
        Triple(scheme.primaryContainer, Offset(0.25f + 0.1f * drift, 0.30f), 0.75f),
        Triple(scheme.tertiaryContainer, Offset(0.80f - 0.1f * drift, 0.52f), 0.70f),
        Triple(scheme.secondaryContainer, Offset(0.35f, 0.86f - 0.06f * drift), 0.80f),
    )
    return this
        .background(scheme.surface)
        .drawBehind {
            val dim = maxOf(size.width, size.height)
            blobs.forEach { (color, center, radius) ->
                drawRect(
                    Brush.radialGradient(
                        listOf(color.copy(alpha = strength), color.copy(alpha = 0f)),
                        center = Offset(center.x * size.width, center.y * size.height),
                        radius = radius * dim,
                    ),
                )
            }
        }
}

private fun digitFor(key: Key): Char? = when (key) {
    Key.Zero, Key.NumPad0 -> '0'
    Key.One, Key.NumPad1 -> '1'
    Key.Two, Key.NumPad2 -> '2'
    Key.Three, Key.NumPad3 -> '3'
    Key.Four, Key.NumPad4 -> '4'
    Key.Five, Key.NumPad5 -> '5'
    Key.Six, Key.NumPad6 -> '6'
    Key.Seven, Key.NumPad7 -> '7'
    Key.Eight, Key.NumPad8 -> '8'
    Key.Nine, Key.NumPad9 -> '9'
    else -> null
}
