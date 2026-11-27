package dev.emil.hikari.core.data.di

import dev.emil.hikari.core.api.ApiConfig
import dev.emil.hikari.core.api.AuthApi
import dev.emil.hikari.core.api.CredentialsFetcher
import dev.emil.hikari.core.api.CrunchyrollApi
import dev.emil.hikari.core.api.ResponseShapeRecorder
import dev.emil.hikari.core.api.TokenManager
import dev.emil.hikari.core.api.createHikariHttpClient
import dev.emil.hikari.core.data.cache.CatalogCache
import dev.emil.hikari.core.data.cache.HikariDatabase
import dev.emil.hikari.core.data.cache.buildHikariDatabase
import dev.emil.hikari.core.data.credentials.ClientProfileRepository
import dev.emil.hikari.core.data.demo.DemoCatalogRepository
import dev.emil.hikari.core.data.platform.LocaleProvider
import dev.emil.hikari.core.data.prefs.HikariPreferences
import dev.emil.hikari.core.data.repository.ActiveCatalogRepository
import dev.emil.hikari.core.data.repository.CatalogRepository
import dev.emil.hikari.core.data.repository.RemoteCatalogRepository
import dev.emil.hikari.core.data.session.SessionManager
import io.ktor.client.engine.HttpClientEngine
import androidx.room.RoomDatabase
import org.koin.dsl.module
import dev.emil.hikari.core.api.anilist.AniListApi
import dev.emil.hikari.core.data.anilist.AniListService
import dev.emil.hikari.core.data.library.LibraryRepository
import dev.emil.hikari.core.api.playback.PlaybackApi
import dev.emil.hikari.core.data.playback.ApplicationScope
import dev.emil.hikari.core.data.playback.LeaseStore
import dev.emil.hikari.core.data.playback.PlaybackApiLeaseBackend
import dev.emil.hikari.core.data.playback.PlaybackService
import dev.emil.hikari.core.data.playback.PlayerPreferences
import dev.emil.hikari.core.data.playback.ProgressRepository
import dev.emil.hikari.core.data.playback.RoutingLeaseBackend
import dev.emil.hikari.core.data.playback.StreamSessionController
import dev.emil.hikari.core.data.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Shared bindings. The platform module must provide:
 * [HttpClientEngine], [RoomDatabase.Builder]<[HikariDatabase]>, DataStore<Preferences>,
 * [dev.emil.hikari.core.data.platform.SecretStore], [dev.emil.hikari.core.data.platform.AppInfo],
 * [LocaleProvider] and [ResponseShapeRecorder].
 */
val dataModule = module {
    single { createHikariHttpClient(get<HttpClientEngine>()) }
    single { buildHikariDatabase(get<RoomDatabase.Builder<HikariDatabase>>()) }
    single { get<HikariDatabase>().cacheDao() }
    single { CatalogCache(get(), get<HikariDatabase>().playheadDao(), get<HikariDatabase>().aniListDao()) }
    single { HikariPreferences(get()) }

    single { AuthApi(get()) }
    single { CredentialsFetcher(get()) }
    single { ClientProfileRepository(get(), get(), get(), get(), get()) }

    single {
        val session = SessionManager(get(), get(), get(), get(), get())
        val tokens = TokenManager(get(), { session.device() }, session)
        val locale = get<LocaleProvider>()
        session.tokens = tokens
        session.api = CrunchyrollApi(get(), tokens, {
            val profile = (session.state.value as? dev.emil.hikari.core.data.session.SessionState.SignedIn)?.profile
            ApiConfig(locale = locale.locale(), preferredAudioLocale = profile?.preferredAudioLocale)
        }, get())
        session
    }
    single { get<SessionManager>().api }
    single { get<SessionManager>().tokens }

    single { RemoteCatalogRepository(get(), get(), get(), get(), get(), { id -> get<PlaybackApi>().skipEvents(id).creditsStartMs }) }
    single { DemoCatalogRepository(get(), get()) }
    single<CatalogRepository> { ActiveCatalogRepository(get(), get(), get()) }

    // ---- playback ----
    single { ApplicationScope(CoroutineScope(SupervisorJob() + Dispatchers.Default)) }
    single {
        val session = get<SessionManager>()
        val locale = get<LocaleProvider>()
        PlaybackApi(get(), session.tokens, {
            val profile = (session.state.value as? SessionState.SignedIn)?.profile
            ApiConfig(locale = locale.locale(), preferredAudioLocale = profile?.preferredAudioLocale)
        }, get())
    }
    single { LeaseStore(get()) }
    single { StreamSessionController(RoutingLeaseBackend(PlaybackApiLeaseBackend(get())), get(), get()) }
    single { ProgressRepository(get<HikariDatabase>().playheadDao()) }
    single { PlayerPreferences(get()) }
    single { PlaybackService(get(), get(), get(), get(), get(), get()) }

    // ---- library + AniList ----
    single { LibraryRepository(get(), get(), get(), get(), get()) }
    single { AniListApi(get()) }
    single {
        AniListService(get(), get(), get(), get<HikariDatabase>().aniListDao(), get(), get(), getOrNull<AniListConfig>()?.defaultClientId.orEmpty())
    }
}

/** Platform-provided AniList defaults (client ID from local.properties via BuildConfig). */
data class AniListConfig(val defaultClientId: String)
