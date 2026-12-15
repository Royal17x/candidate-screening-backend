package com.aicodescreening.application.analysis

import kotlinx.serialization.Serializable

fun interface AiAnalysisGateway {
    suspend fun questions(topics: List<AiQuestionTopic>, level: String): List<AiQuestionDraft>
}

interface GigaChatGateway : AiAnalysisGateway {
    suspend fun checkConnection()
}

@Serializable
data class AiQuestionTopic(
    val number: Int,
    val topic: String,
    val role: String? = null,
    val excerpt: String? = null
)

@Serializable
data class AiQuestionDraft(val number: Int, val text: String)

class AiAnalysisException(val code: String, val detail: String? = null) : RuntimeException(code)
