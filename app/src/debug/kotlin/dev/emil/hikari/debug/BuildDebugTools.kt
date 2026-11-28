package dev.emil.hikari.debug

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.DateFormat
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.emil.hikari.core.api.ClientCredentials
import dev.emil.hikari.core.api.CrunchyrollApi
import dev.emil.hikari.core.api.TokenManager
import dev.emil.hikari.core.data.platform.LocaleProvider
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.SessionState
import java.io.File
import org.koin.android.ext.koin.androidContext
import dev.emil.hikari.core.api.ResponseShapeRecorder
import dev.emil.hikari.core.data.credentials.ClientProfileRepository
import dev.emil.hikari.core.data.demo.DemoCatalogRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.koin.dsl.bind
import org.koin.dsl.module

/** One recorded response structure: keys and types only, never values, headers or tokens. */
data class ShapeEntry(val endpoint: String, val status: Int, val shape: List<String>, val atMs: Long)

/**
 * Ring buffer of the last 50 response structures (debug builds only). Also mirrored to
 * `files/api-shapes.txt` in app-private storage so it can be read during development with
 * `adb shell run-as dev.emil.hikari.debug cat files/api-shapes.txt` (keys/types/error codes only).
 */
class RecordingShapeRecorder(private val file: File? = null) : ResponseShapeRecorder {
    private val _entries = MutableStateFlow<List<ShapeEntry>>(emptyList())
    val entries: StateFlow<List<ShapeEntry>> = _entries.asStateFlow()
    override val enabled = true

    override fun record(endpoint: String, status: Int, shape: List<String>) {
        val entry = ShapeEntry(endpoint, status, shape, System.currentTimeMillis())
        _entries.update { list -> (listOf(entry) + list.filterNot { it.endpoint == endpoint && it.shape == shape }).take(50) }
        persist()
    }

    fun clear() {
        _entries.update { emptyList() }
        persist()
    }

    @Synchronized
    private fun persist() {
        runCatching { file?.writeText(export()) }
    }

    fun export(): String = entries.value.joinToString("\n\n") { e ->
        "# ${e.endpoint} (HTTP ${e.status})\n" + e.shape.joinToString("\n")
    }
}

/** One read-only request variant of the endpoint test. */
private data class Probe(
    val label: String,
    val path: String,
    val params: List<Pair<String, String>>,
    val tvAgent: Boolean = true,
    val baseUrl: String? = null,
)

/**
 * Debug endpoint test: tries request variants for endpoints that failed in the field
 * (watch-history, playheads, …). GET only; results (status, keys, error codes) go to the
 * shape recorder under their label.
 */
