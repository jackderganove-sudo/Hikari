package dev.emil.hikari.ui.anilist

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.core.net.toUri
import android.text.format.DateFormat
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.foundation.background
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.SyncProblem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.emil.hikari.R
import dev.emil.hikari.anilist.AniListCoordinator
import dev.emil.hikari.anilist.AutoMapState
import dev.emil.hikari.core.data.anilist.AniListConnection
import dev.emil.hikari.core.data.anilist.AniListService
import dev.emil.hikari.core.data.anilist.AniListSyncMode
import dev.emil.hikari.core.data.anilist.MappingSummary
import dev.emil.hikari.ui.components.ArtworkImage
import dev.emil.hikari.ui.components.hikariGlow
import dev.emil.hikari.ui.components.pressScale
import dev.emil.hikari.ui.nav.DetailRoute
import dev.emil.hikari.ui.nav.LocalSnackbar
import dev.emil.hikari.ui.settings.LabeledChoices
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

class AniListSettingsViewModel(
    private val service: AniListService,
    private val coordinator: AniListCoordinator,
) : ViewModel() {
    val connection: StateFlow<AniListConnection> = service.connection
    val autoMap: StateFlow<AutoMapState> = coordinator.autoMap
    private val _mode = MutableStateFlow(AniListSyncMode.Auto)
    val mode: StateFlow<AniListSyncMode> = _mode.asStateFlow()
    private val _queue = MutableStateFlow(0)
    val queue: StateFlow<Int> = _queue.asStateFlow()
    private val _summary = MutableStateFlow<MappingSummary?>(null)
    val summary: StateFlow<MappingSummary?> = _summary.asStateFlow()
    /** A client ID is available (built in, or set up once on this device). */
    private val _configured = MutableStateFlow(true)
    val configured: StateFlow<Boolean> = _configured.asStateFlow()

    sealed interface Event {
        data class Open(val url: String) : Event
        data object NotConfigured : Event
    }

    private val events = Channel<Event>(Channel.BUFFERED)
    val eventFlow = events.receiveAsFlow()

    init {
        viewModelScope.launch {
            _configured.value = service.isConfigured()
            _mode.value = service.mode()
            service.refreshConnection()
            refreshCounts()
        }
        // the overview follows the background mapping
        viewModelScope.launch { coordinator.autoMap.collect { if (it is AutoMapState.Finished) _summary.value = it.summary } }
    }

    private suspend fun refreshCounts() {
        _queue.value = service.queueSize()
        _summary.value = service.mappingSummary()
    }

    fun setMode(mode: AniListSyncMode) {
        _mode.value = mode
        viewModelScope.launch { service.setMode(mode) }
    }

    fun connect() = viewModelScope.launch {
        val url = service.beginLogin()
        events.send(if (url == null) Event.NotConfigured else Event.Open(url))
    }

    fun remap() = coordinator.startAutoMap()

    /** Guided setup: store the pasted client ID on this device and start the login right away. */
    fun saveClientIdAndConnect(id: String) = viewModelScope.launch {
        val digits = id.filter { it.isDigit() }
        if (digits.isEmpty()) return@launch
        service.setClientId(digits)
        _configured.value = true
        val url = service.beginLogin()
        events.send(if (url == null) Event.NotConfigured else Event.Open(url))
    }

    fun disconnect() = viewModelScope.launch {
        service.disconnect()
        refreshCounts()
    }

    fun onResume() = viewModelScope.launch {
        coordinator.flushNow()
        refreshCounts()
    }
}

/** Opens the AniList authorize page in a Custom Tab (the token never passes through a WebView). */
fun openAniListLogin(context: Context, url: String): Boolean = try {
    CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, url.toUri())
    true
} catch (e: ActivityNotFoundException) {
    false
}

/**
 * Settings → Tracker. The client ID is built in (implicit grant: it is public anyway); only the
 * debug developer menu can override it.
 */
