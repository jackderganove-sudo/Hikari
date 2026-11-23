package dev.emil.hikari.ui.profiles

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.emil.hikari.R
import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.model.Profile
import dev.emil.hikari.ui.components.ArtworkImage
import dev.emil.hikari.ui.components.ErrorInfo
import dev.emil.hikari.ui.components.hikariGlow
import dev.emil.hikari.ui.components.pressScale
import dev.emil.hikari.ui.components.staggeredEntrance
import dev.emil.hikari.ui.theme.LocalHikariMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

data class ProfilesUiState(
    val selecting: String? = null,
    val error: ErrorInfo? = null,
    /** Profile whose PIN is being asked for. */
    val pinFor: Profile? = null,
    @param:androidx.annotation.StringRes val pinError: Int? = null,
    val pinErrorTick: Int = 0,
)

class ProfilesViewModel(private val session: SessionManager) : ViewModel() {
    private val _state = MutableStateFlow(ProfilesUiState())
    val state = _state.asStateFlow()

    fun select(profile: Profile) {
        if (_state.value.selecting != null) return
        if (profile.isPinProtected) {
            _state.value = ProfilesUiState(pinFor = profile)
            return
        }
        run(profile, null)
    }

    fun askPin(profile: Profile) {
        if (_state.value.pinFor == null && _state.value.selecting == null) _state.value = ProfilesUiState(pinFor = profile)
    }

    fun submitPin(pin: CharArray) {
        val profile = _state.value.pinFor ?: return pin.fill('\u0000')
        if (_state.value.selecting != null) return pin.fill('\u0000')
        run(profile, pin)
    }

    fun dismissPin() {
        if (_state.value.selecting == null) _state.value = ProfilesUiState()
    }

    fun logout() {
        viewModelScope.launch { session.logout() }
    }

    private fun run(profile: Profile, pin: CharArray?) {
        _state.value = _state.value.copy(selecting = profile.id, error = null)
        viewModelScope.launch {
            try {
                session.selectProfile(profile, pin)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException.ProfilePinRequired) {
                _state.value = ProfilesUiState(pinFor = profile)
            } catch (e: ApiException.WrongProfilePin) {
                _state.value = _state.value.copy(selecting = null, pinError = R.string.pin_wrong, pinErrorTick = _state.value.pinErrorTick + 1)
            } catch (e: ApiException.RateLimited) {
                _state.value = _state.value.copy(selecting = null, pinError = R.string.pin_rate_limited, pinErrorTick = _state.value.pinErrorTick + 1)
            } catch (e: Exception) {
                _state.value = ProfilesUiState(error = ErrorInfo.from(e))
            }
        }
    }
}

@Composable
fun ProfilesScreen(profiles: List<Profile>, autoPinProfileId: String? = null, vm: ProfilesViewModel = koinViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(autoPinProfileId) {
        profiles.firstOrNull { it.id == autoPinProfileId }?.let { vm.askPin(it.copy(isPinProtected = true)) }
    }
    state.pinFor?.let { p ->
        PinDialog(
            profile = p,
            busy = state.selecting == p.id,
            errorText = state.pinError?.let { stringResource(it) },
            errorTick = state.pinErrorTick,
            onSubmit = vm::submitPin,
            onDismiss = vm::dismissPin,
        )
    }

    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(132.dp),
            contentPadding = PaddingValues(24.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    stringResource(R.string.profiles_title),
                    style = MaterialTheme.typography.displaySmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 48.dp, bottom = 16.dp).staggeredEntrance(0),
                )
            }
            itemsIndexed(profiles, key = { _, p -> p.id }) { i, profile ->
                ProfileTile(
                    profile = profile,
                    selecting = state.selecting,
                    onClick = { vm.select(profile) },
                    modifier = Modifier.staggeredEntrance(i + 1),
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                androidx.compose.material3.TextButton(onClick = vm::logout, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_logout))
                }
            }
            state.error?.let { err ->
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        stringResource(err.body),
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileTile(profile: Profile, selecting: String?, onClick: () -> Unit, modifier: Modifier) {
    val motion = LocalHikariMotion.current
    val interaction = remember { MutableInteractionSource() }
    val isChosen = selecting == profile.id
    val others = selecting != null && !isChosen
    val scale by animateFloatAsState(
        when {
            isChosen -> if (motion.isFull) 1.12f else 1.04f
            others -> 0.9f
            else -> 1f
        },
        motion.spatial(),
        label = "profileScale",
    )
    val alpha by animateFloatAsState(if (others) 0.4f else 1f, motion.effects(), label = "profileAlpha")

    Column(
        modifier.graphicsLayer { scaleX = scale; scaleY = scale; this.alpha = alpha },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            interactionSource = interaction,
            enabled = selecting == null,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier
                .size(112.dp)
                .pressScale(interaction)
                .hikariGlow(CircleShape, active = isChosen || profile.isSelected, radius = 22.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (profile.avatarUrl != null) {
                    ArtworkImage(profile.avatarUrl, profile.name, Modifier.fillMaxSize().clip(CircleShape))
                } else {
                    Text(
                        profile.name.take(1).uppercase(),
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                if (isChosen) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.35f)), contentAlignment = Alignment.Center) {
                        LoadingIndicator(Modifier.size(48.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(profile.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (profile.isPrimary) {
            Text(stringResource(R.string.profiles_primary), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (profile.isPinProtected) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Lock, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.profiles_pin_protected), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
