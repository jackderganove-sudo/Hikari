package dev.emil.hikari.ui.player

import android.content.Context
import android.media.MediaDrm
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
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

    private val drmSessionManager: DrmSessionManager by lazy {
        DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID) { uuid ->
                FrameworkMediaDrm.newInstance(uuid).also { drm ->
                    // Phase 3 (upscaling via TextureView/GL) needs L3; debug can force it to compare.
                    if (forceL3) runCatching { drm.setPropertyString("securityLevel", "L3") }
                    activeSecurityLevel = runCatching { drm.getPropertyString("securityLevel") }.getOrNull()
                }
            }
            .setMultiSession(false)
            .build(drmCallback)
    }

    fun build(): ExoPlayer {
        val dataSource = OkHttpDataSource.Factory(http)
        val mediaSources = DefaultMediaSourceFactory(context)
            .setDataSourceFactory(dataSource)
            .setDrmSessionManagerProvider { item ->
                if (item.localConfiguration?.drmConfiguration != null) drmSessionManager else DrmSessionManager.DRM_UNSUPPORTED
            }
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSources)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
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
            // TODO(Phase 3): libass renderer (e.g. ass-media) for soft subs with full ASS styling;
            //  Media3's SSA parser keeps text only. Hardsub manifests are preferred meanwhile.
            val mime = if (softSub.format == "ass" || softSub.format == "ssa") MimeTypes.TEXT_SSA else MimeTypes.TEXT_VTT
            builder.setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(softSub.url))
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
