package com.aicodescreening.infrastructure.ai

import com.aicodescreening.application.analysis.AiQuestionDraft
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private val responseJson = Json { ignoreUnknownKeys = true }
private val jsonFence = Regex("(?is)```(?:json)?[ \\t]*\\r?\\n(.*?)```")
private val numberedLine = Regex("""^\s*(?:\*\*)?(\d{1,2})[.)](?:\*\*)?\s+(.+?)\s*$""")

internal fun parseGigaChatQuestions(content: String): List<AiQuestionDraft>? {
    val text = content.trim().removePrefix("\uFEFF").trim()
    decodeQuestions(text)?.let { return it }

    for (match in jsonFence.findAll(text)) {
        decodeQuestions(match.groupValues[1].trim())?.let { return it }
    }

    val start = text.indexOfFirst { it == '{' || it == '[' }
    if (start >= 0) {
        val end = text.lastIndexOf(if (text[start] == '{') '}' else ']')
        if (end > start) decodeQuestions(text.substring(start, end + 1))?.let { return it }
    }

    return text.lineSequence().mapNotNull { line ->
        val match = numberedLine.matchEntire(line) ?: return@mapNotNull null
        val question = match.groupValues[2].trim().removeSurrounding("**").trim()
        if (!question.endsWith('?')) return@mapNotNull null
        AiQuestionDraft(match.groupValues[1].toInt(), question)
    }.toList().takeIf { it.isNotEmpty() }
}

private fun decodeQuestions(candidate: String): List<AiQuestionDraft>? = try {
    when (candidate.firstOrNull()) {
        '{' -> responseJson.decodeFromString<QuestionEnvelope>(candidate).questions
        '[' -> responseJson.decodeFromString<List<AiQuestionDraft>>(candidate)
        else -> null
    }
} catch (_: SerializationException) {
    null
}

@Serializable
private data class QuestionEnvelope(val questions: List<AiQuestionDraft>)
