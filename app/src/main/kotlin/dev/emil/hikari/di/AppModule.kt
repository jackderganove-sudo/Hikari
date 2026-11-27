package dev.emil.hikari.di

import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.room.RoomDatabase
import dev.emil.hikari.BuildConfig
import dev.emil.hikari.core.data.cache.HikariDatabase
import dev.emil.hikari.core.data.cache.androidDatabaseBuilder
import dev.emil.hikari.core.data.platform.AppInfo
import dev.emil.hikari.core.data.platform.KeystoreSecretStore
import dev.emil.hikari.core.data.platform.LocaleProvider
import dev.emil.hikari.core.data.platform.SecretStore
import dev.emil.hikari.core.data.prefs.createPreferencesDataStore
import dev.emil.hikari.ui.detail.DetailViewModel
import dev.emil.hikari.ui.library.LibraryViewModel
import dev.emil.hikari.ui.anilist.AniListSettingsViewModel
import dev.emil.hikari.ui.home.HomeViewModel
import dev.emil.hikari.ui.login.LoginViewModel
import dev.emil.hikari.ui.nav.RootViewModel
import dev.emil.hikari.ui.pin.PinLockViewModel
import dev.emil.hikari.ui.profiles.ProfilesViewModel
import dev.emil.hikari.ui.search.SearchViewModel
import dev.emil.hikari.ui.settings.SettingsViewModel
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import java.util.Locale
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModelOf
import org.koin.core.module.dsl.viewModel
import org.koin.android.ext.koin.androidApplication
import dev.emil.hikari.ui.player.PlayerViewModel
import org.koin.dsl.module

val appModule = module {
    single<HttpClientEngine> {
        OkHttp.create {
            config {
                // credentials must never follow a redirect to another host
                followRedirects(false)
                followSslRedirects(false)
            }
        }
    }
    single<RoomDatabase.Builder<HikariDatabase>> { androidDatabaseBuilder(androidContext()) }
    single<DataStore<Preferences>> {
        createPreferencesDataStore(androidContext().filesDir.resolve("datastore/hikari.preferences_pb").absolutePath)
    }
    single<SecretStore> { KeystoreSecretStore(androidContext()) }
    single { AppInfo(BuildConfig.VERSION_NAME, BuildConfig.DEBUG, Build.VERSION.RELEASE ?: "14") }
    single {
        LocaleProvider {
            val l = Locale.getDefault()
            if (l.country.isNullOrBlank()) l.language else "${l.language}-${l.country}"
        }
    }

    single { dev.emil.hikari.core.data.di.AniListConfig(BuildConfig.ANILIST_CLIENT_ID) }
    single { dev.emil.hikari.anilist.AniListCoordinator(androidContext(), get(), get(), get()) }

    viewModelOf(::RootViewModel)
    viewModelOf(::LibraryViewModel)
    viewModelOf(::AniListSettingsViewModel)
    viewModelOf(::LoginViewModel)
    viewModelOf(::ProfilesViewModel)
    viewModelOf(::HomeViewModel)
    viewModelOf(::SearchViewModel)
    viewModelOf(::DetailViewModel)
    viewModelOf(::SettingsViewModel)
    viewModelOf(::PinLockViewModel)
    viewModel { params -> PlayerViewModel(androidApplication(), get(), get(), get(), get(), get(), params.get()) }
}
