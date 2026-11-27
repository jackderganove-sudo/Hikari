package dev.emil.hikari.core.data

import dev.emil.hikari.core.data.playback.ProgressRepository
import dev.emil.hikari.core.api.ApiConfig
import dev.emil.hikari.core.api.AuthApi
import dev.emil.hikari.core.api.CredentialsFetcher
import dev.emil.hikari.core.api.CrunchyrollApi
import dev.emil.hikari.core.api.TokenManager
import dev.emil.hikari.core.api.createHikariHttpClient
import dev.emil.hikari.core.data.cache.CatalogCache
import dev.emil.hikari.core.data.cache.buildHikariDatabase
import dev.emil.hikari.core.data.cache.inMemoryDatabaseBuilder
import dev.emil.hikari.core.data.credentials.ClientProfileRepository
import dev.emil.hikari.core.data.demo.DemoCatalogRepository
import dev.emil.hikari.core.data.platform.AppInfo
import dev.emil.hikari.core.data.platform.InMemorySecretStore
import dev.emil.hikari.core.data.platform.LocaleProvider
import dev.emil.hikari.core.data.prefs.HikariPreferences
import dev.emil.hikari.core.data.prefs.createPreferencesDataStore
import dev.emil.hikari.core.data.repository.RemoteCatalogRepository
import dev.emil.hikari.core.data.session.SessionManager
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.nio.file.Files
import kotlinx.io.IOException

const val SHA_NEW = "1111111111111111111111111111111111111111"
const val ACCOUNT = "acc-test-0001"

fun credsJson(clientId: String) =
    """{"android_tv":{"client_id":"$clientId","client_secret":"secret-$clientId","basic_auth_token":"x","version":"3.81.0","version_code":"22375"}}"""

fun tokenJson(access: String = "a1", refresh: String = "r1", profile: String = "p1") =
    """{"access_token":"$access","refresh_token":"$refresh","expires_in":300,"account_id":"$ACCOUNT","profile_id":"$profile","country":"DE"}"""

const val PROFILES_ONE = """{"profiles":[{"profile_id":"p1","profile_name":"Eins","avatar":"a.png","is_primary":true,"is_selected":true}]}"""
const val PROFILES_PIN = """{"profiles":[{"profile_id":"p1","profile_name":"Eins","avatar":"a.png","is_primary":true,"is_selected":true,"is_pin_protected":true}]}"""

/** Unsigned test JWT with `validation_hints`. */
fun jwt(vararg hints: String): String {
    val payload = "{\"validation_hints\":[" + hints.joinToString(",") { "\"$it\"" } + "]}"
    return "e30." + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray()) + ".sig"
}

const val PROFILES_TWO = """{"profiles":[{"profile_id":"p1","profile_name":"Eins","avatar":"a.png","is_primary":true,"is_selected":true},
    {"profile_id":"p2","profile_name":"Zwei","avatar":"b.png"}]}"""

fun panel(id: String, title: String) = """{"id":"$id","type":"series","title":"$title","images":{"poster_wide":[[{"source":"https://img.example.invalid/$id.jpg","width":640,"height":360}]]},"series_metadata":{}}"""

class TestEnv(val debug: Boolean = true) {
    var offline = false
    val requests = mutableListOf<HttpRequestData>()
    private val routes = mutableMapOf<String, suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData>()

    fun on(path: String, h: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) { routes[path] = h }
    fun json(path: String, body: String, status: HttpStatusCode = HttpStatusCode.OK) = on(path) {
        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }
    fun count(path: String) = requests.count { it.url.encodedPath == path }

    private val engine = MockEngine { req ->
        requests += req
        if (offline) throw IOException("offline")
        val h = routes[req.url.encodedPath] ?: return@MockEngine respond("{}", HttpStatusCode.NotFound)
        h(this, req)
    }

    val http = createHikariHttpClient(engine)
    val secrets = InMemorySecretStore()
    private val dir = Files.createTempDirectory("hikari-test")
    val prefs = HikariPreferences(createPreferencesDataStore(dir.resolve("prefs.preferences_pb").toString()))
    val db = buildHikariDatabase(inMemoryDatabaseBuilder())
    val cache = CatalogCache(db.cacheDao(), db.playheadDao(), db.aniListDao())
    val app = AppInfo("0.1.0-test", isDebug = debug)
    val auth = AuthApi(http)
    val clientProfiles = ClientProfileRepository(CredentialsFetcher(http), prefs, secrets, app, LocaleProvider { "de-DE" })
    val session = SessionManager(auth, clientProfiles, secrets, prefs, cache).also { s ->
        s.tokens = TokenManager(auth, { s.device() }, s)
        s.api = CrunchyrollApi(http, s.tokens, { ApiConfig(locale = "de-DE") })
    }
    val remote = RemoteCatalogRepository(session.api, session, cache, prefs, ProgressRepository(db.playheadDao()))
    val demo = DemoCatalogRepository(cache, prefs, latencyMs = 0)

    fun serveCredentials(clientId: String = "client-new", sha: String = SHA_NEW) {
        json("/repos/crunchy-labs/artifacts/commits", """[{"sha":"$sha"}]""")
        json("/crunchy-labs/artifacts/$sha/credentials.json", credsJson(clientId))
    }
}
