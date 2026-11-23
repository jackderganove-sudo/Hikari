package dev.emil.hikari.core.api

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.headersOf
import io.ktor.http.parseQueryString

val testCredentials = ClientCredentials(
    clientId = "test-client-id",
    clientSecret = "test-client-secret",
    version = "9.9.9",
    versionCode = "99999",
)

val testClient = ClientProfile(
    credentials = testCredentials,
    source = CredentialSource.Network,
    commitSha = "0123456789abcdef0123456789abcdef01234567",
    hikariVersion = "0.1.0-test",
    locale = "de-DE",
)

val testDevice = DeviceIdentity("00000000-1111-2222-3333-444444444444")

const val ACCOUNT = "acc-11111111-test"

/** Unsigned test JWT whose payload carries the given `validation_hints`. */
fun fakeJwt(vararg hints: String): String {
    val payload = buildString {
        append("{\"profile_id\":\"p\",\"validation_hints\":[")
        append(hints.joinToString(",") { "\"$it\"" })
        append("]}")
    }
    val b64 = kotlin.io.encoding.Base64.UrlSafe.withPadding(kotlin.io.encoding.Base64.PaddingOption.ABSENT)
    return "eyJhbGciOiJub25lIn0." + b64.encode(payload.encodeToByteArray()) + ".sig"
}

fun tokenJson(
    access: String = "access-1",
    refresh: String = "refresh-1",
    profile: String = "profile-a",
    expiresIn: Long = 300,
) = """{"access_token":"$access","refresh_token":"$refresh","expires_in":$expiresIn,"token_type":"Bearer",
    |"scope":"offline_access","country":"DE","account_id":"$ACCOUNT","profile_id":"$profile"}""".trimMargin()

/** Records every request and routes by path to a handler. */
class MockServer {
    val requests = mutableListOf<HttpRequestData>()
    private val routes = mutableListOf<Pair<(HttpRequestData) -> Boolean, suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData>>()

    fun on(path: String, handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) {
        routes += { r: HttpRequestData -> r.url.encodedPath == path } to handler
    }

    fun onJson(path: String, body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        on(path) { json(body, status) }

    val engine = MockEngine { request ->
        requests += request
        val route = routes.lastOrNull { it.first(request) }
            ?: return@MockEngine respond("""{"code":"not_found"}""", HttpStatusCode.NotFound, jsonHeaders)
        route.second(this, request)
    }

    fun count(path: String) = requests.count { it.url.encodedPath == path }
}

val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
    respond(body, status, jsonHeaders)

suspend fun HttpRequestData.form(): Parameters = parseQueryString(body.toByteArray().decodeToString())

class RecordingPersistence : SessionPersistence {
    val stored = mutableListOf<AuthSession>()
    val invalidated = mutableListOf<ApiException.SessionExpired.Reason>()
    override suspend fun store(session: AuthSession) { stored += session }
    override suspend fun invalidate(reason: ApiException.SessionExpired.Reason) { invalidated += reason }
}
