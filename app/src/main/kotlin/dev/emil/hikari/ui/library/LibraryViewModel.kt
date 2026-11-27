package dev.emil.hikari.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.data.library.LibraryHistoryEntry
import dev.emil.hikari.core.data.library.LibraryLogic
import dev.emil.hikari.core.data.library.LibraryRepository
import dev.emil.hikari.core.data.library.LibraryWatchlistItem
import dev.emil.hikari.core.data.library.WatchedSeries
import dev.emil.hikari.core.data.repository.Snapshot
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.SessionState
import dev.emil.hikari.core.data.session.owner
import dev.emil.hikari.ui.components.UiState
import dev.emil.hikari.ui.components.toUiState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class LibraryTab { Watchlist, History, Watched }

class LibraryViewModel(
    private val library: LibraryRepository,
    private val session: SessionManager,
) : ViewModel() {
    private val _tab = MutableStateFlow(LibraryTab.Watchlist)
    val tab: StateFlow<LibraryTab> = _tab.asStateFlow()

    private val reloadWatchlist = MutableStateFlow(0)
    private val reloadHistory = MutableStateFlow(0)
    private val owner = session.state.map { it.owner }.filterNotNull().distinctUntilChanged()

    private val watchlistSnapshots: Flow<Snapshot<List<LibraryWatchlistItem>>?> =
        combine(owner, reloadWatchlist) { o, _ -> o }.flatMapLatest { o ->
            library.watchlist().map { if (it.owner == o) it else null }.onStart { emit(null) }
        }

    /** Hidden while the undo window runs and after the service confirmed the removal. */
    val watchlist: StateFlow<UiState<List<LibraryWatchlistItem>>> =
        combine(watchlistSnapshots, library.pendingRemovals, library.removedConfirmed) { snap, pending, removed ->
            snap?.let { s ->
                Snapshot(s.value?.filterNot { it.series.id in pending || it.series.id in removed }, s.refreshing, s.error, s.owner).toUiState { it.isEmpty() }
            } ?: UiState.Loading
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState.Loading)

    private val historySnapshots: StateFlow<Snapshot<dev.emil.hikari.core.data.library.LibraryHistory>?> =
        combine(owner, reloadHistory) { o, _ -> o }.flatMapLatest { o ->
            library.history().map { if (it.owner == o) it else null }.onStart { emit(null) }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** PIN-protected profile whose token has no PIN validation yet: history stays hidden. */
    val pinRequired: StateFlow<Boolean> = historySnapshots.map { it?.error is ApiException.ProfilePinRequired }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val history: StateFlow<UiState<List<LibraryHistoryEntry>>> = historySnapshots.map { snap ->
        snap?.let { s -> Snapshot(s.value?.entries, s.refreshing, s.error, s.owner).toUiState { it.isEmpty() } } ?: UiState.Loading
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState.Loading)

    val watched: StateFlow<UiState<List<WatchedSeries>>> = historySnapshots.map { snap ->
        snap?.let { s -> Snapshot(s.value?.let { h -> LibraryLogic.groupBySeries(h.entries, h.episodeCounts) }, s.refreshing, s.error, s.owner).toUiState { it.isEmpty() } } ?: UiState.Loading
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState.Loading)

    val removalErrors: SharedFlow<String> = library.removalErrors

    fun selectTab(tab: LibraryTab) {
        _tab.value = tab
    }

    fun refresh() {
        if (_tab.value == LibraryTab.Watchlist) reloadWatchlist.value++ else reloadHistory.value++
    }

    fun retryAll() {
        reloadWatchlist.value++
        reloadHistory.value++
    }

    /** Swipe: hide now, DELETE after the undo window (see [LibraryRepository.scheduleRemoval]). */
    fun remove(item: LibraryWatchlistItem): Boolean = library.scheduleRemoval(item.series.id)

    fun undo(item: LibraryWatchlistItem) = library.undoRemoval(item.series.id)

    fun enterPin() {
        val profile = (session.state.value as? SessionState.SignedIn)?.profile ?: return
        viewModelScope.launch {
            session.requestPin(profile)
            // back from the PIN pad the history loads again with the validated token
            reloadHistory.value++
        }
    }

    fun onResume() {
        // the player may have changed positions since the list was loaded
        if (historySnapshots.value != null) reloadHistory.value++
    }
}
