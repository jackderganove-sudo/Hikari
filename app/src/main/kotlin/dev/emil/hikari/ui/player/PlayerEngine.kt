package dev.emil.hikari.ui.player

import android.content.Context
import android.media.MediaDrm
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.core.net.toUri
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallback
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.AssHandlerConfig
import io.github.peerless2012.ass.media.kt.withAssMkvSupport
import io.github.peerless2012.ass.media.kt.withAssSupport
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import dev.emil.hikari.core.api.playback.SoftSubtitle
import dev.emil.hikari.core.data.playback.DrmKind
import dev.emil.hikari.core.data.playback.PlaybackService
import dev.emil.hikari.core.data.playback.PlaybackSource
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Builds the ExoPlayer for Hikari:
 * - Widevine through the platform CDM only ([FrameworkMediaDrm]); license bytes go straight to
 *   the CDM, nothing is inspected, stored or exported.
 * - `Authorization` is added only for Crunchyroll hosts (manifest), never for CDN segments.
 * - No EventLogger and Media3 logging is switched off app-wide, so no URLs/tokens reach logcat.
 */
@OptIn(UnstableApi::class)
class PlayerEngine(
    private val context: Context,
    private val service: PlaybackService,
    private val forceL3: Boolean,
) {
    /** Source whose license the DRM callback serves (set before each prepare). */
    @Volatile var currentSource: PlaybackSource? = null

    /** Security level of the MediaDrm instance actually used for playback (debug overlay). */
    @Volatile var activeSecurityLevel: String? = null
        private set

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(CrunchyrollAuthInterceptor())
        .build()

    /** Separate client without auth for license/provisioning to non-Crunchyroll endpoints. */
    private val plainHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private inner class CrunchyrollAuthInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
            val req = chain.request()
            val auth = runBlocking { service.authorizationFor(req.url.host) }
            return chain.proceed(if (auth != null) req.newBuilder().header("Authorization", auth).build() else req)
        }
    }

    private val drmCallback = object : MediaDrmCallback {
        override fun executeProvisionRequest(uuid: UUID, request: ExoMediaDrm.ProvisionRequest): MediaDrmCallback.Response {
            val url = request.defaultUrl + "&signedRequest=" + String(request.data)
            val call = plainHttp.newCall(Request.Builder().url(url).post(ByteArray(0).toRequestBody(null)).build())
            call.execute().use { r ->
                if (!r.isSuccessful) throw DrmFailure("provisioning ${r.code}")
                return MediaDrmCallback.Response(r.body.bytes())
            }
        }

        override fun executeKeyRequest(uuid: UUID, request: ExoMediaDrm.KeyRequest): MediaDrmCallback.Response {
            val source = currentSource ?: throw DrmFailure("no source")
            val bytes = when (source.drm) {
                DrmKind.Crunchyroll -> runBlocking { service.license(request.data, source) }
                DrmKind.WidevineTest -> {
                    val url = source.licenseUrl ?: throw DrmFailure("no license url")
                    val body = request.data.toRequestBody("application/octet-stream".toMediaType())
                    plainHttp.newCall(Request.Builder().url(url).post(body).build()).execute().use { r ->
                        if (!r.isSuccessful) throw DrmFailure("license ${r.code}")
                        r.body.bytes()
                    }
                }
                DrmKind.None -> throw DrmFailure("unexpected key request")
            }
            return MediaDrmCallback.Response(bytes)
        }
    }

    /**
     * Widevine level for the next media item: false = the device's level (L1 on the Pixel, normal
     * case), true = forced L3 so upscaling shaders can read the frames. Switching takes effect when
     * the item is set again (the player reopens the stream at the same position).
     */
    @Volatile var useL3: Boolean = forceL3

    private fun drmManager(l3: Boolean): DrmSessionManager =
        DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID) { uuid ->
                FrameworkMediaDrm.newInstance(uuid).also { drm ->
                    if (l3) runCatching { drm.setPropertyString("securityLevel", "L3") }
                    activeSecurityLevel = runCatching { drm.getPropertyString("securityLevel") }.getOrNull()
                }
            }
            .setMultiSession(false)
            .build(drmCallback)

    private val l1Manager: DrmSessionManager by lazy { drmManager(l3 = false) }
    private val l3Manager: DrmSessionManager by lazy { drmManager(l3 = true) }

    /**
     * libass for ASS soft subs, drawn as its own overlay above the video (OVERLAY_CANVAS), so it
     * works with the secure SurfaceView/L1 path. Null if the native libraries can't be loaded –
     * Media3 then handles subtitles (text only).
     */
    val assHandler: AssHandler? = if (LibassSupport.available) {
        AssHandler(AssRenderType.OVERLAY_CANVAS, AssHandlerConfig(maxRenderPixels = 2560 * 1440))
    } else null

    fun build(): ExoPlayer {
        // http(s) through OkHttp (auth only for Crunchyroll hosts); asset:// for the demo ASS file
        val dataSource = androidx.media3.datasource.DefaultDataSource.Factory(context, OkHttpDataSource.Factory(http))
        val handler = assHandler
        val parserFactory = handler?.let { AssSubtitleParserFactory(it) }
        val extractors = DefaultExtractorsFactory().let { e -> if (handler != null) e.withAssMkvSupport(parserFactory!!, handler) else e }
        val mediaSources = DefaultMediaSourceFactory(dataSource, extractors)
            .setDrmSessionManagerProvider { item ->
                when {
                    item.localConfiguration?.drmConfiguration == null -> DrmSessionManager.DRM_UNSUPPORTED
                    useL3 -> l3Manager
                    else -> l1Manager
                }
            }
        parserFactory?.let { mediaSources.setSubtitleParserFactory(it) }
        val renderers = DefaultRenderersFactory(context).let { r -> if (handler != null) r.withAssSupport(handler) else r }
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSources)
            .setRenderersFactory(renderers)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
            .also { player -> handler?.init(player) }
    }

    /** Media item for [manifestUrl] (main or hardsub variant) plus optional soft subtitle. */
    fun mediaItem(source: PlaybackSource, manifestUrl: String, softSub: SoftSubtitle?): MediaItem {
        val builder = MediaItem.Builder()
            .setUri(manifestUrl)
            .setMimeType(MimeTypes.APPLICATION_MPD)
            .setMediaId(source.episode.id)
        if (source.drm != DrmKind.None) {
            builder.setDrmConfiguration(MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).build())
        }
        if (softSub != null) {
            // ASS/SSA → libass (full styling, AssSubtitleParserFactory); VTT → Media3
            val mime = if (softSub.format == "ass" || softSub.format == "ssa") MimeTypes.TEXT_SSA else MimeTypes.TEXT_VTT
            builder.setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(softSub.url.toUri())
                        .setMimeType(mime)
                        .setLanguage(softSub.locale)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build(),
                ),
            )
        }
        return builder.build()
    }

    companion object {
        /** Widevine level the device offers without restrictions (debug overlay). */
        fun systemWidevineLevel(): String = runCatching {
            val drm = MediaDrm(C.WIDEVINE_UUID)
            try {
                drm.getPropertyString("securityLevel")
            } finally {
                if (android.os.Build.VERSION.SDK_INT >= 28) drm.close() else @Suppress("DEPRECATION") drm.release()
            }
        }.getOrDefault("–")
    }
}

/** DRM transport failure; message never contains URLs or payloads. */
class DrmFailure(message: String) : Exception(message)
