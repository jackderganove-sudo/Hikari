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
    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@HikariApp)
            modules(appModule, dataModule, BuildDebugTools.koinModule)
        }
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
