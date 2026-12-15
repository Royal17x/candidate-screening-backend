package com.aicodescreening.infrastructure.github

import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

internal class GitHubUserToken(val value: String, val lifetimeSeconds: Long)

internal interface GitHubOAuth {
    fun authorizationUrl(state: String, challenge: String): String
    suspend fun exchange(code: String, verifier: String): GitHubUserToken?
}

internal class GitHubAppOAuth(
    private val clientId: String,
    private val clientSecret: String,
    private val callbackUrl: String
) : GitHubOAuth {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    override fun authorizationUrl(state: String, challenge: String): String {
        val query = form(
            "client_id" to clientId, "redirect_uri" to callbackUrl, "state" to state,
            "code_challenge" to challenge, "code_challenge_method" to "S256"
        )
        return "https://github.com/login/oauth/authorize?$query"
    }

    override suspend fun exchange(code: String, verifier: String): GitHubUserToken? {
        val body = form(
            "client_id" to clientId, "client_secret" to clientSecret,
            "code" to code, "redirect_uri" to callbackUrl, "code_verifier" to verifier
        )
        val request = HttpRequest.newBuilder(URI.create("https://github.com/login/oauth/access_token"))
            .timeout(Duration.ofSeconds(15))
            .header("Accept", "application/json")
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()

        return try {
            withTimeoutOrNull(15_000) {
                runInterruptible(Dispatchers.IO) {
                    val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
                    response.body().use { stream ->
                        if (response.statusCode() != 200) return@runInterruptible null
                        val bytes = stream.readNBytes(16_385)
                        if (bytes.size > 16_384) return@runInterruptible null
                        val json = Json.parseToJsonElement(bytes.decodeToString()) as? JsonObject
                            ?: return@runInterruptible null
                        val token = (json["access_token"] as? JsonPrimitive)?.content
                            ?.takeIf { it.startsWith("ghu_") && it.length in 20..512 }
                            ?: return@runInterruptible null
                        val seconds = (json["expires_in"] as? JsonPrimitive)?.longOrNull ?: 28_800
                        GitHubUserToken(token, seconds.coerceIn(1, 28_800))
                    }
                }
            }
        } catch (_: IOException) {
            null
        } catch (_: SerializationException) {
            null
        }
    }

    private fun form(vararg fields: Pair<String, String>): String =
        fields.joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, Charsets.UTF_8)}" }
}
