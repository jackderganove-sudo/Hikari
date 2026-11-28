package dev.emil.hikari.ui.about

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.emil.hikari.R
import dev.emil.hikari.ui.anilist.openAniListLogin

/** One third-party component shipped in the APK. */
data class License(
    val name: String,
    val version: String,
    val license: String,
    val how: String,
    val url: String,
    val asset: String,
    /** Extra note shown prominently (FriBidi: dynamic linking). */
    val note: String? = null,
)

val SHIPPED_LICENSES = listOf(
    License(
        "FriBidi", "1.0.16 (68162ba)", "LGPL-2.1",
        "Dynamisch gelinkt: eigene Bibliothek libfribidi.so im APK, von libass.so zur Laufzeit geladen.",
        "https://github.com/fribidi/fribidi", "licenses/fribidi-LGPL-2.1.txt",
        note = "FriBidi ist nicht statisch eingebunden, sondern liegt als eigene, austauschbare libfribidi.so " +
            "(öffentliche FriBidi-API) neben libass.so. Quellcode der verwendeten Version: github.com/fribidi/fribidi " +
            "(Commit 68162ba); Build-Skripte: libass-native/ im Hikari-Quellcode und github.com/peerless2012/libass-cmake.",
    ),
    License("libass", "0.17.4 (bbb3c7f)", "ISC", "Statisch in libass.so", "https://github.com/libass/libass", "licenses/libass-ISC.txt"),
    License("FreeType", "2.13.3 (42608f7)", "FreeType License (FTL)", "Statisch in libass.so", "https://freetype.org", "licenses/freetype-FTL.txt"),
    License("HarfBuzz", "c3fcbff", "MIT („Old MIT“)", "Statisch in libass.so", "https://github.com/harfbuzz/harfbuzz", "licenses/harfbuzz-MIT.txt"),
    License("fontconfig", "daa175d", "MIT-artig (HPND)", "Statisch in libass.so", "https://gitlab.freedesktop.org/fontconfig/fontconfig", "licenses/fontconfig.txt"),
    License("Expat", "2.7.1 (f9a3eeb)", "MIT", "Statisch in libass.so", "https://github.com/libexpat/libexpat", "licenses/expat-MIT.txt"),
    License("libunibreak", "6.1 (304585d)", "zlib", "Statisch in libass.so", "https://github.com/adah1972/libunibreak", "licenses/libunibreak-zlib.txt"),
    License("libass-android (ass-kt, ass-media)", "0.5.1", "MIT", "Quellcode in Hikari übernommen (libass-native)", "https://github.com/peerless2012/libass-android", "licenses/libass-android-MIT.txt"),
    License("libass-cmake", "d3f00a4", "MIT", "Build-Skripte der nativen Bibliotheken", "https://github.com/peerless2012/libass-cmake", "licenses/libass-cmake-MIT.txt"),
    License("Anime4K", "v4 (CNN x2 S/M)", "MIT", "Shader unverändert in assets/shaders/anime4k", "https://github.com/bloc97/Anime4K", "licenses/anime4k-MIT.txt"),
    License("AMD FidelityFX FSR 1", "1.0", "MIT", "EASU + RCAS nach GLSL ES portiert (assets/shaders/fsr)", "https://github.com/GPUOpen-Effects/FidelityFX-FSR", "licenses/amd-fsr1-MIT.txt"),
)

@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(16.dp)) {
        item {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
            Text(stringResource(R.string.licenses_title), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(vertical = 8.dp))
            Text(stringResource(R.string.licenses_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
        }
        items(SHIPPED_LICENSES, key = { it.name }) { l ->
            var open by rememberSaveable(l.name) { mutableStateOf(false) }
            val text = remember(l.asset, open) { if (open) runCatching { context.assets.open(l.asset).bufferedReader().use { it.readText() } }.getOrDefault("") else "" }
            Surface(
                onClick = { open = !open },
                shape = RoundedCornerShape(20.dp),
                color = if (l.note != null) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("${l.name} · ${l.version}", style = MaterialTheme.typography.titleSmall)
                    Text(l.license, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    Text(l.how, style = MaterialTheme.typography.bodySmall)
                    l.note?.let { Spacer(Modifier.height(6.dp)); Text(it, style = MaterialTheme.typography.bodyMedium) }
                    TextButton(onClick = { openAniListLogin(context, l.url) }) { Text(stringResource(R.string.licenses_source)) }
                    AnimatedVisibility(open) {
                        Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
                    }
                }
            }
        }
    }
}
