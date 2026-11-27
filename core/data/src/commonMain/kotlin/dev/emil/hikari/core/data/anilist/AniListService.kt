package dev.emil.hikari.core.data.anilist

import dev.emil.hikari.core.data.library.LibraryHistoryEntry
import dev.emil.hikari.core.data.library.LibraryLogic
import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.api.HikariJson
import dev.emil.hikari.core.api.anilist.AniListApi
import dev.emil.hikari.core.api.anilist.AniListEntry
import dev.emil.hikari.core.api.anilist.AniListException
import dev.emil.hikari.core.api.anilist.AniListMedia
import dev.emil.hikari.core.api.anilist.AniListStatus
import dev.emil.hikari.core.api.anilist.AniListToken
import dev.emil.hikari.core.data.cache.AniListDao
import dev.emil.hikari.core.data.cache.AniListMappingEntity
import dev.emil.hikari.core.data.cache.AniListQueueEntity
import dev.emil.hikari.core.data.platform.SecretStore
import dev.emil.hikari.core.data.prefs.HikariPreferences
import dev.emil.hikari.core.data.repository.CatalogRepository
import dev.emil.hikari.core.data.session.Owner
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.owner
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.Season
import kotlin.random.Random
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

enum class AniListSyncMode { Auto, Ask, Off }

sealed interface AniListConnection {
    data object Disconnected : AniListConnection
    data class Connected(val userName: String, val expiresAtMs: Long?, val avatarUrl: String? = null) : AniListConnection
    /** Token expired or rejected: writes pause, the queue is kept until the next login. */
    data object NeedsReconnect : AniListConnection
}

/** Result of a playback event for the player UI. */
sealed interface AniListAction {
    data object None : AniListAction
    data object Queued : AniListAction
    /** "Folge X bei AniList eintragen?" (mode Ask). */
    data class AskSync(val mediaId: Int, val title: String, val episode: Int, val plan: SyncPlan.Save) : AniListAction
    /** "Als Rewatch eintragen?" (completed entry restarted at episode 1). */
    data class AskRewatch(val mediaId: Int, val title: String) : AniListAction
}

data class PendingMapping(val seriesId: String, val seasonId: String, val seriesTitle: String, val mediaTitle: String)

data class MappingSummary(val mapped: Int, val pending: List<PendingMapping>, val unmapped: Int)

data class SeasonMapping(
    val seasonId: String,
    val media: AniListMedia?,
    val confidence: Double,
    /** auto | confirmed | manual | pending | none */
    val source: String,
) {
    val needsConfirmation: Boolean get() = source == "pending"
    val usable: Boolean get() = media != null && source != "pending"
}

@Serializable
internal data class StoredAniListToken(val token: AniListToken, val expiresAtMs: Long?, val userName: String, val avatarUrl: String? = null)

@Serializable
internal data class StoredLoginState(val nonce: String, val ownerKey: String, val createdAtMs: Long)

/**
 * Optional AniList synchronisation, per Hikari profile (owner).
 * - Token encrypted in the Keystore-backed [SecretStore] with its expiry; on expiry/401 the
 *   connection turns into [AniListConnection.NeedsReconnect] and the queue waits.
 * - Login state (nonce) is persisted for 10 minutes and single-use, so the login survives
 *   Android killing Hikari while the browser is open.
 * - Writes go through a per-medium queue with backoff and Retry-After handling.
 */
