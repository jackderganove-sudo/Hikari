package dev.emil.hikari.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.room.RoomDatabase
import dev.emil.hikari.core.api.ResponseShapeRecorder
import dev.emil.hikari.core.data.cache.HikariDatabase
import dev.emil.hikari.core.data.cache.inMemoryDatabaseBuilder
import dev.emil.hikari.core.data.di.dataModule
import dev.emil.hikari.core.data.platform.AppInfo
import dev.emil.hikari.core.data.platform.InMemorySecretStore
import dev.emil.hikari.core.data.platform.LocaleProvider
import dev.emil.hikari.core.data.platform.SecretStore
import dev.emil.hikari.core.data.prefs.createPreferencesDataStore
import dev.emil.hikari.core.data.repository.CatalogRepository
import dev.emil.hikari.core.data.session.SessionManager
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

class KoinGraphTest {
    @Test
    fun graphResolvesWithPlatformBindings() {
        val dir = Files.createTempDirectory("koin")
        val platform = module {
            single<HttpClientEngine> { MockEngine { respondOk() } }
            single<RoomDatabase.Builder<HikariDatabase>> { inMemoryDatabaseBuilder() }
            single<DataStore<Preferences>> { createPreferencesDataStore(dir.resolve("p.preferences_pb").toString()) }
            single<SecretStore> { InMemorySecretStore() }
            single { AppInfo("t", isDebug = true) }
            single { LocaleProvider { "de-DE" } }
            single { ResponseShapeRecorder.None }
        }
        val koin = startKoin { modules(platform, dataModule) }.koin
        try {
            assertNotNull(koin.get<CatalogRepository>())
            assertNotNull(koin.get<SessionManager>().api)
        } finally {
            stopKoin()
        }
    }
}
