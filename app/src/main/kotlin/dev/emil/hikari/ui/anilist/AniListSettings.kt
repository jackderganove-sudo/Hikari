package dev.emil.hikari.ui.anilist

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.text.format.DateFormat
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SyncProblem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.emil.hikari.R
import dev.emil.hikari.anilist.AniListCoordinator
import dev.emil.hikari.core.data.anilist.AniListConnection
import dev.emil.hikari.core.data.anilist.AniListService
import dev.emil.hikari.core.data.anilist.AniListSyncMode
import dev.emil.hikari.ui.components.hikariGlow
import dev.emil.hikari.ui.components.pressScale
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
    private val _clientId = MutableStateFlow("")
    val clientId: StateFlow<String> = _clientId.asStateFlow()
    private val _mode = MutableStateFlow(AniListSyncMode.Auto)
    val mode: StateFlow<AniListSyncMode> = _mode.asStateFlow()
    private val _queue = MutableStateFlow(0)
    val queue: StateFlow<Int> = _queue.asStateFlow()

    sealed interface Event {
        data class Open(val url: String) : Event
        data object NoClientId : Event
    }

    private val events = Channel<Event>(Channel.BUFFERED)
    val eventFlow = events.receiveAsFlow()

    init {
        viewModelScope.launch {
            _clientId.value = service.clientId()
            _mode.value = service.mode()
            service.refreshConnection()
            _queue.value = service.queueSize()
        }
    }

    fun setClientId(value: String) {
        val digits = value.filter { it.isDigit() }.take(12)
        _clientId.value = digits
        viewModelScope.launch { service.setClientId(digits) }
    }

    fun setMode(mode: AniListSyncMode) {
        _mode.value = mode
        viewModelScope.launch { service.setMode(mode) }
    }

    fun connect() = viewModelScope.launch {
        service.setClientId(_clientId.value)
        val url = service.beginLogin()
        events.send(if (url == null) Event.NoClientId else Event.Open(url))
    }

    fun disconnect() = viewModelScope.launch {
        service.disconnect()
        _queue.value = service.queueSize()
    }

    fun onResume() = viewModelScope.launch {
        coordinator.flushNow()
        _queue.value = service.queueSize()
    }
}

/** Opens the AniList authorize page in a Custom Tab (the token never passes through a WebView). */
fun openAniListLogin(context: Context, url: String): Boolean = try {
    CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, Uri.parse(url))
    true
} catch (e: ActivityNotFoundException) {
    false
}

@Composable
fun AniListSettingsSection(isDemo: Boolean, vm: AniListSettingsViewModel = koinViewModel()) {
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
    val clientId by vm.clientId.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val queue by vm.queue.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    var confirmDisconnect by remember { mutableStateOf(false) }
    val noClient = stringResource(R.string.anilist_no_client_id)
    val noBrowser = stringResource(R.string.anilist_no_browser)

    LaunchedEffect(Unit) {
        vm.eventFlow.collect { e ->
            when (e) {
                AniListSettingsViewModel.Event.NoClientId -> snackbar.showSnackbar(noClient)
                is AniListSettingsViewModel.Event.Open -> if (!openAniListLogin(context, e.url)) snackbar.showSnackbar(noBrowser)
            }
        }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { vm.onResume() }

    Column(Modifier.padding(horizontal = 16.dp)) {
        Text(
            stringResource(R.string.anilist_settings_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Spacer(Modifier.height(12.dp))
        AnimatedContent(
            targetState = connection,
            contentKey = { it::class },
            transitionSpec = { fadeIn().togetherWith(fadeOut()) },
            label = "anilistConnection",
        ) { c ->
            when (c) {
                is AniListConnection.Connected -> ConnectedCard(c, queue, onDisconnect = { confirmDisconnect = true })
                AniListConnection.NeedsReconnect -> StatusCard(
                    icon = { Icon(Icons.Rounded.SyncProblem, null, tint = MaterialTheme.colorScheme.onErrorContainer) },
                    title = stringResource(R.string.anilist_reconnect),
                    body = stringResource(R.string.anilist_reconnect_desc) + if (queue > 0) "\n" + androidx.compose.ui.res.pluralStringResource(R.plurals.anilist_queue, queue, queue) else "",
                    error = true,
                ) { ConnectButton(R.string.anilist_reconnect, vm::connect) }
                AniListConnection.Disconnected -> Column {
                    OutlinedTextField(
                        value = clientId,
                        onValueChange = vm::setClientId,
                        label = { Text(stringResource(R.string.anilist_client_id)) },
                        supportingText = { Text(stringResource(R.string.anilist_client_id_help)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    ConnectButton(R.string.anilist_connect, vm::connect)
                }
            }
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
        icon = { Icon(Icons.Rounded.Sync, null, tint = MaterialTheme.colorScheme.onPrimaryContainer) },
        title = stringResource(R.string.anilist_connected_as, c.userName),
        body = listOfNotNull(
            expires?.let { stringResource(R.string.anilist_expires, it) },
            if (queue > 0) androidx.compose.ui.res.pluralStringResource(R.plurals.anilist_queue, queue, queue) else null,
        ).joinToString("\n"),
        error = false,
    ) {
        OutlinedButton(onClick = onDisconnect, shapes = ButtonDefaults.shapes()) {
            Icon(Icons.Rounded.LinkOff, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.anilist_disconnect))
        }
    }
}

@Composable
private fun StatusCard(
    icon: @Composable () -> Unit,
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
                icon()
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
private fun ConnectButton(label: Int, onClick: () -> Unit) {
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
