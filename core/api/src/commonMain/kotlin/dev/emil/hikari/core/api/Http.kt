package dev.emil.hikari.core.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.request
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

val HikariJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
    isLenient = true
}

/**
 * Creates the shared client. No logging plugin is installed on purpose:
 * requests carry tokens and the password grant carries credentials.
 * Redirects are disabled so credentials are never forwarded to another host.
 */
fun createHikariHttpClient(engine: HttpClientEngine): HttpClient = HttpClient(engine) {
    expectSuccess = false
    followRedirects = false
    install(ContentNegotiation) { json(HikariJson) }
    install(HttpTimeout) {
        connectTimeoutMillis = 15_000
        requestTimeoutMillis = 30_000
        socketTimeoutMillis = 30_000
    }
}

/** Runs [block] and converts transport failures into [ApiException]s. */
internal suspend fun <T> transport(block: suspend () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: ApiException) {
    throw e
} catch (e: HttpRequestTimeoutException) {
    throw ApiException.Timeout(e)
} catch (e: IOException) {
    if (e::class.simpleName?.contains("Timeout") == true) throw ApiException.Timeout(e)
    throw ApiException.Offline(e)
}

internal data class ServiceError(val error: String?, val code: String?)

internal fun parseServiceError(body: String): ServiceError = runCatching {
    val obj = HikariJson.parseToJsonElement(body) as? JsonObject
    ServiceError(
        error = sanitizeCode(obj?.get("error")?.jsonPrimitive?.content),
        code = sanitizeCode(obj?.get("code")?.jsonPrimitive?.content),
    )
}.getOrDefault(ServiceError(null, null))

/** Maps a non-2xx catalogue response; 401 handling happens in the caller. */
internal fun statusToException(status: Int, body: String): ApiException = when (status) {
    401 -> ApiException.Unauthorized()
    403 -> ApiException.Forbidden(parseServiceError(body).code)
    404 -> ApiException.NotFound()
    429 -> ApiException.RateLimited()
    in 500..599 -> ApiException.Server(status)
    else -> ApiException.Unexpected(status)
}

internal inline fun <reified T> decode(text: String): T = try {
    HikariJson.decodeFromString<T>(text)
} catch (e: SerializationException) {
    throw ApiException.Decoding(e)
} catch (e: IllegalArgumentException) {
    throw ApiException.Decoding(e)
}

internal fun HttpResponse.recordShape(recorder: ResponseShapeRecorder, text: String, label: String? = null) {
    if (!recorder.enabled) return
    val path = request.url.encodedPath
    if (path.startsWith("/auth/")) return
    val status = status.value
    val endpoint = (label?.let { "[$it] " } ?: "") + PathNormalizer.normalize(path)
    // strict parser: the lenient one would read an HTML error page as a bare string
    val element = runCatching { Json.parseToJsonElement(text) }.getOrNull()?.takeIf { it is JsonObject || it is kotlinx.serialization.json.JsonArray }
    val shape = if (element != null) {
        JsonShape.describe(element, includeErrorCodes = status !in 200..299)
    } else {
        val type = headers[io.ktor.http.HttpHeaders.ContentType]?.substringBefore(';')?.take(40) ?: "unbekannt"
        listOf("(kein JSON, ${text.length} Zeichen, Content-Type $type)")
    }
    recorder.record(endpoint, status, shape)
}

internal suspend fun HttpResponse.textOrEmpty(): String = runCatching { bodyAsText() }.getOrDefault("")