@Composable
fun AniListSettingsSection(isDemo: Boolean, onOpenSeries: (DetailRoute) -> Unit, vm: AniListSettingsViewModel = koinViewModel()) {
    if (isDemo) {
        Text(
            stringResource(R.string.anilist_demo_unavailable),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        return
    }
    val connection by vm.connection.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val queue by vm.queue.collectAsStateWithLifecycle()
    val summary by vm.summary.collectAsStateWithLifecycle()
    val autoMap by vm.autoMap.collectAsStateWithLifecycle()
    val configured by vm.configured.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    var confirmDisconnect by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val notConfigured = stringResource(R.string.anilist_not_configured)
    val noBrowser = stringResource(R.string.anilist_no_browser)

    LaunchedEffect(Unit) {
        vm.eventFlow.collect { e ->
            when (e) {
                AniListSettingsViewModel.Event.NotConfigured -> snackbar.showSnackbar(notConfigured)
                is AniListSettingsViewModel.Event.Open -> if (!openAniListLogin(context, e.url)) snackbar.showSnackbar(noBrowser)
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onResume() }

    Column(Modifier.padding(horizontal = 16.dp)) {
        AnimatedContent(
            targetState = connection,
            contentKey = { it::class },
            transitionSpec = { fadeIn().togetherWith(fadeOut()) },
            label = "anilistConnection",
        ) { c ->
            when (c) {
                is AniListConnection.Connected -> ConnectedCard(c, queue, onDisconnect = { confirmDisconnect = true })
                AniListConnection.NeedsReconnect -> StatusCard(
                    leading = { Icon(Icons.Rounded.SyncProblem, null, tint = MaterialTheme.colorScheme.onErrorContainer) },
                    title = stringResource(R.string.anilist_reconnect),
                    body = stringResource(R.string.anilist_reconnect_desc) +
                        if (queue > 0) "\n" + pluralStringResource(R.plurals.anilist_queue, queue, queue) else "",
                    error = true,
                ) { ConnectButton(R.string.anilist_reconnect, vm::connect) }
                AniListConnection.Disconnected -> Column {
                    Text(
                        stringResource(R.string.anilist_settings_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    if (configured) ConnectButton(R.string.anilist_connect, vm::connect)
                    else ClientSetup(onOpenDeveloperPage = {
                        if (!openAniListLogin(context, ANILIST_DEVELOPER_URL)) scope.launch { snackbar.showSnackbar(noBrowser) }
                    }, onSave = vm::saveClientIdAndConnect)
                }
            }
        }
        if (connection is AniListConnection.Connected) {
            Spacer(Modifier.height(12.dp))
            MappingOverview(autoMap, summary, onRemap = vm::remap, onOpenSeries = onOpenSeries)
        }
    }
    if (connection !is AniListConnection.Disconnected) {
        Spacer(Modifier.height(4.dp))
        LabeledChoices(
            label = stringResource(R.string.anilist_mode),
            options = listOf(
                AniListSyncMode.Auto to stringResource(R.string.anilist_mode_auto),
                AniListSyncMode.Ask to stringResource(R.string.anilist_mode_ask),
                AniListSyncMode.Off to stringResource(R.string.anilist_mode_off),
            ),
            selected = mode,
            onSelect = vm::setMode,
        )
    }

    if (confirmDisconnect) {
        AlertDialog(
            onDismissRequest = { confirmDisconnect = false },
            title = { Text(stringResource(R.string.anilist_disconnect)) },
            text = { Text(stringResource(R.string.anilist_disconnect_confirm)) },
            confirmButton = { TextButton(onClick = { confirmDisconnect = false; vm.disconnect() }) { Text(stringResource(R.string.anilist_disconnect)) } },
            dismissButton = { TextButton(onClick = { confirmDisconnect = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun ConnectedCard(c: AniListConnection.Connected, queue: Int, onDisconnect: () -> Unit) {
    val context = LocalContext.current
    val expires = c.expiresAtMs?.let { DateFormat.getMediumDateFormat(context).format(java.util.Date(it)) }
    StatusCard(
        leading = {
            Box(Modifier.size(48.dp).hikariGlow(CircleShape, radius = 12.dp).clip(CircleShape)) {
                ArtworkImage(c.avatarUrl, null, Modifier.fillMaxSize())
            }
        },
        title = stringResource(R.string.anilist_connected_as, c.userName),
        body = listOfNotNull(
            expires?.let { stringResource(R.string.anilist_expires, it) },
            if (queue > 0) pluralStringResource(R.plurals.anilist_queue, queue, queue) else null,
        ).joinToString("\n"),
        error = false,
    ) {
        // on the primary container the default outline colours look disabled
        OutlinedButton(
            onClick = onDisconnect,
            shapes = ButtonDefaults.shapes(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.6f)),
        ) {
            Icon(Icons.Rounded.LinkOff, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.anilist_disconnect))
        }
    }
}

/** "Zuordnungen werden berechnet … 12/40" or "X zugeordnet, Y bitte prüfen" with the list to check. */
@Composable
private fun MappingOverview(state: AutoMapState, summary: MappingSummary?, onRemap: () -> Unit, onOpenSeries: (DetailRoute) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.anilist_mapping_overview), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            if (state is AutoMapState.Running) {
                Text(
                    if (state.total > 0) stringResource(R.string.anilist_automap_running_n, state.done, state.total) else stringResource(R.string.anilist_automap_running),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                if (state.total > 0) {
                    LinearProgressIndicator(
                        progress = { state.done.toFloat() / state.total },
                        strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {},
                        modifier = Modifier.fillMaxWidth().height(5.dp),
                    )
                } else {
                    LinearProgressIndicator(strokeCap = StrokeCap.Round, gapSize = 0.dp, modifier = Modifier.fillMaxWidth().height(5.dp))
                }
                return@Column
            }
            val s = summary
            if (s == null || (s.mapped == 0 && s.pending.isEmpty() && s.unmapped == 0)) {
                Text(stringResource(R.string.anilist_mapping_none_yet), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(
                    listOfNotNull(
                        pluralStringResource(R.plurals.anilist_mapped_n, s.mapped, s.mapped),
                        s.pending.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.anilist_check_n, it, it) },
                        s.unmapped.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.anilist_unmapped_n, it, it) },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                )
                s.pending.take(8).forEach { p ->
                    val interaction = remember { MutableInteractionSource() }
                    Surface(
                        onClick = { onOpenSeries(DetailRoute(p.seriesId, p.seriesTitle, seasonId = p.seasonId)) },
                        interactionSource = interaction,
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier.padding(top = 8.dp).fillMaxWidth().pressScale(interaction, extraFocus = false),
                    ) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(p.seriesTitle.ifBlank { p.seriesId }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (p.mediaTitle.isNotBlank()) {
                                    Text(stringResource(R.string.anilist_suggestion, p.mediaTitle), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onRemap) { Text(stringResource(R.string.anilist_remap)) }
        }
    }
}

@Composable
private fun StatusCard(
    leading: @Composable () -> Unit,
    title: String,
    body: String,
    error: Boolean,
    action: @Composable () -> Unit,
) {
    Surface(
        color = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
        contentColor = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                leading()
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            if (body.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(body, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(12.dp))
            action()
        }
    }
}

@Composable
fun ConnectButton(label: Int, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        interactionSource = interaction,
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.pressScale(interaction).hikariGlow(RoundedCornerShape(50)),
    ) {
        Icon(Icons.Rounded.Link, null, Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(stringResource(label))
    }
}

private const val ANILIST_DEVELOPER_URL = "https://anilist.co/settings/developer"
private const val REDIRECT_URI = "hikari://anilist"

/**
 * One-time setup of an AniList API client. AniList offers no API to create clients, so the user
 * creates one on the website; Hikari opens the page, offers the values to copy and reads the ID
 * from the clipboard. The ID is public for the implicit grant and stays on this device.
 */
@Composable
private fun ClientSetup(onOpenDeveloperPage: () -> Unit, onSave: (String) -> Unit) {
    val context = LocalContext.current
    val clipboard = remember { context.getSystemService(android.content.ClipboardManager::class.java) }
    var id by remember { mutableStateOf("") }
    val copied = stringResource(R.string.anilist_setup_copied)
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(28.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.anilist_setup_title), style = MaterialTheme.typography.titleMedium)
            SetupStep(1, stringResource(R.string.anilist_setup_step1)) {
                OutlinedButton(onClick = onOpenDeveloperPage, shapes = ButtonDefaults.shapes()) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.anilist_setup_open))
                }
            }
            SetupStep(2, stringResource(R.string.anilist_setup_step2)) {
                CopyRow(stringResource(R.string.anilist_setup_name_label), "Hikari") {
                    clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Hikari", "Hikari"))
                    android.widget.Toast.makeText(context, copied, android.widget.Toast.LENGTH_SHORT).show()
                }
                CopyRow(stringResource(R.string.anilist_setup_redirect_label), REDIRECT_URI) {
                    clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Redirect", REDIRECT_URI))
                    android.widget.Toast.makeText(context, copied, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            SetupStep(3, stringResource(R.string.anilist_setup_step3)) {
                androidx.compose.material3.OutlinedTextField(
                    value = id,
                    onValueChange = { v -> id = v.filter { it.isDigit() }.take(12) },
                    label = { Text(stringResource(R.string.anilist_setup_id_label)) },
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                    trailingIcon = {
                        androidx.compose.material3.IconButton(onClick = {
                            val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            // AniList shows the ID as a plain number; take the first run of digits
                            Regex("\\d{2,12}").find(text)?.value?.let { id = it }
                        }) { Icon(Icons.Rounded.ContentPaste, stringResource(R.string.anilist_setup_paste)) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                val interaction = remember { MutableInteractionSource() }
                Button(
                    onClick = { onSave(id) },
                    enabled = id.length >= 2,
                    interactionSource = interaction,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.pressScale(interaction).hikariGlow(RoundedCornerShape(50), active = id.length >= 2),
                ) {
                    Icon(Icons.Rounded.Link, null, Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.anilist_setup_save))
                }
            }
        }
    }
}

@Composable
private fun SetupStep(n: Int, text: String, content: @Composable () -> Unit) {
    Row {
        Box(
            Modifier.size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) { Text("$n", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimary) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun CopyRow(label: String, value: String, onCopy: () -> Unit) {
    Surface(onClick = onCopy, shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.bodyLarge)
            }
            Icon(Icons.Rounded.ContentCopy, stringResource(R.string.anilist_setup_copy))
        }
    }
}

