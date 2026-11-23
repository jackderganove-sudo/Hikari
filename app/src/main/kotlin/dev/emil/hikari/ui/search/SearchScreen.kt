package dev.emil.hikari.ui.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.emil.hikari.R
import dev.emil.hikari.core.data.repository.CatalogRepository
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.owner
import dev.emil.hikari.core.model.SeriesSummary
import dev.emil.hikari.ui.components.EmptyState
import dev.emil.hikari.ui.components.ErrorInfo
import dev.emil.hikari.ui.components.ErrorState
import dev.emil.hikari.ui.components.PosterCard
import dev.emil.hikari.ui.components.hikariGlow
import dev.emil.hikari.ui.components.staggeredEntrance
import dev.emil.hikari.ui.home.toRoute
import dev.emil.hikari.ui.nav.DetailRoute
import dev.emil.hikari.ui.theme.LocalHikariMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import org.koin.compose.viewmodel.koinViewModel

sealed interface SearchUiState {
    data object Idle : SearchUiState
    data class Loading(val previous: List<SeriesSummary>) : SearchUiState
    data class Results(val query: String, val items: List<SeriesSummary>) : SearchUiState
    data class NoResults(val query: String) : SearchUiState
    data class Error(val info: ErrorInfo) : SearchUiState
}

class SearchViewModel(
    private val repo: CatalogRepository,
    private val saved: SavedStateHandle,
    session: SessionManager,
) : ViewModel() {
    val query: StateFlow<String> = saved.getStateFlow(KEY, "")
    private val retry = MutableStateFlow(0)
    private var lastResults: List<SeriesSummary> = emptyList()

    /** Debounced; `transformLatest` cancels stale requests so older answers never win. */
    val state: StateFlow<SearchUiState> =
        combine(
            query.map { it.trim() }.distinctUntilChanged().debounce { if (it.isEmpty()) 0 else 300 },
            retry,
            session.state.map { it.owner }.distinctUntilChanged(),
        ) { q, _, _ -> q }
            .transformLatest { q ->
                if (q.isEmpty()) {
                    lastResults = emptyList()
                    emit(SearchUiState.Idle)
                    return@transformLatest
                }
                emit(SearchUiState.Loading(lastResults))
                val result = try {
                    val items = repo.search(q)
                    lastResults = items
                    if (items.isEmpty()) SearchUiState.NoResults(q) else SearchUiState.Results(q, items)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    SearchUiState.Error(ErrorInfo.from(e))
                }
                emit(result)
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUiState.Idle)

    fun onQueryChange(q: String) {
        saved[KEY] = q.take(100)
    }

    fun retry() {
        retry.value++
    }

    private companion object {
        const val KEY = "query"
    }
}

@Composable
fun SearchScreen(onOpenSeries: (DetailRoute) -> Unit, vm: SearchViewModel = koinViewModel()) {
    val query by vm.query.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val motion = LocalHikariMotion.current
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        OutlinedTextField(
            value = query,
            onValueChange = vm::onQueryChange,
            placeholder = { Text(stringResource(R.string.search_hint)) },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = {
                AnimatedVisibility(
                    visible = query.isNotEmpty(),
                    enter = scaleIn(motion.spatial()) + fadeIn(motion.effects()),
                    exit = scaleOut(motion.spatial()) + fadeOut(motion.effects()),
                ) {
                    IconButton(onClick = { vm.onQueryChange("") }) {
                        Icon(Icons.Rounded.Close, stringResource(R.string.search_clear))
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(50),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .hikariGlow(RoundedCornerShape(50), active = focused, radius = 14.dp)
                .onFocusChanged { focused = it.isFocused },
        )

        Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
            if (state is SearchUiState.Loading) {
                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            }
        }

        val items = when (val s = state) {
            is SearchUiState.Results -> s.items
            is SearchUiState.Loading -> s.previous
            else -> emptyList()
        }
        Box(Modifier.fillMaxSize()) {
            when (val s = state) {
                SearchUiState.Idle -> EmptyState(stringResource(R.string.search_start), Modifier.align(Alignment.Center))
                is SearchUiState.NoResults -> EmptyState(stringResource(R.string.search_no_results, s.query), Modifier.align(Alignment.Center))
                is SearchUiState.Error -> ErrorState(s.info, vm::retry, Modifier.align(Alignment.Center))
                else -> Unit
            }
            if (items.isNotEmpty()) {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(118.dp),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(items, key = { _, s -> s.id }) { i, series ->
                        val sharedKey = "cover-search-${series.id}"
                        PosterCard(
                            series,
                            sharedKey = sharedKey,
                            width = null,
                            onClick = { onOpenSeries(series.toRoute(sharedKey)) },
                            modifier = Modifier.animateItem().staggeredEntrance(i),
                        )
                    }
                }
            }
        }
    }
}
