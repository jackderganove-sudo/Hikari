package dev.emil.hikari.ui.settings

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.SwitchAccount
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.emil.hikari.BuildConfig
import dev.emil.hikari.R
import dev.emil.hikari.core.data.prefs.AppSettings
import dev.emil.hikari.core.data.prefs.HikariPreferences
import dev.emil.hikari.core.data.prefs.MotionLevel
import dev.emil.hikari.core.data.prefs.ThemeMode
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.SessionState
import dev.emil.hikari.core.model.Profile
import dev.emil.hikari.debug.BuildDebugTools
import dev.emil.hikari.ui.components.ArtworkImage
import dev.emil.hikari.ui.components.ErrorInfo
import dev.emil.hikari.ui.components.hikariGlow
import dev.emil.hikari.ui.nav.LocalSnackbar
import dev.emil.hikari.ui.theme.LocalHikariMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

class SettingsViewModel(
    private val prefs: HikariPreferences,
    private val session: SessionManager,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = prefs.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val sessionState: StateFlow<SessionState> = session.state
    val errors = MutableSharedFlow<ErrorInfo>(extraBufferCapacity = 1)

    init {
        viewModelScope.launch { if (session.state.value is SessionState.SignedIn) runCatching { session.refreshProfiles() } }
    }

    fun setTheme(mode: ThemeMode) = viewModelScope.launch { prefs.setThemeMode(mode) }
    fun setTrueBlack(v: Boolean) = viewModelScope.launch { prefs.setTrueBlack(v) }
    fun setDynamic(v: Boolean) = viewModelScope.launch { prefs.setDynamicColor(v) }
    fun setMotion(level: MotionLevel) = viewModelScope.launch { prefs.setMotion(level) }

    val pinFor = kotlinx.coroutines.flow.MutableStateFlow<Profile?>(null)
    val pinBusy = kotlinx.coroutines.flow.MutableStateFlow(false)
    val pinError = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)
    val pinErrorTick = kotlinx.coroutines.flow.MutableStateFlow(0)

    fun switchProfile(profile: Profile) {
        if (profile.isPinProtected) {
            pinError.value = null
            pinFor.value = profile
        } else {
            doSwitch(profile, null)
        }
    }

    fun submitPin(pin: CharArray) {
        val p = pinFor.value ?: return pin.fill('\u0000')
        if (pinBusy.value) return pin.fill('\u0000')
        doSwitch(p, pin)
    }

    fun dismissPin() {
        if (!pinBusy.value) pinFor.value = null
    }

    private fun doSwitch(profile: Profile, pin: CharArray?) = viewModelScope.launch {
        pinBusy.value = pin != null
        try {
            session.selectProfile(profile, pin)
            pinFor.value = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: dev.emil.hikari.core.api.ApiException.ProfilePinRequired) {
            pinFor.value = profile
        } catch (e: dev.emil.hikari.core.api.ApiException.WrongProfilePin) {
            pinError.value = R.string.pin_wrong; pinErrorTick.value++
        } catch (e: dev.emil.hikari.core.api.ApiException.RateLimited) {
            pinError.value = R.string.pin_rate_limited; pinErrorTick.value++
        } catch (e: Exception) {
            pinFor.value = null
            errors.tryEmit(ErrorInfo.from(e))
        } finally {
            pinBusy.value = false
        }
    }

    fun logout() = viewModelScope.launch {
        if (session.state.value == SessionState.Demo) session.exitDemo() else session.logout()
    }
}

