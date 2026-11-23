package dev.emil.hikari.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.emil.hikari.core.data.repository.CatalogRepository
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.owner
import dev.emil.hikari.core.model.HomeFeed
import dev.emil.hikari.ui.components.UiState
import dev.emil.hikari.ui.components.toUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

class HomeViewModel(
    private val repo: CatalogRepository,
    session: SessionManager,
) : ViewModel() {
    private val reload = MutableStateFlow(0)

    /** Re-subscribes on owner change (profile switch) so nothing of the old owner remains. */
    val state: StateFlow<UiState<HomeFeed>> =
        combine(session.state.map { it.owner }.filterNotNull().distinctUntilChanged(), reload) { owner, n -> owner to n }
            .flatMapLatest { (owner, _) ->
                repo.home()
                    .map { snap -> if (snap.owner == owner) snap.toUiState { it.isEmpty } else UiState.Loading }
                    .onStart { emit(UiState.Loading) }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState.Loading)

    fun refresh() {
        reload.value++
    }
}
