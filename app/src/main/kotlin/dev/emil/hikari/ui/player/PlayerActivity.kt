package dev.emil.hikari.ui.player

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import dev.emil.hikari.R
import dev.emil.hikari.core.api.HikariJson
import dev.emil.hikari.core.data.playback.DemoPlayback
import dev.emil.hikari.core.data.prefs.HikariPreferences
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.SessionState
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.Playhead
import dev.emil.hikari.ui.pin.PinLockScreen
import dev.emil.hikari.ui.theme.CoverTheme
import dev.emil.hikari.ui.theme.HikariTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf

/**
 * Full-screen player in its own task: PiP, immersive mode and landscape only affect playback.
 * Leaving without PiP (home, screen off) saves progress and releases the stream lease; closing
 * the PiP window does the same.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    private val args: PlayerArgs by lazy { readArgs(intent) }
    private val vm: PlayerViewModel by viewModel { parametersOf(args) }
    private val prefs: HikariPreferences by inject()
    private val session: SessionManager by inject()
    private var mediaSession: MediaSession? = null
    private var inPip by mutableStateOf(false)

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(EXTRA_ACTION, 0)) {
                ACTION_TOGGLE -> vm.togglePlay()
                ACTION_BACK -> vm.seekBy(-10)
                ACTION_FWD -> vm.seekBy(10)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.setBackgroundDrawableResource(android.R.color.black)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // use the area next to the notch in landscape
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()

        mediaSession = MediaSession.Builder(this, vm.player).setId("hikari-player").build()
        ContextCompat.registerReceiver(this, pipReceiver, IntentFilter(PIP_BROADCAST), ContextCompat.RECEIVER_NOT_EXPORTED)

        lifecycleScope.launch {
            vm.state.map { Triple(it.isPlaying, it.videoAspect, it.phase) }.distinctUntilChanged().collect { (playing, aspect, _) ->
                updatePipParams(playing, aspect)
            }
        }

        setContent {
            val settings by prefs.settings.collectAsStateWithLifecycle(initialValue = null)
            val sessionState by session.state.collectAsStateWithLifecycle()
            val current = settings ?: return@setContent
            HikariTheme(current) {
                CoverTheme(args.coverSeed?.let { Color(it) }) {
                    val lock = sessionState as? SessionState.PinRequired
                    if (lock != null && !inPip) {
                        PinLockScreen(lock)
                    } else {
                        PlayerScreen(
                            vm = vm,
                            isInPip = inPip,
                            onClose = { finish() },
                            onEnterPip = ::enterPip,
                        )
                    }
                }
            }
        }
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // ---- picture in picture ----

    private fun pipParams(playing: Boolean, aspect: Float): PictureInPictureParams {
        val ratio = aspect.coerceIn(1f / 2.39f, 2.39f)
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
            .setActions(
                listOf(
                    action(ACTION_BACK, R.drawable.ic_pip_replay10, R.string.player_back10),
                    if (playing) action(ACTION_TOGGLE, R.drawable.ic_pip_pause, R.string.player_pause)
                    else action(ACTION_TOGGLE, R.drawable.ic_pip_play, R.string.player_play),
                    action(ACTION_FWD, R.drawable.ic_pip_forward10, R.string.player_fwd10),
                ),
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(playing).setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun action(id: Int, icon: Int, title: Int): RemoteAction {
        val intent = Intent(PIP_BROADCAST).setPackage(packageName).putExtra(EXTRA_ACTION, id)
        val pi = PendingIntent.getBroadcast(this, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = getString(title)
        return RemoteAction(Icon.createWithResource(this, icon), text, text, pi)
    }

    private fun updatePipParams(playing: Boolean, aspect: Float) {
        runCatching { setPictureInPictureParams(pipParams(playing, aspect)) }
    }

    private fun enterPip() {
        val s = vm.state.value
        runCatching { enterPictureInPictureMode(pipParams(s.isPlaying, s.videoAspect)) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // before Android 12 there is no auto-enter
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && vm.state.value.isPlaying) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        // PiP window closed by the user: the activity is only "created" now → end playback
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            finish()
        }
    }

    // ---- lifecycle: lease + progress ----

    override fun onStart() {
        super.onStart()
        vm.onForeground()
    }

    override fun onStop() {
        super.onStop()
        // PiP keeps playing with its lease; everything else releases it
        if (!isInPictureInPictureMode) vm.onBackground()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(pipReceiver) }
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_EPISODE = "episode"
        private const val EXTRA_PLAYHEAD = "playhead"
        private const val EXTRA_SEED = "seed"
        private const val PIP_BROADCAST = "dev.emil.hikari.PIP_ACTION"
        private const val EXTRA_ACTION = "action"
        private const val ACTION_TOGGLE = 1
        private const val ACTION_BACK = 2
        private const val ACTION_FWD = 3

        fun start(context: Context, episode: Episode, accountPlayhead: Playhead?, coverSeed: Int?) {
            val intent = Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_EPISODE, HikariJson.encodeToString(Episode.serializer(), episode))
                .putExtra(EXTRA_PLAYHEAD, accountPlayhead?.let { HikariJson.encodeToString(Playhead.serializer(), it) })
            coverSeed?.let { intent.putExtra(EXTRA_SEED, it) }
            context.startActivity(intent)
        }

        /** Debug: encrypted Tears of Steel via the Widevine UAT proxy (DRM path without account). */
        fun startWidevineTest(context: Context) = start(context, DemoPlayback.testEpisode, null, null)

        private fun readArgs(intent: Intent): PlayerArgs {
            val episode = intent.getStringExtra(EXTRA_EPISODE)
                ?.let { runCatching { HikariJson.decodeFromString(Episode.serializer(), it) }.getOrNull() }
                ?: DemoPlayback.testEpisode
            val playhead = intent.getStringExtra(EXTRA_PLAYHEAD)
                ?.let { runCatching { HikariJson.decodeFromString(Playhead.serializer(), it) }.getOrNull() }
            val seed = if (intent.hasExtra(EXTRA_SEED)) intent.getIntExtra(EXTRA_SEED, 0) else null
            return PlayerArgs(episode, playhead, seed)
        }
    }
}
