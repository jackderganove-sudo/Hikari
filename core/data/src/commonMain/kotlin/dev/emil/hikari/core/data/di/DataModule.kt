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
    single { CatalogCache(get()) }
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

    single { RemoteCatalogRepository(get(), get(), get(), get()) }
    single { DemoCatalogRepository(get(), get()) }
    single<CatalogRepository> { ActiveCatalogRepository(get(), get(), get()) }
}
