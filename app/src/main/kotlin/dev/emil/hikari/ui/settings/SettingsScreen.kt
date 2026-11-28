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
import dev.emil.hikari.core.data.playback.PlayerPreferences
import dev.emil.hikari.core.data.playback.PlayerSettings
import dev.emil.hikari.core.data.playback.SkipMode
import dev.emil.hikari.core.data.session.owner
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
    private val playerPrefs: PlayerPreferences,
) : ViewModel() {
    /** Per-profile playback settings of the active owner (demo included). */
    val playerSettings = kotlinx.coroutines.flow.MutableStateFlow(PlayerSettings())

    private fun loadPlayerSettings() = viewModelScope.launch {
        session.state.value.owner?.let { playerSettings.value = playerPrefs.load(it) }
    }

    fun updatePlayer(transform: (PlayerSettings) -> PlayerSettings) {
        val owner = session.state.value.owner ?: return
        val updated = transform(playerSettings.value)
        playerSettings.value = updated
        viewModelScope.launch { playerPrefs.save(owner, updated) }
    }

    fun setDoubleTap(seconds: Int) = viewModelScope.launch { prefs.setDoubleTapSeconds(seconds) }

    val settings: StateFlow<AppSettings> = prefs.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val sessionState: StateFlow<SessionState> = session.state
    val errors = MutableSharedFlow<ErrorInfo>(extraBufferCapacity = 1)

    init {
        loadPlayerSettings()
    }

    init {
        viewModelScope.launch { if (session.state.value is SessionState.SignedIn) runCatching { session.refreshProfiles() } }
    }

    fun setTheme(mode: ThemeMode) = viewModelScope.launch { prefs.setThemeMode(mode) }
    fun setTrueBlack(v: Boolean) = viewModelScope.launch { prefs.setTrueBlack(v) }
    fun setDynamic(v: Boolean) = viewModelScope.launch { prefs.setDynamicColor(v) }
    fun setMotion(level: MotionLevel) = viewModelScope.launch { prefs.setMotion(level) }

    fun switchProfile(profile: Profile) = viewModelScope.launch {
        if (profile.isPinProtected) {
            session.requestPin(profile) // full-screen PIN pad; "Abbrechen" returns here
            return@launch
        }
        try {
            session.selectProfile(profile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: dev.emil.hikari.core.api.ApiException.ProfilePinRequired) {
            session.requestPin(profile)
        } catch (e: Exception) {
            errors.tryEmit(ErrorInfo.from(e))
        }
    }

    fun logout() = viewModelScope.launch {
        if (session.state.value == SessionState.Demo) session.exitDemo() else session.logout()
    }
}

@Composable
fun SettingsScreen(isDemo: Boolean, onOpenApiShapes: () -> Unit, onOpenSeries: (dev.emil.hikari.ui.nav.DetailRoute) -> Unit = {}, onOpenLicenses: () -> Unit = {}, vm: SettingsViewModel = koinViewModel()) {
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

        // ---- playback (per profile) ----
        item { SectionTitle(R.string.settings_playback) }
        item {
            val ps by vm.playerSettings.collectAsStateWithLifecycle()
            val skipOptions = listOf(
                SkipMode.Off to stringResource(R.string.settings_skip_off),
                SkipMode.Button to stringResource(R.string.settings_skip_button),
                SkipMode.Auto to stringResource(R.string.settings_skip_auto),
            )
            Column {
                LabeledChoices(stringResource(R.string.settings_skip_recap), skipOptions, ps.skipRecap) { m -> vm.updatePlayer { it.copy(skipRecap = m) } }
                LabeledChoices(stringResource(R.string.settings_skip_intro), skipOptions, ps.skipIntro) { m -> vm.updatePlayer { it.copy(skipIntro = m) } }
                LabeledChoices(stringResource(R.string.settings_skip_credits), skipOptions, ps.skipCredits) { m -> vm.updatePlayer { it.copy(skipCredits = m) } }
                SwitchRow(stringResource(R.string.settings_autoplay), stringResource(R.string.settings_autoplay_desc), ps.autoplayNext) { v -> vm.updatePlayer { it.copy(autoplayNext = v) } }
                val auto = stringResource(R.string.quality_auto_short) // four options in one row: keep it short
                LabeledChoices(
                    stringResource(R.string.settings_quality_wifi),
                    listOf(0 to auto, 1080 to "1080p", 720 to "720p", 480 to "480p"),
                    ps.qualityWifi,
                ) { q -> vm.updatePlayer { it.copy(qualityWifi = q) } }
                LabeledChoices(
                    stringResource(R.string.settings_quality_mobile),
                    listOf(0 to auto, 720 to "720p", 480 to "480p", 360 to "360p"),
                    ps.qualityMobile,
                ) { q -> vm.updatePlayer { it.copy(qualityMobile = q) } }
                LabeledChoices(
                    stringResource(R.string.settings_double_tap),
                    listOf(5 to "5 s", 10 to "10 s", 15 to "15 s", 30 to "30 s"),
                    settings.doubleTapSeconds,
                ) { sec -> vm.setDoubleTap(sec) }
                // ---- subtitles (libass) ----
                SwitchRow(stringResource(R.string.settings_prefer_soft_subs), stringResource(R.string.settings_prefer_soft_subs_desc), ps.preferSoftSubs) { v -> vm.updatePlayer { it.copy(preferSoftSubs = v) } }
                SwitchRow(stringResource(R.string.settings_sub_original), stringResource(R.string.settings_sub_original_desc), ps.keepOriginalSubStyle) { v -> vm.updatePlayer { it.copy(keepOriginalSubStyle = v) } }
                if (!ps.keepOriginalSubStyle) {
                    LabeledChoices(
                        stringResource(R.string.settings_sub_size),
                        listOf(0.8f to "80 %", 1f to "100 %", 1.25f to "125 %", 1.5f to "150 %"),
                        ps.subtitleScale,
                    ) { v -> vm.updatePlayer { it.copy(subtitleScale = v) } }
                    LabeledChoices(
                        stringResource(R.string.settings_sub_margin),
                        listOf(0 to "0", 16 to "16 dp", 32 to "32 dp", 56 to "56 dp"),
                        ps.subtitleBottomMarginDp,
                    ) { v -> vm.updatePlayer { it.copy(subtitleBottomMarginDp = v) } }
                }
                // ---- upscaling ----
                LabeledChoices(
                    stringResource(R.string.upscale_mode),
                    listOf(
                        dev.emil.hikari.core.data.playback.UpscaleMode.Off to stringResource(R.string.upscale_off),
                        dev.emil.hikari.core.data.playback.UpscaleMode.Auto to stringResource(R.string.upscale_auto),
                        dev.emil.hikari.core.data.playback.UpscaleMode.Always to stringResource(R.string.upscale_always),
                    ),
                    ps.upscaleMode,
                ) { m -> vm.updatePlayer { it.copy(upscaleMode = m) } }
                if (ps.upscaleMode != dev.emil.hikari.core.data.playback.UpscaleMode.Off) {
                    LabeledChoices(
                        stringResource(R.string.upscale_filter),
                        dev.emil.hikari.core.data.playback.UpscaleFilter.entries.map { it to it.label },
                        ps.upscaleFilter,
                    ) { f -> vm.updatePlayer { it.copy(upscaleFilter = f) } }
                    Text(
                        stringResource(R.string.settings_upscale_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    )
                }
            }
        }

        // ---- AniList (per profile) ----
        item { SectionTitle(R.string.settings_tracker) }
        item { dev.emil.hikari.ui.anilist.AniListSettingsSection(isDemo, onOpenSeries) }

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
                stringResource(R.string.settings_about_body, BuildConfig.VERSION_NAME) + "\n\n" + stringResource(R.string.settings_attribution),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
        item {
            ListItem(
                headlineContent = { Text(stringResource(R.string.licenses_title)) },
                supportingContent = { Text(stringResource(R.string.licenses_row_desc)) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                modifier = Modifier.clickableRow { onOpenLicenses() },
            )
        }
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
internal fun <T> LabeledChoices(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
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
