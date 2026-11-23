package dev.emil.hikari.core.api

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Credentials file content pinned to the commit it was read from. */
data class FetchedCredentials(val commitSha: String, val tv: ClientCredentials)

@Serializable
private data class CommitDto(val sha: String = "")

@Serializable
private data class CredentialsFileDto(@SerialName("android_tv") val androidTv: ClientCredentials? = null)

/**
 * Loads the Android TV client registration from crunchy-labs/artifacts.
 * The latest commit touching credentials.json is resolved first and the file is
 * read at exactly that commit, so the reported hash matches the content.
 */
class CredentialsFetcher(
    private val http: HttpClient,
    private val repo: String = "crunchy-labs/artifacts",
    private val apiBase: String = "https://api.github.com",
    private val rawBase: String = "https://raw.githubusercontent.com",
) {
    suspend fun fetch(): FetchedCredentials = try {
        transport {
            val commits = http.get("$apiBase/repos/$repo/commits?path=credentials.json&per_page=1") {
                header(HttpHeaders.Accept, "application/vnd.github+json")
                header(HttpHeaders.UserAgent, "Hikari-unofficial")
            }
            if (commits.status.value !in 200..299) throw ApiException.Unexpected(commits.status.value)
            val sha = decode<List<CommitDto>>(commits.textOrEmpty()).firstOrNull()?.sha
                ?.takeIf { it.length == 40 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
                ?: throw ApiException.Decoding()

            val file = http.get("$rawBase/$repo/$sha/credentials.json") {
                header(HttpHeaders.UserAgent, "Hikari-unofficial")
            }
            if (file.status.value !in 200..299) throw ApiException.Unexpected(file.status.value)
            val tv = decode<CredentialsFileDto>(file.textOrEmpty()).androidTv
                ?.takeIf { it.isComplete }
                ?: throw ApiException.Decoding()
            FetchedCredentials(sha, tv)
        }
    } catch (e: ApiException) {
        throw ApiException.CredentialsUnavailable(e)
    }
}