class AniListService(
    private val api: AniListApi,
    private val secrets: SecretStore,
    private val prefs: HikariPreferences,
    private val dao: AniListDao,
    private val catalog: CatalogRepository,
    private val session: SessionManager,
    private val defaultClientId: String,
    private val clock: Clock = Clock.System,
    private val minRequestGapMs: Long = 800,
) {
    private val _connection = MutableStateFlow<AniListConnection>(AniListConnection.Disconnected)
    val connection: StateFlow<AniListConnection> = _connection.asStateFlow()
    private val queueMutex = Mutex()
    private val requestMutex = Mutex()
    private var lastRequestMs = 0L
    private val mediaCache = mutableMapOf<Int, AniListMedia>()

    private val owner: Owner? get() = session.state.value.owner?.takeIf { !it.isDemo }

    // ---- configuration ----

    suspend fun clientId(): String = prefs.getString(KEY_CLIENT_ID)?.takeIf { it.isNotBlank() } ?: defaultClientId

    suspend fun setClientId(id: String) = prefs.putString(KEY_CLIENT_ID, id.trim().takeIf { it.isNotEmpty() })

    suspend fun mode(): AniListSyncMode = owner?.let { o ->
        prefs.getScoped(o, "anilist:mode")?.let { runCatching { AniListSyncMode.valueOf(it) }.getOrNull() }
    } ?: AniListSyncMode.Auto

    suspend fun setMode(mode: AniListSyncMode) {
        owner?.let { prefs.setScoped(it, "anilist:mode", mode.name) }
    }

    // ---- connection ----

    suspend fun refreshConnection() {
        mediaCache.clear() // list entries belong to the previous profile's AniList account
        val o = owner ?: run { _connection.value = AniListConnection.Disconnected; return }
        val stored = readToken(o)
        _connection.value = when {
            stored == null -> if (secrets.read(reconnectKey(o)) != null) AniListConnection.NeedsReconnect else AniListConnection.Disconnected
            stored.expiresAtMs != null && stored.expiresAtMs <= clock.now().toEpochMilliseconds() -> AniListConnection.NeedsReconnect
            else -> AniListConnection.Connected(stored.userName, stored.expiresAtMs, stored.avatarUrl)
        }
    }

    /** Authorize URL with a fresh single-use `state`; null without client ID. */
    suspend fun beginLogin(): String? {
        val o = owner ?: return null
        val id = clientId().takeIf { it.isNotBlank() } ?: return null
        val nonce = Random.nextBytes(16).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        secrets.write(KEY_STATE, HikariJson.encodeToString(StoredLoginState.serializer(), StoredLoginState(nonce, o.key, now())).encodeToByteArray())
        return "https://anilist.co/api/v2/oauth/authorize?client_id=$id&response_type=token&state=$nonce"
    }

    sealed interface LoginResult {
        data class Success(val userName: String) : LoginResult
        data object StateMismatch : LoginResult
        data class Failed(val reason: String) : LoginResult
    }

    /** Handles the redirect fragment. The state must match, be < 10 min old and is consumed. */
    suspend fun completeLogin(redirect: AuthRedirect): LoginResult {
        val state = secrets.read(KEY_STATE)?.let {
            runCatching { HikariJson.decodeFromString(StoredLoginState.serializer(), it.decodeToString()) }.getOrNull()
        }
        secrets.delete(KEY_STATE) // single use, whatever happens
        val token = when (redirect) {
            is AuthRedirect.Token -> redirect
            is AuthRedirect.Error -> return LoginResult.Failed(redirect.error)
            AuthRedirect.Invalid -> return LoginResult.Failed("invalid")
        }
        if (state == null || token.state != state.nonce || now() - state.createdAtMs > STATE_TTL_MS) return LoginResult.StateMismatch
        val o = owner?.takeIf { it.key == state.ownerKey } ?: return LoginResult.StateMismatch
        val t = AniListToken(token.accessToken)
        return try {
            val viewer = throttled { api.viewer(t) }
            val expires = token.expiresInSeconds?.let { now() + it * 1000 }
            secrets.write(tokenKey(o), HikariJson.encodeToString(StoredAniListToken.serializer(), StoredAniListToken(t, expires, viewer.name, viewer.avatarUrl)).encodeToByteArray())
            secrets.delete(reconnectKey(o))
            _connection.value = AniListConnection.Connected(viewer.name, expires, viewer.avatarUrl)
            runCatching { flushQueue() } // queued writes continue after re-login
            LoginResult.Success(viewer.name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoginResult.Failed(e::class.simpleName ?: "error")
        }
    }

    suspend fun disconnect() {
        val o = owner ?: return
        secrets.delete(tokenKey(o))
        secrets.delete(reconnectKey(o))
        _connection.value = AniListConnection.Disconnected
    }

    // ---- mapping ----

    suspend fun storedMapping(seasonId: String): SeasonMapping? {
        val o = owner ?: return null
        val e = dao.mapping(o.key, seasonId) ?: return null
        val media = e.mediaId?.let { id -> runCatching { mediaById(id) }.getOrNull() }
        return SeasonMapping(seasonId, media, e.confidence, if (e.mediaId == null) "none" else e.source)
    }

    /** Stored mapping or a fresh automatic match (stored as auto/pending). */
    suspend fun mappingFor(seriesId: String, seriesTitle: String, season: Season, episodes: List<Episode>): SeasonMapping? {
        val o = owner ?: return null
        dao.mapping(o.key, season.id)?.let { return storedMapping(season.id) }
        val info = seasonInfo(seriesId, seriesTitle, season, episodes)
        val best = candidates(info).firstOrNull() ?: return null
        val source = when {
            best.confidence >= AniListMatcher.AUTO -> "auto"
            best.confidence >= AniListMatcher.CONFIRM -> "pending"
            else -> return null
        }
        dao.putMapping(AniListMappingEntity(o.key, season.id, seriesId, best.media.id, best.confidence, source, best.media.displayTitle, best.media.episodes, seriesTitle))
        mediaCache[best.media.id] = best.media
        return SeasonMapping(season.id, best.media, best.confidence, source)
    }

    /** Ranked candidates (search by season + series title, plus sequel/prequel relations). */
    suspend fun candidates(info: SeasonInfo, query: String? = null): List<MatchCandidate> {
        val token = currentToken()
        val queries = if (query != null) listOf(query) else listOf(info.seasonTitle, info.seriesTitle).map { AniListMatcher.normalize(it) }.filter { it.isNotBlank() }.distinct()
        val results = queries.flatMap { q -> runCatching { throttled { api.searchAnime(token, q) } }.getOrDefault(emptyList()) }
        val pool = AniListMatcher.candidatesFrom(results)
        pool.forEach { mediaCache[it.id] = it }
        return AniListMatcher.rank(info, pool)
    }

    suspend fun setMapping(seriesId: String, seasonId: String, media: AniListMedia?, source: String = "manual") {
        val o = owner ?: return
        val title = dao.mapping(o.key, seasonId)?.seriesTitle.orEmpty()
        dao.putMapping(AniListMappingEntity(o.key, seasonId, seriesId, media?.id, if (media == null) 0.0 else 1.0, source, media?.displayTitle, media?.episodes, title))
        media?.let { mediaCache[it.id] = it }
    }

    fun seasonInfo(seriesId: String, seriesTitle: String, season: Season, episodes: List<Episode>) = SeasonInfo(
        seriesId = seriesId,
        seriesTitle = seriesTitle,
        seasonTitle = season.title,
        seasonNumber = season.seasonNumber.coerceAtLeast(1),
        episodeCount = episodes.count { relativeEpisodeNumber(it, episodes) != null }.takeIf { it > 0 } ?: season.episodeCount,
        year = episodes.mapNotNull { it.airDate.take(4).toIntOrNull() }.minOrNull(),
    )

    // ---- automatic mapping of the library ----

    /** Whether AniList can be used at all (signed in with a real profile, not the demo). */
    val available: Boolean get() = owner != null

    /** Built-in client ID present (or a debug override)? */
    suspend fun isConfigured(): Boolean = clientId().isNotBlank()

    /** Counts of stored mappings for the overview "X zugeordnet, Y bitte prüfen". */
    suspend fun mappingSummary(): MappingSummary {
        val o = owner ?: return MappingSummary(0, emptyList(), 0)
        val all = dao.mappings(o.key)
        return MappingSummary(
            mapped = all.count { it.mediaId != null && it.source != "pending" },
            pending = all.filter { it.source == "pending" }.map { PendingMapping(it.seriesId, it.seasonId, it.seriesTitle, it.mediaTitle.orEmpty()) },
            unmapped = all.count { it.mediaId == null },
        )
    }

    /**
     * Maps the seasons the profile watched recently (history) and its watchlist, once after
     * connecting. Existing mappings are kept; low-confidence matches end up as "bitte prüfen".
     */
    suspend fun autoMapLibrary(maxSeries: Int = 30, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): MappingSummary {
        val o = owner ?: return MappingSummary(0, emptyList(), 0)
        val api = session.api
        val targets = linkedMapOf<String, Pair<String, String?>>() // seriesId → (title, seasonId)
        runCatching {
            val history = api.watchHistoryAll(pageSize = 100, maxPages = 2) { items -> items.map { it.episode.seriesId }.distinct().size >= maxSeries }
            LibraryLogic.dedupe(history.map { LibraryHistoryEntry(it.episode, it.playhead.positionSeconds * 1000, it.episode.durationMs, it.playhead.fullyWatched, LibraryLogic.parseDate(it.datePlayed)) })
                .filter { it.episode.seriesId.isNotBlank() }
                .forEach { e -> targets.getOrPut(e.episode.seriesId) { e.episode.seriesTitle to e.episode.seasonId } }
        }
        runCatching {
            api.watchlistAll().forEach { w -> targets.getOrPut(w.seriesId) { w.seriesTitle to w.episode?.seasonId } }
        }
        val list = targets.entries.take(maxSeries * 2)
        list.forEachIndexed { i, (seriesId, info) ->
            onProgress(i, list.size)
            if (session.state.value.owner != o) return mappingSummary() // profile switched
            runCatching {
                val page = catalog.series(seriesId).first { !it.refreshing }.value ?: return@runCatching
                val season = page.seasons.firstOrNull { it.id == info.second } ?: page.seasons.firstOrNull() ?: return@runCatching
                if (dao.mapping(o.key, season.id) != null) return@runCatching
                val episodes = catalog.episodes(seriesId, season.id).first { !it.refreshing }.value?.episodes.orEmpty()
                val title = page.detail.summary.title.ifBlank { info.first }
                if (mappingFor(seriesId, title, season, episodes) == null) {
                    // remember "nothing found" so the overview can count it (never synced)
                    dao.putMapping(AniListMappingEntity(o.key, season.id, seriesId, null, 0.0, "none", null, null, title))
                }
            }
        }
        onProgress(list.size, list.size)
        return mappingSummary()
    }

    // ---- playback events ----

    suspend fun onEpisodeStarted(episode: Episode): AniListAction = event(episode) { entry, _, ep, _ ->
        AniListSyncRules.onStarted(entry, ep)
    }

    suspend fun onEpisodeWatched(episode: Episode): AniListAction = event(episode) { entry, media, ep, _ ->
        AniListSyncRules.onWatched(entry, ep, media.episodes)
    }

    /** User confirmed an [AniListAction.AskSync]. */
    suspend fun confirm(action: AniListAction.AskSync) {
        enqueue(action.mediaId, action.plan)
        runCatching { flushQueue() }
    }

    /** User accepted "Als Rewatch eintragen?". */
    suspend fun confirmRewatch(action: AniListAction.AskRewatch) {
        enqueue(action.mediaId, AniListSyncRules.startRewatch())
        runCatching { flushQueue() }
    }

    private suspend fun event(
        episode: Episode,
        rule: (AniListEntry?, AniListMedia, Int, List<Episode>) -> SyncPlan,
    ): AniListAction {
        if (owner == null || connection.value !is AniListConnection.Connected) return AniListAction.None
        val mode = mode()
        if (mode == AniListSyncMode.Off) return AniListAction.None
        val episodes = runCatching { catalog.episodes(episode.seriesId, episode.seasonId).first { !it.refreshing }.value?.episodes }.getOrNull().orEmpty()
        val mapping = storedMapping(episode.seasonId) ?: run {
            val page = runCatching { catalog.series(episode.seriesId).first { !it.refreshing }.value }.getOrNull()
            val season = page?.seasons?.firstOrNull { it.id == episode.seasonId } ?: return AniListAction.None
            mappingFor(episode.seriesId, page.detail.summary.title, season, episodes)
        } ?: return AniListAction.None
        if (!mapping.usable) return AniListAction.None
        val rel = relativeEpisodeNumber(episode, episodes.ifEmpty { listOf(episode) }) ?: return AniListAction.None
        val (media, ep) = resolveTarget(mapping.media!!, rel) ?: return AniListAction.None
        val fresh = runCatching { mediaById(media.id, refresh = true) }.getOrDefault(media)
        return when (val plan = rule(fresh.entry, fresh, ep, episodes)) {
            SyncPlan.None -> AniListAction.None
            SyncPlan.AskRewatch -> AniListAction.AskRewatch(fresh.id, fresh.displayTitle)
            is SyncPlan.Save -> if (mode == AniListSyncMode.Ask && plan.progress != null) {
                AniListAction.AskSync(fresh.id, fresh.displayTitle, ep, plan)
            } else {
                enqueue(fresh.id, plan)
                runCatching { flushQueue() }
                AniListAction.Queued
            }
        }
    }

    // ---- queue ----

    internal suspend fun enqueue(mediaId: Int, plan: SyncPlan.Save) {
        val o = owner ?: return
        queueMutex.withLock {
            val existing = dao.queued(o.key, mediaId)?.let { q ->
                SyncPlan.Save(q.progress, q.status?.let { runCatching { AniListStatus.valueOf(it) }.getOrNull() }, q.repeat)
            }
            val merged = AniListSyncRules.merge(existing, plan)
            dao.enqueue(AniListQueueEntity(o.key, mediaId, merged.progress, merged.status?.name, merged.repeat, 0, now()))
        }
    }

    /** Sends due entries. Stops on rate limit (keeps Retry-After) or missing/expired token. */
    suspend fun flushQueue() {
        val o = owner ?: return
        val token = currentToken() ?: return
        queueMutex.withLock {
            for (item in dao.queue(o.key)) {
                if (item.nextAttemptAtMs > now()) continue
                try {
                    // never move progress backwards: compare with the live entry first
                    // auth and rate-limit errors of the live check must stop the flush, others are tolerated
                    val live = try {
                        mediaById(item.mediaId, refresh = true).entry
                    } catch (e: AniListException.Unauthorized) {
                        throw e
                    } catch (e: AniListException.RateLimited) {
                        throw e
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                    val wanted = item.status?.let { runCatching { AniListStatus.valueOf(it) }.getOrNull() }
                    // explicit rewatch start is the only case that may lower the progress
                    val rewatchStart = wanted == AniListStatus.REPEATING && live?.status == AniListStatus.COMPLETED
                    val progress = item.progress?.let { p -> if (!rewatchStart && live != null && live.progress >= p) null else p }
                    val status = wanted?.takeUnless { live?.status == AniListStatus.COMPLETED && it != AniListStatus.REPEATING }
                    if (progress != null || status != null || item.repeat != null) {
                        throttled { api.saveEntry(token, item.mediaId, progress, status, item.repeat) }
                        mediaCache.remove(item.mediaId)
                    }
                    dao.dequeue(o.key, item.mediaId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AniListException.RateLimited) {
                    dao.enqueue(item.copy(attempts = item.attempts + 1, nextAttemptAtMs = now() + e.retryAfterSeconds * 1000L))
                    return@withLock
                } catch (e: AniListException.Unauthorized) {
                    markNeedsReconnect(o)
                    return@withLock
                } catch (e: Exception) {
                    val backoff = (30_000L shl item.attempts.coerceAtMost(6)).coerceAtMost(3_600_000L)
                    dao.enqueue(item.copy(attempts = item.attempts + 1, nextAttemptAtMs = now() + backoff))
                }
            }
        }
    }

    suspend fun queueSize(): Int = owner?.let { dao.queue(it.key).size } ?: 0

    // ---- helpers ----

    /** Media incl. the user's list entry (with token) – cached unless [refresh]. */
    suspend fun mediaById(id: Int, refresh: Boolean = false): AniListMedia {
        if (!refresh) mediaCache[id]?.let { return it }
        val m = throttled { api.media(currentToken(), id) }
        mediaCache[id] = m
        return m
    }

    private suspend fun currentToken(): AniListToken? {
        val o = owner ?: return null
        val stored = readToken(o) ?: return null
        if (stored.expiresAtMs != null && stored.expiresAtMs <= now()) {
            markNeedsReconnect(o)
            return null
        }
        return stored.token
    }

    private suspend fun markNeedsReconnect(o: Owner) {
        secrets.delete(tokenKey(o))
        secrets.write(reconnectKey(o), byteArrayOf(1))
        _connection.value = AniListConnection.NeedsReconnect
    }

    private suspend fun readToken(o: Owner): StoredAniListToken? = secrets.read(tokenKey(o))?.let {
        runCatching { HikariJson.decodeFromString(StoredAniListToken.serializer(), it.decodeToString()) }.getOrNull()
    }

    /** Client-side pacing on top of the server's rate limit. */
    private suspend fun <T> throttled(block: suspend () -> T): T = requestMutex.withLock {
        val wait = lastRequestMs + minRequestGapMs - now()
        if (wait > 0) delay(wait)
        try {
            block()
        } finally {
            lastRequestMs = now()
        }
    }

    private fun now() = clock.now().toEpochMilliseconds()
    private fun tokenKey(o: Owner) = "anilist_token_" + o.key.filter { it.isLetterOrDigit() }
    private fun reconnectKey(o: Owner) = "anilist_reconnect_" + o.key.filter { it.isLetterOrDigit() }

    companion object {
        private const val KEY_CLIENT_ID = "anilist_client_id"
        private const val KEY_STATE = "anilist_login_state"
        const val STATE_TTL_MS = 10 * 60 * 1000L
    }
}
