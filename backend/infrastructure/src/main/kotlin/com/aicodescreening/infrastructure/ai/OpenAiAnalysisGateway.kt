package com.aicodescreening.infrastructure.ai

import com.aicodescreening.application.analysis.AiAnalysisException
import com.aicodescreening.application.analysis.AiAnalysisGateway
import com.aicodescreening.application.analysis.AiQuestionDraft
import com.aicodescreening.application.analysis.AiQuestionTopic
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal class OpenAiAnalysisGateway(
    private val key: String,
    private val model: String,
    private val budget: PostgresAiBudget
) : AiAnalysisGateway {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    override suspend fun questions(topics: List<AiQuestionTopic>, level: String): List<AiQuestionDraft> {
        val safeLevel = if (level in setOf("JUNIOR", "MIDDLE", "SENIOR")) level else "MIDDLE"
        val input = "Уровень: $safeLevel. Темы: ${Json.encodeToString(topics)}"
        check(input.encodeToByteArray().size <= 1024)
        if (!budget.reserve(4096)) throw AiAnalysisException("AI_BUDGET_EXCEEDED")

        val payload = buildJsonObject {
            put("model", model)
            put("store", false)
            put("max_output_tokens", 1000)
            put("instructions", instructions)
            put("input", input)
            putJsonObject("text") {
                putJsonObject("format") {
                    put("type", "json_schema")
                    put("name", "interview_questions")
                    put("strict", true)
                    put("schema", questionSchema)
                }
            }
        }
        val request = HttpRequest.newBuilder(URI.create("https://api.openai.com/v1/responses"))
            .timeout(Duration.ofSeconds(40))
            .header("Authorization", "Bearer $key")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
            .build()
        val body = try {
            withTimeoutOrNull(40_000) {
                runInterruptible(Dispatchers.IO) {
                    val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
                    response.body().use { stream ->
                        if (response.statusCode() !in 200..299) throw AiAnalysisException("AI_UNAVAILABLE")
                        val bytes = stream.readNBytes(65_537)
                        if (bytes.size > 65_536) throw AiAnalysisException("AI_INVALID_RESPONSE")
                        bytes.decodeToString()
                    }
                }
            } ?: throw AiAnalysisException("AI_TIMEOUT")
        } catch (_: IOException) {
            throw AiAnalysisException("AI_UNAVAILABLE")
        }
        return parse(body)
    }

    private fun parse(body: String): List<AiQuestionDraft> {
        try {
            val response = Json.parseToJsonElement(body) as? JsonObject ?: invalid()
            if ((response["status"] as? JsonPrimitive)?.content != "completed") invalid()
            val output = response["output"] as? JsonArray ?: invalid()
            val text = output.filterIsInstance<JsonObject>()
                .flatMap { (it["content"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>() }
                .filter { (it["type"] as? JsonPrimitive)?.content == "output_text" }
                .mapNotNull { (it["text"] as? JsonPrimitive)?.content }
                .singleOrNull() ?: invalid()
            return Json.decodeFromString<Drafts>(text).questions
        } catch (_: SerializationException) {
            invalid()
        }
    }

    private fun invalid(): Nothing = throw AiAnalysisException("AI_INVALID_RESPONSE")

    @Serializable
    private data class Drafts(val questions: List<AiQuestionDraft>)

    private companion object {
        const val instructions = "Напиши по одному вопросу на русском для каждой пронумерованной темы. " +
            "Вопрос должен проверять понимание решения на заданном уровне. Сохрани номера. " +
            "Не утверждай фактов о проекте и не предполагай наличие конкретной библиотеки."
        val questionSchema = Json.parseToJsonElement(
            """{"type":"object","properties":{"questions":{"type":"array","items":{"type":"object","properties":{"number":{"type":"integer"},"text":{"type":"string"}},"required":["number","text"],"additionalProperties":false}}},"required":["questions"],"additionalProperties":false}"""
        )
    }
}
