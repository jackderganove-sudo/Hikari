package dev.emil.hikari.core.data.playback

import dev.emil.hikari.core.api.playback.SoftSubtitle
import dev.emil.hikari.core.api.playback.AudioVersion
import dev.emil.hikari.core.api.playback.PlayInfo
import dev.emil.hikari.core.api.playback.PlaybackApi
import dev.emil.hikari.core.api.playback.SkipEvents
import dev.emil.hikari.core.api.playback.SkipSegment
import dev.emil.hikari.core.api.playback.SkipType
import dev.emil.hikari.core.api.playback.StreamSessionInfo
import dev.emil.hikari.core.api.playback.UpNext
import dev.emil.hikari.core.api.playback.VideoToken
import dev.emil.hikari.core.data.demo.DemoContent
import dev.emil.hikari.core.data.repository.CatalogRepository
import dev.emil.hikari.core.data.session.Owner
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.core.data.session.SessionState
import dev.emil.hikari.core.data.session.owner
import dev.emil.hikari.core.model.Episode
import dev.emil.hikari.core.model.Playhead
import kotlinx.coroutines.flow.first

/** How the license for a source is obtained. */
enum class DrmKind { None, Crunchyroll, WidevineTest }

/** Everything the player needs to start one episode. URLs already carry the lease parameters. */
data class PlaybackSource(
    val episode: Episode,
    val lease: PlayInfo,
    val manifestUrl: String,
    val hardSubs: Map<String, String>,
    val drm: DrmKind,
    val licenseUrl: String?,
) {
    val audioLocale: String get() = lease.audioLocale
    val versions: List<AudioVersion> get() = lease.versions
    val isDemo: Boolean get() = DemoPlayback.isLocal(lease.contentId)

    override fun toString(): String = "PlaybackSource(${episode.id}, drm=$drm, ${lease})"
}

/**
 * Entry point of the player into the data layer: stream lease, license, skip events, up next,
 * progress and per-profile preferences. Demo episodes and the debug Widevine test use local
 * backends, so the player code path is identical.
 */
class PlaybackService(
    private val session: SessionManager,
    private val api: PlaybackApi,
    val controller: StreamSessionController,
    val progress: ProgressRepository,
    val preferences: PlayerPreferences,
    private val catalog: CatalogRepository,
) {
    val owner: Owner? get() = session.state.value.owner

    val sessionState get() = session.state

    /** PIN-protected profile whose token still lacks PIN validation. */
    val needsProfilePin: Boolean
        get() = session.state.value !is SessionState.Demo && session.tokens.session.value?.needsProfilePin == true

    suspend fun requestPin() {
        val signedIn = session.state.value as? SessionState.SignedIn ?: return
        signedIn.profile?.let { session.requestPin(it) }
    }

    /** Opens a lease for [episode] (or one of its audio [versionGuid]s); releases the previous one first. */
    suspend fun open(episode: Episode, versionGuid: String? = null): PlaybackSource {
        if (!DemoPlayback.isLocal(episode.id)) session.ensureRemoteSession()
        val info = controller.open(versionGuid ?: episode.id)
        val drm = when {
            info.contentId == DemoPlayback.WIDEVINE_TEST_ID -> DrmKind.WidevineTest
            DemoPlayback.isLocal(info.contentId) -> DrmKind.None
            info.isDrmProtected -> DrmKind.Crunchyroll
            else -> DrmKind.None
        }
        val local = DemoPlayback.isLocal(info.contentId)
        return PlaybackSource(
            episode = episode,
            lease = info,
            manifestUrl = if (local) info.manifestUrl else api.manifestUrl(info),
            hardSubs = if (local) info.hardSubs else info.hardSubs.mapValues { (_, url) -> api.manifestUrl(info, url) },
            drm = drm,
            licenseUrl = info.drmUrl ?: if (drm == DrmKind.Crunchyroll) PlaybackApi.DEFAULT_LICENSE_URL else null,
        )
    }

    /** Crunchyroll license exchange (the Widevine test license is fetched by the app directly). */
    suspend fun license(challenge: ByteArray, source: PlaybackSource): ByteArray = api.license(challenge, source.lease)

    /** Never throws; selected audio edition first, then the original episode. */
    suspend fun skipEvents(episode: Episode, versionGuid: String?): SkipEvents {
        if (episode.id == DemoPlayback.WIDEVINE_TEST_ID) return SkipEvents.None // real film, no invented times
        if (DemoPlayback.isLocal(episode.id)) return DemoPlayback.skipEvents
        if (versionGuid != null && versionGuid != episode.id) {
            val v = runCatching { api.skipEvents(versionGuid) }.getOrDefault(SkipEvents.None)
            if (v.segments.isNotEmpty()) return v
        }
        return runCatching { api.skipEvents(episode.id) }.getOrDefault(SkipEvents.None)
    }

    /** Null = no next episode; errors are thrown so the UI can offer a retry. */
    suspend fun upNext(episode: Episode): UpNext? {
        if (DemoPlayback.isLocal(episode.id)) return DemoPlayback.next(episode)
        return api.upNext(episode.id, episode.seriesId)
    }

    /** Episodes of the same season for the in-player list. */
    suspend fun seasonEpisodes(episode: Episode): List<Episode> =
        runCatching {
            catalog.episodes(episode.seriesId, episode.seasonId).first { !it.refreshing }.value?.episodes
        }.getOrNull().orEmpty()

    /** `Authorization` header for manifest requests – only Crunchyroll hosts, never CDNs. */
    suspend fun authorizationFor(host: String): String? {
        if (!isCrunchyrollHost(host) || session.state.value is SessionState.Demo) return null
        return runCatching { "Bearer ${session.tokens.validSession().accessToken.reveal()}" }.getOrNull()
    }

    suspend fun resumePositionMs(episode: Episode, accountPlayhead: Playhead?): Long {
        val o = owner ?: return 0
        return ProgressRepository.resumePositionMs(progress.local(o, episode.id), accountPlayhead, episode.durationMs)
    }

    fun tracker(episode: Episode): ProgressTracker? {
        val o = owner ?: return null
        val sync = if (DemoPlayback.isLocal(episode.id)) null else PlayheadSync { id, s -> api.setPlayhead(id, s) }
        return ProgressTracker(progress, o, episode.id, sync)
    }

    companion object {
        fun isCrunchyrollHost(host: String): Boolean {
            val h = host.lowercase()
            return h == "crunchyroll.com" || h.endsWith(".crunchyroll.com") || h.endsWith(".crunchyrollsvc.com")
        }
    }
}

