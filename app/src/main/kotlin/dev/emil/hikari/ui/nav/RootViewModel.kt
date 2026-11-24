package dev.emil.hikari.ui.nav

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.emil.hikari.core.data.playback.ApplicationScope
import dev.emil.hikari.core.data.playback.StreamSessionController
import dev.emil.hikari.core.data.prefs.AppSettings
import dev.emil.hikari.core.data.prefs.HikariPreferences
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.SessionState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class RootViewModel(
    private val session: SessionManager,
    prefs: HikariPreferences,
    private val streams: StreamSessionController,
    private val app: ApplicationScope,
) : ViewModel() {
    val state: StateFlow<SessionState> = session.state
    val settings: StateFlow<AppSettings?> = prefs.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        viewModelScope.launch {
            if (session.state.value == SessionState.Restoring) session.restore()
            // a stream lease left behind by a killed/crashed run is released once, then forgotten
            app.scope.launch { runCatching { streams.releaseOrphan(session.tokens.session.value?.accountId) } }
        }
    }
}