private suspend fun runProbes(
    api: CrunchyrollApi,
    session: SessionManager,
    tokens: TokenManager,
    locale: String,
): List<Pair<String, String>> {
    session.ensureRemoteSession()
    val wl = runCatching { api.watchlist(5) }.getOrDefault(emptyList())
    val episodeId = wl.firstNotNullOfOrNull { it.episode?.id }
    val seriesId = wl.firstOrNull()?.seriesId
    val loc = "locale" to locale
    val audio = "preferred_audio_language" to "ja-JP"
    val history = "/content/v2/{account}/watch-history"
    val probes = buildList {
        add(Probe("history: page_size+locale", history, listOf("page_size" to "10", loc)))
        add(Probe("history: +page", history, listOf("page" to "1", "page_size" to "10", loc)))
        add(Probe("history: +page+audio", history, listOf("page" to "1", "page_size" to "10", loc, audio)))
        add(Probe("history: nur page_size", history, listOf("page_size" to "10")))
        add(Probe("history: ohne TV-UA", history, listOf("page" to "1", "page_size" to "10", loc), tvAgent = false))
        add(Probe("history: profile_id", "/content/v2/{profile}/watch-history", listOf("page" to "1", "page_size" to "10", loc)))
        add(Probe("history: beta-api", history, listOf("page" to "1", "page_size" to "10", loc), baseUrl = "https://beta-api.crunchyroll.com"))
        if (episodeId != null) {
            val ids = "content_ids" to episodeId
            add(Probe("playheads: locale", "/content/v2/{account}/playheads", listOf(ids, loc)))
            add(Probe("playheads: +audio", "/content/v2/{account}/playheads", listOf(ids, loc, audio)))
            add(Probe("playheads: ohne TV-UA", "/content/v2/{account}/playheads", listOf(ids, loc), tvAgent = false))
            add(Probe("playheads: profile_id", "/content/v2/{profile}/playheads", listOf(ids, loc)))
        }
        if (seriesId != null) {
            add(Probe("up_next", "/content/v2/discover/up_next/$seriesId", listOf(loc, audio)))
            add(Probe("watchlist-status", "/content/v2/{account}/watchlist", listOf("content_ids" to seriesId, loc)))
        }
        add(Probe("home_feed", "/content/v2/discover/{account}/home_feed", listOf(loc, "n" to "20")))
        add(Probe("accounts/me", "/accounts/v1/me", emptyList()))
    }
    val benefits = runCatching { api.debugBenefits() }.fold(
        { (status, names) -> listOf("— Abo-Vorteile (HTTP $status)" to names.ifEmpty { listOf("keine") }.joinToString(", ")) },
        { listOf("— Abo-Vorteile" to "Fehler: ${it::class.simpleName}") },
    )
    val claims = listOf("— Token-Claims" to tokens.debugClaims().joinToString("; "))
    val round1 = claims + benefits + probes.map { p ->
        val result = runCatching { api.debugProbe(p.label, p.path, p.params, p.tvAgent, p.baseUrl) }
        p.label to result.fold({ "HTTP $it" }, { "Fehler: ${it::class.simpleName}" })
    }
    val round2 = emptyList<Pair<String, String>>()
    val key = probes.filter { it.label.startsWith("history: +page+audio") || it.label.startsWith("playheads: +audio") || it.label == "home_feed" }
    // Round 3: plain refresh_token grant afterwards — does the binding survive a refresh?
    val current = tokens.session.value
    val round3 = if (current != null) {
        val refreshed = runCatching { tokens.restore(current.client, current.refreshToken) }
        listOf("— normaler Refresh" to refreshed.fold({ "ok" }, { "Fehler: ${it::class.simpleName}" })) +
            key.map { p ->
                val r = runCatching { api.debugProbe("nach Refresh: ${p.label}", p.path, p.params, p.tvAgent, p.baseUrl) }
                "nach Refresh: ${p.label}" to r.fold({ "HTTP $it" }, { "Fehler: ${it::class.simpleName}" })
            }
    } else emptyList()
    return round1 + round2 + round3
}

object BuildDebugTools : DebugTools {
    override val koinModule = module {
        single { RecordingShapeRecorder(androidContext().filesDir.resolve("api-shapes.txt")) } bind ResponseShapeRecorder::class
    }
    override val available = true

    @Composable
    override fun SettingsSection(onOpenApiShapes: () -> Unit) {
        val creds = koinInject<ClientProfileRepository>()
        val demo = koinInject<DemoCatalogRepository>()
        val status by creds.status.collectAsStateWithLifecycle()
        val offline by demo.simulateOffline.collectAsStateWithLifecycle()
        val scope = rememberCoroutineScope()
        var showOverride by remember { mutableStateOf(false) }
        val api = koinInject<CrunchyrollApi>()
        val session = koinInject<SessionManager>()
        val locale = koinInject<LocaleProvider>()
        val tokens = koinInject<TokenManager>()
        val sessionState by session.state.collectAsStateWithLifecycle()
        var probeResults by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
        var probing by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) { creds.loadStatus() }

