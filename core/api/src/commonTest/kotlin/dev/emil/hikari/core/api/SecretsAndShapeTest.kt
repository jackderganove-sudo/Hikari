package dev.emil.hikari.core.api

import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json

class SecretsAndShapeTest {
    @Test
    fun secretsAreRedactedInToString() = runTest {
        val server = MockServer()
        val tokens = TokenManager(AuthApi(createHikariHttpClient(server.engine)), { testDevice }, RecordingPersistence())
        val session = tokens.install(
            TokenGrant(AccessToken("acc-SECRET"), RefreshToken("ref-SECRET"), 300, ACCOUNT, "p", "DE"),
            testClient,
        )
        val texts = listOf(
            session.toString(),
            "${AccessToken("acc-SECRET")}",
            "${RefreshToken("ref-SECRET")}",
            Password("pw-SECRET".toCharArray()).toString(),
            PassToken("pass-SECRET").toString(),
            testCredentials.toString(),
            testClient.toString(),
        )
        texts.forEach { text ->
            assertFalse(text.contains("SECRET"), text)
            assertFalse(text.contains("test-client-secret"), text)
        }
    }

    @Test
    fun shapeContainsKeysAndTypesOnly() {
        val element = Json.parseToJsonElement(
            """{"data":[{"id":"GRDV0019R","title":"Geheim","n":3,"ok":true,"x":null,
               |"versions":{"ja-JP":{"guid":"G1"}},"map":{"8f3c2a10-1111-2222-3333-444455556666":"v"}}],"total":1}""".trimMargin(),
        )
        val shape = JsonShape.describe(element)
        assertTrue("$: object" in shape)
        assertTrue("$.data: array" in shape)
        assertTrue("$.data[].id: string" in shape)
        assertTrue("$.data[].n: number" in shape)
        assertTrue("$.data[].ok: bool" in shape)
        assertTrue("$.data[].x: null" in shape)
        assertTrue("$.data[].map.{key}: string" in shape)
        val joined = shape.joinToString()
        assertFalse(joined.contains("Geheim"))
        assertFalse(joined.contains("GRDV0019R"))
        assertFalse(joined.contains("8f3c2a10"))
        assertFalse(joined.contains("G1"))
    }

    @Test
    fun errorCodesAreShownMaskedOrDropped() {
        fun code(v: String) = JsonShape.describe(Json.parseToJsonElement("""{"code":"$v"}"""), includeErrorCodes = true)
            .first { it.startsWith("$.code") }
        assertEquals("$.code: string = \"forbidden: profile restricted\"", code("forbidden: profile restricted"))
        assertEquals("$.code: string = \"denied for {id}\"", code("denied for 8f3c2a10-1111-2222-3333-444455556666"))
        assertEquals("$.code: string = \"bad {id}\"", code("bad GRDV0019R"))
        assertEquals("$.code: string", code("Bearer eyJhbGciOi"))
        assertEquals("$.code: string", code("mail me@example.invalid"))
    }

    @Test
    fun mixedTypesAreMerged() {
        val shape = JsonShape.describe(Json.parseToJsonElement("""[{"a":1},{"a":null},{"a":"s"}]"""))
        assertTrue("$[].a: null|number|string" in shape)
    }

    @Test
    fun pathsAreNormalized() {
        assertEquals("/content/v2/cms/series/{id}/seasons", PathNormalizer.normalize("/content/v2/cms/series/GRDV0019R/seasons"))
        assertEquals(
            "/content/v2/{id}/playheads",
            PathNormalizer.normalize("/content/v2/8f3c2a10-1111-2222-3333-444455556666/playheads?content_ids=A,B"),
        )
        assertEquals("/content/v2/discover/browse", PathNormalizer.normalize("/content/v2/discover/browse"))
        assertEquals("/content/v2/cms/objects/{id}", PathNormalizer.normalize("/content/v2/cms/objects/AAA111,BBB222"))
    }

    @Test
    fun credentialsFetchedAtResolvedCommit() = runTest {
        val sha = "a".repeat(40)
        val server = MockServer()
        server.onJson("/repos/crunchy-labs/artifacts/commits", """[{"sha":"$sha"}]""")
        server.onJson(
            "/crunchy-labs/artifacts/$sha/credentials.json",
            """{"android_phone":{"client_id":"p","client_secret":"p","basic_auth_token":"x","version":"1","version_code":"1"},
               |"android_tv":{"client_id":"tv-id","client_secret":"tv-secret","basic_auth_token":"x","version":"3.81.0","version_code":"22375"}}""".trimMargin(),
        )
        val fetched = CredentialsFetcher(createHikariHttpClient(server.engine)).fetch()
        assertEquals(sha, fetched.commitSha)
        assertEquals("tv-id", fetched.tv.clientId)
        assertEquals("22375", fetched.tv.versionCode)
    }

    @Test
    fun credentialsFetchFailureIsWrapped() = runTest {
        val server = MockServer()
        server.onJson("/repos/crunchy-labs/artifacts/commits", "{}", HttpStatusCode.Forbidden)
        assertFailsWith<ApiException.CredentialsUnavailable> {
            CredentialsFetcher(createHikariHttpClient(server.engine)).fetch()
        }
    }

    @Test
    fun incompleteCredentialsRejected() = runTest {
        val sha = "b".repeat(40)
        val server = MockServer()
        server.onJson("/repos/crunchy-labs/artifacts/commits", """[{"sha":"$sha"}]""")
        server.onJson("/crunchy-labs/artifacts/$sha/credentials.json", """{"android_tv":{"client_id":"","client_secret":"s","version":"1","version_code":"1"}}""")
        assertFailsWith<ApiException.CredentialsUnavailable> {
            CredentialsFetcher(createHikariHttpClient(server.engine)).fetch()
        }
    }
}
