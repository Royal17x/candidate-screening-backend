package com.aicodescreening.infrastructure.ai

import com.aicodescreening.application.analysis.AiAnalysisException
import com.aicodescreening.application.analysis.AiQuestionTopic
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpTimeoutException
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GigaChatAnalysisGatewayTest {
    @Test
    fun retriesOnlyConnectionTimeouts() {
        var attempts = 0
        val answer = retryGigaChatConnect {
            if (++attempts < 3) throw HttpConnectTimeoutException("Connection unavailable")
            "ready"
        }
        assertEquals("ready", answer)
        assertEquals(3, attempts)

        attempts = 0
        assertFailsWith<HttpTimeoutException> {
            retryGigaChatConnect {
                attempts++
                throw HttpTimeoutException("Response was not received")
            }
        }
        assertEquals(1, attempts)
    }

    @Test
    fun usesPersonalScopeAndReusesTokenForGeneration() = runBlocking {
        val oauthRequests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/oauth") { call ->
            oauthRequests.incrementAndGet()
            val valid = call.requestMethod == "POST" &&
                call.requestHeaders.getFirst("Authorization") == "Basic test-auth" &&
                !call.requestHeaders.getFirst("RqUID").isNullOrBlank() &&
                call.requestBody.bufferedReader().use { it.readText() } == "scope=GIGACHAT_API_PERS"
            val expires = Instant.now().plusSeconds(1_800).toEpochMilli()
            call.reply(if (valid) 200 else 401, """{"access_token":"test-access","expires_at":$expires}""")
        }
        server.createContext("/v1/models") { call ->
            val authorized = call.requestHeaders.getFirst("Authorization") == "Bearer test-access"
            call.reply(if (authorized) 200 else 401, """{"data":[{"id":"GigaChat-2-Pro"}]}""")
        }
        server.createContext("/v1/chat/completions") { call ->
            val body = call.requestBody.bufferedReader().use { it.readText() }
            val payload = Json.parseToJsonElement(body).jsonObject
            val userInput = payload.getValue("messages").jsonArray.last().jsonObject
                .getValue("content").jsonPrimitive.content
            val valid = call.requestHeaders.getFirst("Authorization") == "Bearer test-access" &&
                "launch" in userInput && "ANDROID" in userInput
            call.reply(
                if (valid) 200 else 400,
                """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"{\"questions\":[{\"number\":1,\"text\":\"Когда отменяется корутина?\"}]}"} }],"usage":{"total_tokens":193}}"""
            )
        }
        server.start()
        try {
            val recorded = mutableListOf<Long>()
            val gateway = gateway(server, recordUsage = { recorded += it }) { tokens -> tokens == 12_000L }
            gateway.checkConnection()
            val result = gateway.questions(listOf(AiQuestionTopic(1, "ASYNC", "ANDROID", "launch { run() }")), "MIDDLE")
            assertEquals(1, result.single().number)
            assertTrue("корутина" in result.single().text)
            assertEquals(1, oauthRequests.get())
            assertEquals(listOf(193L), recorded)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun retriesModelCheckOnceAfterATemporaryFailure() = runBlocking {
        val modelRequests = AtomicInteger()
        val oauthRequests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/oauth") { call ->
            oauthRequests.incrementAndGet()
            val expires = Instant.now().plusSeconds(1_800).toEpochMilli()
            call.reply(200, """{"access_token":"test-access","expires_at":$expires}""")
        }
        server.createContext("/v1/models") { call ->
            if (modelRequests.incrementAndGet() == 1) call.reply(503, "{}")
            else call.reply(200, """{"data":[{"id":"GigaChat-2-Pro"}]}""")
        }
        server.start()
        try {
            gateway(server) { false }.checkConnection()
            assertEquals(2, modelRequests.get())
            assertEquals(1, oauthRequests.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun readsProviderBalanceWithoutRecordingAnyConsumption() = runBlocking {
        val recorded = mutableListOf<Long>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/oauth") { call ->
            val expires = Instant.now().plusSeconds(1_800).toEpochMilli()
            call.reply(200, """{"access_token":"test-access","expires_at":$expires}""")
        }
        server.createContext("/v1/balance") { call ->
            call.reply(200, """{"balance":[{"usage":"GigaChat-2-Pro","value":750}]}""")
        }
        server.start()
        try {
            val entry = gateway(server, recordUsage = { recorded += it }) { false }.remainingBalance().single()
            assertEquals("GigaChat-2-Pro", entry.model)
            assertEquals(750L, entry.tokens)
            assertTrue(recorded.isEmpty())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun rejectsInvalidCredentialsWithoutGenerating() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/oauth") { it.reply(401, "{}") }
        server.start()
        try {
            val error = assertFailsWith<AiAnalysisException> { gateway(server) { false }.checkConnection() }
            assertEquals("AI_AUTH_FAILED", error.code)
        } finally {
            server.stop(0)
        }
    }

    private fun gateway(
        server: HttpServer,
        recordUsage: suspend (Long) -> Unit = {},
        reserve: suspend (Long) -> Boolean
    ): GigaChatAnalysisGateway {
        val base = "http://127.0.0.1:${server.address.port}"
        return GigaChatAnalysisGateway(
            "test-auth", "GIGACHAT_API_PERS", "GigaChat-2-Pro", reserve, HttpClient.newHttpClient(),
            URI.create("$base/oauth"), URI.create("$base/v1/"), recordUsage
        )
    }

    private fun HttpExchange.reply(status: Int, body: String) {
        val bytes = body.encodeToByteArray()
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }
}