        Column(Modifier.padding(horizontal = 16.dp)) {
            AniListClientOverride()
            Spacer(Modifier.height(12.dp))
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Client-Kennung (ClientProfile)", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    Mono("Quelle:        ${status.activeSource ?: "–"}")
                    Mono("client_id:     ${status.activeClientId ?: "–"}")
                    Mono("Version:       ${status.activeVersion ?: "–"}")
                    Mono("Commit aktiv:  ${status.activeCommit ?: "–"}")
                    Mono("Commit neu:    ${status.latestCommit ?: "–"}")
                    Mono("Geladen:       ${status.latestFetchedAtMs?.let { DateFormat.format("dd.MM.yyyy HH:mm", it) } ?: "–"}")
                    Mono("Funktionierte: ${status.lastWorkingCommit ?: "–"} ${status.lastWorkingVersion.orEmpty()}")
                    status.lastFetchError?.let { Mono("Fehler:        $it") }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { scope.launch { creds.refreshNow() } }) { Text("Neu laden") }
                        OutlinedButton(onClick = { showOverride = !showOverride }) { Text(if (status.overrideActive) "Override ✓" else "Override") }
                    }
                }
            }
            if (showOverride) {
                Spacer(Modifier.height(8.dp))
                OverrideForm(creds)
            }
            ListItem(
                headlineContent = { Text("Demo: Offline simulieren") },
                supportingContent = { Text("Alle Demo-Anfragen schlagen mit „offline“ fehl") },
                trailingContent = { Switch(checked = offline, onCheckedChange = { demo.simulateOffline.value = it }) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
            )
            if (sessionState is SessionState.SignedIn) {
                OutlinedButton(
                    enabled = !probing,
                    onClick = {
                        probing = true
                        scope.launch {
                            probeResults = runCatching { runProbes(api, session, tokens, locale.locale()) }
                                .getOrElse { listOf("Abbruch" to (it::class.simpleName ?: "Fehler")) }
                            probing = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (probing) "Teste Endpunkte …" else "Endpunkte testen (nur lesend)") }
                probeResults?.let { results ->
                    Column(Modifier.padding(vertical = 8.dp)) { results.forEach { (label, r) -> Mono("$r  $label") } }
                }
            }
            val context = LocalContext.current
            val prefs = koinInject<dev.emil.hikari.core.data.prefs.HikariPreferences>()
            val appSettings by prefs.settings.collectAsStateWithLifecycle(initialValue = null)
            OutlinedButton(
                onClick = {
                    val episode = dev.emil.hikari.core.data.demo.DemoContent.episodes("DEMO-S00-T1").first()
                    dev.emil.hikari.ui.player.PlayerActivity.start(context, episode, null, null)
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Demo-Folge abspielen (Tears of Steel)") }
            OutlinedButton(
                onClick = { dev.emil.hikari.ui.player.PlayerActivity.startWidevineTest(context) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Widevine-Test abspielen (ohne Account)") }
            ListItem(
                headlineContent = { Text("Widevine L3 erzwingen") },
                supportingContent = { Text("Vergleich der angebotenen Auflösungen L1 vs. L3 (gilt ab nächstem Player-Start)") },
                trailingContent = {
                    Switch(
                        checked = appSettings?.debugForceL3 == true,
                        onCheckedChange = { v -> scope.launch { prefs.setDebugForceL3(v) } },
                    )
                },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
            )
            DebugToggle(
                "Messmodus (kein Sync)",
                "Kein Fortschritts-Sync (weder lokal noch Crunchyroll, kein Keepalive-Playhead) und kein AniList-Sync – für die L3-Messung",
                appSettings?.debugMeasureMode == true,
            ) { v -> scope.launch { prefs.setDebugMeasureMode(v) } }
            DebugToggle(
                "Akku niedrig simulieren",
                "Tut so, als wäre der Akku bei 10 % (Upscaling-Abschaltung testen)",
                appSettings?.debugSimulateLowBattery == true,
            ) { v -> scope.launch { prefs.setDebugSimulateLowBattery(v) } }
            DebugToggle(
                "Überhitzung simulieren",
                "Tut so, als wäre der Thermal-Status CRITICAL",
                appSettings?.debugSimulateHot == true,
            ) { v -> scope.launch { prefs.setDebugSimulateHot(v) } }
            Text(
                "L3-Höchstauflösung (gemessen): ${appSettings?.l3MaxHeight?.takeIf { it > 0 }?.let { "${it}p" } ?: "unbekannt"}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Button(onClick = onOpenApiShapes, modifier = Modifier.fillMaxWidth()) { Text("API-Struktur anzeigen") }
        }
    }

    @Composable
    private fun DebugToggle(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        ListItem(
            headlineContent = { Text(title) },
            supportingContent = { Text(desc) },
            trailingContent = { Switch(checked = checked, onCheckedChange = onChange) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        )
    }

    @Composable
    private fun OverrideForm(creds: ClientProfileRepository) {
        val scope = rememberCoroutineScope()
        var id by remember { mutableStateOf("") }
        var secret by remember { mutableStateOf("") }
        var version by remember { mutableStateOf("") }
        var code by remember { mutableStateOf("") }
        LaunchedEffect(Unit) {
            creds.currentOverride()?.let { id = it.clientId; secret = it.clientSecret; version = it.version; code = it.versionCode }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(id, { id = it.trim() }, label = { Text("client_id") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(secret, { secret = it.trim() }, label = { Text("client_secret") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(version, { version = it.trim() }, label = { Text("version") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(code, { code = it.trim() }, label = { Text("version_code") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { scope.launch { creds.setOverride(ClientCredentials(id, secret, version, code)) } }) { Text("Speichern") }
                OutlinedButton(onClick = {
                    id = ""; secret = ""; version = ""; code = ""
                    scope.launch { creds.setOverride(null) }
                }) { Text("Entfernen") }
            }
            Text(
                "Gilt nur für neue Anmeldungen. Wird verschlüsselt gespeichert.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    @Composable
    override fun PlayerOverlay(stats: dev.emil.hikari.ui.player.PlayerStats, modifier: Modifier) {
        Surface(
            color = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.6f),
            contentColor = androidx.compose.ui.graphics.Color.White,
            shape = RoundedCornerShape(12.dp),
            modifier = modifier,
        ) {
            Column(Modifier.padding(10.dp)) {
                Mono("Auflösung  ${stats.resolution}  ${stats.bitrateKbps} kbit/s")
                Mono("Video      ${stats.videoCodec}")
                Mono("Audio      ${stats.audioCodec}")
                Mono("Puffer     ${stats.bufferMs / 1000.0} s")
                Mono("Widevine   System ${stats.widevineSystem} · aktiv ${stats.widevineActive}")
                Mono("Angeboten  ${stats.offeredHeights.joinToString { "${it}p" }.ifEmpty { "–" }}")
                Mono("Ausgabe    ${stats.output} · DRM ${stats.drm}")
                Mono("Upscaling  ${stats.upscale}")
                if (stats.upscaleSize.isNotEmpty()) Mono("Größe      ${stats.upscaleSize}")
                stats.gpuMs?.let { Mono("GPU-Zeit   ${"%.2f".format(it)} ms/Frame (glFinish, Obergrenze)") }
                Mono("Verworfen  ${stats.droppedFrames} Frames")
                if (stats.measureMode) Mono("MESSMODUS  kein Fortschritts-/AniList-Sync")
            }
        }
    }

    @Composable
    override fun ApiShapesScreen(onBack: () -> Unit) {
        val recorder = koinInject<ResponseShapeRecorder>() as RecordingShapeRecorder
        val entries by recorder.entries.collectAsStateWithLifecycle()
        val context = LocalContext.current
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text("API-Struktur") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück") } },
                actions = {
                    IconButton(onClick = { copy(context, recorder.export()) }) { Icon(Icons.Rounded.ContentCopy, "Alles kopieren") }
                    IconButton(onClick = recorder::clear) { Icon(Icons.Rounded.DeleteSweep, "Leeren") }
                },
            )
            Text(
                "Nur Schlüssel und Typen der letzten Antworten. Keine Werte, Header, Tokens oder Query-Parameter; " +
                    "IDs in Pfaden und Schlüsseln sind ersetzt. Auth-Antworten werden nie aufgezeichnet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (entries.isEmpty()) {
                    item { Text("Noch keine Antworten aufgezeichnet. Nach dem Anmelden durch die App navigieren.") }
                }
                items(entries, key = { it.endpoint + it.atMs }) { e -> ShapeCard(e, context) }
            }
        }
    }

    @Composable
    private fun ShapeCard(e: ShapeEntry, context: Context) {
        var expanded by remember { mutableStateOf(false) }
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().animateContentSize().clickable { expanded = !expanded },
        ) {
            Column(Modifier.padding(12.dp)) {
                Row {
                    Text(e.endpoint, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Text("HTTP ${e.status}", style = MaterialTheme.typography.labelMedium)
                }
                Text("${e.shape.size} Felder · ${DateFormat.format("HH:mm:ss", e.atMs)}", style = MaterialTheme.typography.bodySmall)
                if (expanded) {
                    Spacer(Modifier.height(8.dp))
                    Column(Modifier.horizontalScroll(rememberScrollState())) {
                        e.shape.forEach { Mono(it) }
                    }
                    OutlinedButton(onClick = { copy(context, "# ${e.endpoint}\n" + e.shape.joinToString("\n")) }) { Text("Kopieren") }
                }
            }
        }
    }

    @Composable
    private fun Mono(text: String) {
        Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
    }

    private fun copy(context: Context, text: String) {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("API-Struktur", text))
    }
}

/** Debug only: override the built-in AniList client ID (BuildConfig from local.properties). */
@Composable
private fun AniListClientOverride() {
    val service = koinInject<dev.emil.hikari.core.data.anilist.AniListService>()
    val scope = rememberCoroutineScope()
    var value by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { value = service.clientId() }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("AniList-Client-ID (Override)", style = MaterialTheme.typography.titleSmall)
            Text("BuildConfig: ${if (dev.emil.hikari.BuildConfig.ANILIST_CLIENT_ID.isBlank()) "leer" else "gesetzt"}", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = value,
                onValueChange = { v ->
                    value = v.filter { it.isDigit() }.take(12)
                    scope.launch { service.setClientId(value) }
                },
                singleLine = true,
                label = { Text("Leer = Vorgabe aus BuildConfig") },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