@Composable
fun SettingsScreen(isDemo: Boolean, onOpenApiShapes: () -> Unit, vm: SettingsViewModel = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val session by vm.sessionState.collectAsStateWithLifecycle()
    val motion = LocalHikariMotion.current
    val snackbar = LocalSnackbar.current
    var confirmLogout by remember { mutableStateOf(false) }
    var chooseProfile by remember { mutableStateOf(false) }
    val signedIn = session as? SessionState.SignedIn

    val errorText = remember { mutableStateOf<Int?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) { vm.errors.collect { errorText.value = it.body } }
    errorText.value?.let { res ->
        val text = stringResource(res)
        androidx.compose.runtime.LaunchedEffect(res) { snackbar.showSnackbar(text); errorText.value = null }
    }

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            Text(
                stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp),
            )
        }

        // ---- profile ----
        item { SectionTitle(R.string.settings_profile) }
        item {
            val profile = signedIn?.profile
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(56.dp).hikariGlow(CircleShape, radius = 14.dp).clip(CircleShape)) {
                        ArtworkImage(profile?.avatarUrl, null, Modifier.fillMaxSize())
                    }
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            when {
                                isDemo -> stringResource(R.string.demo_badge)
                                else -> profile?.name?.ifBlank { null } ?: "–"
                            },
                            style = MaterialTheme.typography.titleLarge,
                        )
                        if (isDemo) {
                            Text(stringResource(R.string.unofficial_hint), style = MaterialTheme.typography.bodySmall)
                        }
                        if (profile?.isPinProtected == true) {
                            Text(stringResource(R.string.profile_pin_hint), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        if (signedIn != null && signedIn.profiles.size > 1) {
            item {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.settings_switch_profile)) },
                    leadingContent = { Icon(Icons.Rounded.SwitchAccount, null) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                    modifier = Modifier.clickableRow { chooseProfile = true },
                )
            }
        }

        // ---- appearance ----
        item { SectionTitle(R.string.settings_appearance) }
        item {
            LabeledChoices(
                label = stringResource(R.string.settings_theme),
                options = listOf(
                    ThemeMode.System to stringResource(R.string.settings_theme_system),
                    ThemeMode.Light to stringResource(R.string.settings_theme_light),
                    ThemeMode.Dark to stringResource(R.string.settings_theme_dark),
                ),
                selected = settings.themeMode,
                onSelect = vm::setTheme,
            )
        }
        item {
            SwitchRow(stringResource(R.string.settings_true_black), stringResource(R.string.settings_true_black_desc), settings.trueBlack, vm::setTrueBlack)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            item {
                SwitchRow(stringResource(R.string.settings_dynamic_color), stringResource(R.string.settings_dynamic_color_desc), settings.dynamicColor, vm::setDynamic)
            }
        }
        item {
            LabeledChoices(
                label = stringResource(R.string.settings_motion),
                options = listOf(
                    MotionLevel.Full to stringResource(R.string.settings_motion_full),
                    MotionLevel.Normal to stringResource(R.string.settings_motion_normal),
                    MotionLevel.Reduced to stringResource(R.string.settings_motion_reduced),
                ),
                selected = settings.motion,
                onSelect = vm::setMotion,
            )
        }
        if (motion.forcedBySystem) {
            item {
                Text(
                    stringResource(R.string.settings_motion_system_forced),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
        }

        // ---- account ----
        item { SectionTitle(R.string.settings_account) }
        item {
            ListItem(
                headlineContent = { Text(stringResource(if (isDemo) R.string.settings_exit_demo else R.string.settings_logout)) },
                leadingContent = { Icon(Icons.AutoMirrored.Rounded.Logout, null, tint = MaterialTheme.colorScheme.error) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                modifier = Modifier.clickableRow { if (isDemo) vm.logout() else confirmLogout = true },
            )
        }

        // ---- debug (debug builds only) ----
        if (BuildDebugTools.available) {
            item { SectionTitle(R.string.settings_debug) }
            item { BuildDebugTools.SettingsSection(onOpenApiShapes) }
        }

        item { SectionTitle(R.string.settings_about) }
        item {
            Text(
                stringResource(R.string.settings_about_body, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }

    val pinFor by vm.pinFor.collectAsStateWithLifecycle()
    val pinBusy by vm.pinBusy.collectAsStateWithLifecycle()
    val pinError by vm.pinError.collectAsStateWithLifecycle()
    val pinTick by vm.pinErrorTick.collectAsStateWithLifecycle()
    pinFor?.let { p ->
        dev.emil.hikari.ui.profiles.PinDialog(
            profile = p,
            busy = pinBusy,
            errorText = pinError?.let { stringResource(it) },
            errorTick = pinTick,
            onSubmit = vm::submitPin,
            onDismiss = vm::dismissPin,
        )
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text(stringResource(R.string.settings_logout)) },
            text = { Text(stringResource(R.string.settings_logout_confirm)) },
            confirmButton = {
                TextButton(onClick = { confirmLogout = false; vm.logout() }) { Text(stringResource(R.string.settings_logout)) }
            },
            dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (chooseProfile && signedIn != null) {
        AlertDialog(
            onDismissRequest = { chooseProfile = false },
            title = { Text(stringResource(R.string.settings_switch_profile)) },
            text = {
                Column {
                    signedIn.profiles.forEach { p ->
                        ListItem(
                            headlineContent = { Text(p.name) },
                            leadingContent = {
                                Box(Modifier.size(40.dp).clip(CircleShape)) { ArtworkImage(p.avatarUrl, null, Modifier.fillMaxSize()) }
                            },
                            trailingContent = { if (p.id == signedIn.owner.profileId) Text("✓") },
                            modifier = Modifier.clickableRow {
                                chooseProfile = false
                                if (p.id != signedIn.owner.profileId) vm.switchProfile(p)
                            },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { chooseProfile = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun SectionTitle(res: Int) {
    Text(
        stringResource(res),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
private fun SwitchRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(desc) },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = Modifier.clickableRow(Role.Switch) { onChange(!checked) },
    )
}

/** Connected expressive toggle buttons (single choice). */
@Composable
private fun <T> LabeledChoices(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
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

private fun Modifier.clickableRow(role: Role = Role.Button, onClick: () -> Unit) =
    this.clickable(role = role, onClick = onClick)