/** Routes leases: demo/test ids stay local, everything else goes to the service. */
class RoutingLeaseBackend(
    private val remote: StreamLeaseBackend,
    private val local: StreamLeaseBackend = DemoPlayback.Backend,
) : StreamLeaseBackend {
    private fun pick(id: String) = if (DemoPlayback.isLocal(id)) local else remote
    override suspend fun open(contentId: String) = pick(contentId).open(contentId)
    override suspend fun keepAlive(info: PlayInfo, playheadSeconds: Long) = pick(info.contentId).keepAlive(info, playheadSeconds)
    override suspend fun release(info: PlayInfo) = pick(info.contentId).release(info)
    override suspend fun releaseOrphan(contentId: String, token: VideoToken, accountId: String) {
        if (!DemoPlayback.isLocal(contentId)) remote.releaseOrphan(contentId, token, accountId)
    }
}

/**
 * Demo playback: Tears of Steel (CC-BY 3.0, Blender Foundation; Google test asset) with invented
 * skip times, plus the debug-only Widevine test stream (same film, CENC + Widevine UAT proxy).
 */
object DemoPlayback {
    const val WIDEVINE_TEST_ID = "DEBUG-WIDEVINE-TEST"
    const val DEMO_ASS_URL = "asset:///subs/hikari_demo_de.ass"
    const val CLEAR_MANIFEST = "https://storage.googleapis.com/wvmedia/clear/h264/tears/tears.mpd"
    const val WIDEVINE_MANIFEST = "https://storage.googleapis.com/wvmedia/cenc/h264/tears/tears.mpd"
    const val WIDEVINE_LICENSE = "https://proxy.uat.widevine.com/proxy?video_id=2015_tears&provider=widevine_test"

    fun isLocal(contentId: String) = contentId.startsWith("DEMO-") || contentId == WIDEVINE_TEST_ID

    /** Invented times inside the 12:14 film, so every skip mode can be tried. */
    val skipEvents = SkipEvents(
        listOf(
            SkipSegment(SkipType.Recap, 4_000, 22_000),
            SkipSegment(SkipType.Intro, 35_000, 85_000),
            SkipSegment(SkipType.Credits, 610_000, 734_000),
        ),
    )

    val testEpisode = Episode(
        id = WIDEVINE_TEST_ID, seriesId = "", seasonId = "", seriesTitle = "Widevine-Test",
        title = "Tears of Steel (verschlüsselt)", episodeNumber = "", durationMs = 734_000,
    )

    fun next(episode: Episode): UpNext? {
        val list = DemoContent.episodes(episode.seasonId)
        val i = list.indexOfFirst { it.id == episode.id }
        val next = list.getOrNull(i + 1) ?: return null
        return UpNext(next, DemoContent.playhead(next))
    }

    object Backend : StreamLeaseBackend {
        override suspend fun open(contentId: String): PlayInfo {
            val test = contentId == WIDEVINE_TEST_ID
            val original = contentId.removeSuffix("-DE")
            return PlayInfo(
                contentId = contentId,
                manifestUrl = if (test) WIDEVINE_MANIFEST else CLEAR_MANIFEST,
                token = VideoToken("local"),
                audioLocale = if (contentId.endsWith("-DE")) "de-DE" else "ja-JP",
                hardSubs = if (test) emptyMap() else mapOf("de-DE" to CLEAR_MANIFEST, "en-US" to CLEAR_MANIFEST),
                // own ASS test file (invented text) for the libass renderer
                softSubs = if (test) emptyList() else listOf(SoftSubtitle("de-DE", "ass", DEMO_ASS_URL)),
                versions = if (test) emptyList() else listOf(
                    AudioVersion(original, "ja-JP", original = true),
                    AudioVersion("$original-DE", "de-DE", original = false),
                ),
                session = StreamSessionInfo(renewSeconds = 60, maximumPauseSeconds = 600, usesStreamLimits = false),
                drmUrl = if (test) WIDEVINE_LICENSE else null,
                accountId = "local",
            )
        }

        override suspend fun keepAlive(info: PlayInfo, playheadSeconds: Long) = Unit
        override suspend fun release(info: PlayInfo) = Unit
        override suspend fun releaseOrphan(contentId: String, token: VideoToken, accountId: String) = Unit
    }
}
