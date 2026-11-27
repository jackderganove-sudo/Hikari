package dev.emil.hikari

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import dev.emil.hikari.core.data.di.dataModule
import dev.emil.hikari.debug.BuildDebugTools
import dev.emil.hikari.di.appModule
import dev.emil.hikari.ui.image.DemoArtFetcher
import okhttp3.OkHttpClient
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class HikariApp : Application(), SingletonImageLoader.Factory {
    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    override fun onCreate() {
        super.onCreate()
        // Media3 logs can contain manifest/license URLs – keep logcat clean in every build.
        androidx.media3.common.util.Log.setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_OFF)
        startKoin {
            androidContext(this@HikariApp)
            modules(appModule, dataModule, BuildDebugTools.koinModule)
        }
        org.koin.java.KoinJavaComponent.get<dev.emil.hikari.anilist.AniListCoordinator>(dev.emil.hikari.anilist.AniListCoordinator::class.java).start()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(DemoArtFetcher.Factory())
                add(OkHttpNetworkFetcherFactory(callFactory = { OkHttpClient.Builder().followRedirects(true).build() }))
            }
            .crossfade(true)
            .build()
}
