package dev.emil.hikari.ui.detail

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.materialkolor.ktx.themeColorOrNull
import dev.emil.hikari.core.data.repository.CatalogRepository
import dev.emil.hikari.core.data.repository.EpisodeList
import dev.emil.hikari.core.data.repository.SeriesPage
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.owner
import dev.emil.hikari.ui.components.UiState
import dev.emil.hikari.ui.components.toUiState
import dev.emil.hikari.ui.nav.DetailRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface DetailEvent {
    data object WatchlistFailed : DetailEvent
    data class Play(val episode: dev.emil.hikari.core.model.Episode, val playhead: dev.emil.hikari.core.model.Playhead?, val coverSeed: Int?) : DetailEvent
}

class DetailViewModel(
    private val repo: CatalogRepository,
    saved: SavedStateHandle,
    session: SessionManager,
    private val aniListService: dev.emil.hikari.core.data.anilist.AniListService,
) : ViewModel() {
    val route: DetailRoute = saved.toRoute<DetailRoute>()
    private val seriesId = route.seriesId

    private val reload = MutableStateFlow(0)
    private val reloadEpisodes = MutableStateFlow(0)
    private val owner = session.state.map { it.owner }.filterNotNull().distinctUntilChanged()

    private val _selectedSeason = MutableStateFlow<String?>(null)
    val selectedSeason: StateFlow<String?> = _selectedSeason.asStateFlow()

    /** Optimistic watchlist value while a mutation is in flight (null = use server value). */
    private val optimisticWatchlist = MutableStateFlow<Boolean?>(null)
    private val _watchlistBusy = MutableStateFlow(false)
    val watchlistBusy: StateFlow<Boolean> = _watchlistBusy.asStateFlow()

    private val _coverSeed = MutableStateFlow<Int?>(null)
    val coverSeed: StateFlow<Int?> = _coverSeed.asStateFlow()

    private val events = Channel<DetailEvent>(Channel.BUFFERED)
    val eventFlow = events.receiveAsFlow()

    val page: StateFlow<UiState<SeriesPage>> =
        combine(owner, reload) { o, _ -> o }
            .flatMapLatest { o ->
                repo.series(seriesId)
                    .map { if (it.owner == o) it.toUiState() else UiState.Loading }
                    .onStart { emit(UiState.Loading) }
            }
            .onEach { state -> if (state is UiState.Content) ensureSeasonSelected(state.value) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState.Loading)

    val inWatchlist: StateFlow<Boolean> =
        combine(page, optimisticWatchlist) { p, opt -> opt ?: ((p as? UiState.Content)?.value?.inWatchlist ?: false) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val episodes: StateFlow<UiState<EpisodeList>> =
        combine(_selectedSeason, reloadEpisodes, owner) { s, _, o -> s to o }
            .flatMapLatest { (seasonId, o) ->
                if (seasonId == null) flowOf(UiState.Loading)
                else repo.episodes(seriesId, seasonId)
                    .map { if (it.owner == o) it.toUiState { list -> list.episodes.isEmpty() } else UiState.Loading }
                    .onStart { emit(UiState.Loading) }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState.Loading)

    /** AniList badge + mapping sheet for the selected season (hidden without a connection). */
    val aniList = dev.emil.hikari.ui.anilist.AniListSeasonController(aniListService, viewModelScope)

    init {
        viewModelScope.launch { _coverSeed.value = runCatching { repo.coverColor(seriesId) }.getOrNull() }
        viewModelScope.launch {
            combine(aniListService.connection, page, _selectedSeason, episodes) { c, p, s, e ->
                val content = (p as? UiState.Content)?.value
                val season = content?.seasons?.firstOrNull { it.id == s }
                val eps = (e as? UiState.Content)?.value?.episodes?.takeIf { list -> list.all { it.seasonId.isBlank() || it.seasonId == s } }
                AniListKey(c, content?.detail?.summary?.title ?: route.title, season, eps)
            }.distinctUntilChanged().collect { k -> aniList.bind(k.connection, seriesId, k.title, k.season, k.episodes) }
        }
    }

    private data class AniListKey(
        val connection: dev.emil.hikari.core.data.anilist.AniListConnection,
        val title: String,
        val season: dev.emil.hikari.core.model.Season?,
        val episodes: List<dev.emil.hikari.core.model.Episode>?,
    )

    /** "AniList neu verbinden" on the badge: start the login right away. */
    suspend fun aniListLoginUrl(): String? = aniListService.beginLogin()

    private suspend fun ensureSeasonSelected(page: SeriesPage) {
        if (_selectedSeason.value != null || page.seasons.isEmpty()) return
        val requested = route.seasonId?.takeIf { id -> page.seasons.any { it.id == id } }
        val remembered = runCatching { repo.lastSeason(seriesId) }.getOrNull()
        _selectedSeason.value = requested
            ?: page.seasons.firstOrNull { it.id == remembered }?.id
            ?: page.seasons.first().id
    }

    fun selectSeason(id: String) {
        if (_selectedSeason.value == id) return
        _selectedSeason.value = id
        viewModelScope.launch { runCatching { repo.saveLastSeason(seriesId, id) } }
    }

    fun toggleWatchlist() {
        if (_watchlistBusy.value) return
        val target = !inWatchlist.value
        optimisticWatchlist.value = target
        _watchlistBusy.value = true
        viewModelScope.launch {
            try {
                repo.setInWatchlist(seriesId, target)
                // keep the confirmed value until the page reloads with it
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                optimisticWatchlist.value = !target
                events.send(DetailEvent.WatchlistFailed)
            } finally {
                _watchlistBusy.value = false
            }
        }
    }

    fun onEpisodeClick(episode: dev.emil.hikari.core.model.Episode) {
        val playhead = (episodes.value as? UiState.Content)?.value?.playheads?.get(episode.id)
        val seriesTitle = (page.value as? UiState.Content)?.value?.detail?.summary?.title
        val ep = if (episode.seriesTitle.isBlank() && seriesTitle != null) episode.copy(seriesTitle = seriesTitle) else episode
        viewModelScope.launch { events.send(DetailEvent.Play(ep, playhead, _coverSeed.value)) }
    }

    /** Called with the decoded cover; extracts a seed colour once and caches it per owner. */
    fun onCoverBitmap(bitmap: Bitmap) {
        if (_coverSeed.value != null) return
        viewModelScope.launch {
            val seed = withContext(Dispatchers.Default) {
                runCatching { bitmap.asImageBitmap().themeColorOrNull()?.toArgb() }.getOrNull()
            } ?: return@launch
            _coverSeed.value = seed
            runCatching { repo.saveCoverColor(seriesId, seed) }
        }
    }

    fun retry() {
        reload.value++
    }

    fun retryEpisodes() {
        reloadEpisodes.value++
    }
}
