package com.aicodescreening.infrastructure.github

import com.aicodescreening.application.analysis.AnalysisFileError
import com.aicodescreening.application.analysis.AnalysisFileException
import com.aicodescreening.application.analysis.MAX_TEXT_FILE_BYTES
import com.aicodescreening.application.analysis.RepositorySource

import com.aicodescreening.application.analysis.RepositoryFetchException
import com.aicodescreening.application.analysis.RepositoryRevision
import com.aicodescreening.application.analysis.RepositoryTree
import com.aicodescreening.application.analysis.RepositoryTreeEntry
import com.aicodescreening.domain.analysis.GitHubRepository
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

class GitHubRepositoryClient private constructor(
    private val http: HttpClient,
    private val accessToken: String?
) : RepositorySource {
    constructor() : this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(), null)

    internal fun withAccessToken(token: String): GitHubRepositoryClient = GitHubRepositoryClient(http, token)

    override suspend fun resolveRevision(repositoryUrl: String): RepositoryRevision {
        val root = repoPath(repositoryUrl)
        val metadata = get(root) as? JsonObject ?: invalidResponse()
        val branch = metadata.text("default_branch")
        val ref = URLEncoder.encode(branch, Charsets.UTF_8)

        val commits = get("$root/commits?sha=$ref&per_page=1") as? JsonArray
            ?: invalidResponse()
        val commit = commits.firstOrNull() as? JsonObject ?: invalidResponse()
        val details = commit["commit"] as? JsonObject ?: invalidResponse()
        val tree = details["tree"] as? JsonObject ?: invalidResponse()

        return RepositoryRevision(
            branch = branch,
            commitSha = commit.text("sha"),
            treeSha = tree.text("sha")
        )
    }

    override suspend fun fetchTree(repositoryUrl: String, treeSha: String): RepositoryTree {
        if (!treeSha.matches(Regex("[0-9a-f]{40}"))) invalidResponse()

        val result = get("${repoPath(repositoryUrl)}/git/trees/$treeSha?recursive=1")
                as? JsonObject ?: invalidResponse()
        val items = result["tree"] as? JsonArray ?: invalidResponse()

        val entries = items.take(10_000).mapNotNull { item ->
            val entry = item as? JsonObject ?: invalidResponse()
            val path = entry.text("path")
            if (path.toByteArray(Charsets.UTF_8).size > 2_000) {
                return@mapNotNull null
            }

            RepositoryTreeEntry(
                path = path,
                kind = entry.text("type"),
                mode = entry.text("mode"),
                objectSha = entry.text("sha"),
                sizeBytes = (entry["size"] as? JsonPrimitive)?.longOrNull
            )
        }

        return RepositoryTree(
            entries = entries,
            truncated = entries.size < items.size ||
                    (result["truncated"] as? JsonPrimitive)?.content == "true"
        )
    }

    override suspend fun fetchBlob(repositoryUrl: String, objectSha: String): ByteArray {
        if (!objectSha.matches(Regex("[0-9a-f]{40}"))) invalidResponse()

        val blob = try {
            get("${repoPath(repositoryUrl)}/git/blobs/$objectSha", maxBytes = 512 * 1024)
                as? JsonObject ?: invalidResponse()
        } catch (error: RepositoryFetchException) {
            when (error.code) {
                "REPOSITORY_NOT_ACCESSIBLE" ->
                    throw AnalysisFileException(AnalysisFileError.FILE_SOURCE_NOT_FOUND)
                "GITHUB_RESPONSE_TOO_LARGE" ->
                    throw AnalysisFileException(AnalysisFileError.FILE_TOO_LARGE)
                else -> throw error
            }
        }

        if (blob.text("sha") != objectSha || blob.text("encoding") != "base64") {
            invalidResponse()
        }

        val encoded = blob.text("content").replace("\n", "").replace("\r", "")
        val maxEncodedLength = 4 * ((MAX_TEXT_FILE_BYTES + 2) / 3)
        if (encoded.length > maxEncodedLength) {
            throw AnalysisFileException(AnalysisFileError.FILE_TOO_LARGE)
        }

        return try {
            Base64.getDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            invalidResponse()
        }
    }

    private fun repoPath(url: String): String {
        val repo = GitHubRepository.parse(url)
            ?: throw RepositoryFetchException("INVALID_REPOSITORY_URL")
        return "/repos/${repo.owner}/${repo.name}"
    }

    private suspend fun get(path: String, maxBytes: Int = 8 * 1024 * 1024): JsonElement {
        val request = HttpRequest.newBuilder(URI.create("https://api.github.com$path"))
            .timeout(Duration.ofSeconds(20))
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "candidate-screening")
            .GET()
            .apply { accessToken?.let { header("Authorization", "Bearer $it") } }
            .build()

        return try {
            withTimeoutOrNull(20_000) {
                runInterruptible(Dispatchers.IO) {
                    val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())

                    response.body().use { body ->
                        when (response.statusCode()) {
                            200 -> Unit
                            401, 404 -> throw RepositoryFetchException(
                                if (accessToken == null) "REPOSITORY_NOT_ACCESSIBLE" else "GITHUB_ACCESS_REVOKED"
                            )
                            409 -> throw RepositoryFetchException("REPOSITORY_EMPTY")
                            403 -> {
                                val limited = response.headers().firstValue("Retry-After").isPresent ||
                                    response.headers().firstValue("X-RateLimit-Remaining").orElse("") == "0"
                                if (accessToken != null && !limited) {
                                    throw RepositoryFetchException("GITHUB_ACCESS_REVOKED")
                                }
                                throw rateLimited(response)
                            }
                            429 -> throw rateLimited(response)
                            else -> throw RepositoryFetchException("GITHUB_UNAVAILABLE")
                        }

                        val bytes = body.readNBytes(maxBytes + 1)
                        if (bytes.size > maxBytes) {
                            throw RepositoryFetchException("GITHUB_RESPONSE_TOO_LARGE")
                        }

                        Json.parseToJsonElement(bytes.toString(Charsets.UTF_8))
                    }
                }
            } ?: throw RepositoryFetchException("GITHUB_TIMEOUT")
        } catch (_: IOException) {
            throw RepositoryFetchException("GITHUB_UNAVAILABLE")
        } catch (_: SerializationException) {
            invalidResponse()
        }
    }

    private fun JsonObject.text(name: String): String =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: invalidResponse()

    private fun rateLimited(response: HttpResponse<*>): RepositoryFetchException {
        val headers = response.headers()
        val seconds = headers.firstValue("Retry-After").orElse("").toLongOrNull()
            ?: headers.firstValue("X-RateLimit-Reset").orElse("").toLongOrNull()
                ?.let { it - Instant.now().epochSecond }
        return RepositoryFetchException("GITHUB_ACCESS_LIMITED", seconds?.coerceIn(0, 3600)?.times(1000))
    }

    private fun invalidResponse(): Nothing =
        throw RepositoryFetchException("GITHUB_INVALID_RESPONSE")
}
