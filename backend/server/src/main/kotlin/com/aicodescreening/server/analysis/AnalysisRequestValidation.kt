package com.aicodescreening.server.analysis

import com.aicodescreening.contracts.analysis.CreateAnalysisRequest
import com.aicodescreening.contracts.analysis.RepositoryAccessMode
import com.aicodescreening.contracts.error.FieldError
import com.aicodescreening.domain.analysis.GitHubRepository
import java.util.UUID

internal sealed interface AnalysisRequestValidation {
    data class Valid(
        val request: CreateAnalysisRequest,
        val idempotencyKey: UUID
    ) : AnalysisRequestValidation

    data class Invalid(
        val errors: List<FieldError>
    ) : AnalysisRequestValidation
}

internal fun validateAnalysisRequest(
    request: CreateAnalysisRequest,
    idempotencyKey: String?
): AnalysisRequestValidation {
    val errors = mutableListOf<FieldError>()
    val repository = GitHubRepository.parse(request.repositoryUrl)
    val roleText = request.roleText.trim()
    val key = parseUuid(idempotencyKey)
    val connectionId = parseUuid(request.githubConnectionId)

    if (repository == null) {
        errors.add(FieldError("repositoryUrl", "Укажите HTTPS-ссылку на репозиторий GitHub."))
    }
    if (roleText.length !in 2..120) {
        errors.add(FieldError("roleText", "Название должности должно содержать от 2 до 120 символов."))
    }
    if (key == null) {
        errors.add(FieldError("Idempotency-Key", "Укажите UUID в заголовке Idempotency-Key."))
    }

    val options = request.options
    if (!options.analyzeStructure && !options.analyzeTechnologies &&
        !options.analyzeKeyPlaces && !options.analyzeAiSignals
    ) {
        errors.add(FieldError("options", "Включите хотя бы один фактор анализа."))
    }

    if (request.accessMode == RepositoryAccessMode.PRIVATE && request.githubConnectionId == null) {
        errors.add(FieldError("githubConnectionId", "Подключите GitHub для доступа к приватному репозиторию."))
    } else if (request.githubConnectionId != null && connectionId == null) {
        errors.add(FieldError("githubConnectionId", "Идентификатор подключения должен быть UUID."))
    }

    if (repository == null || key == null || errors.isNotEmpty()) {
        return AnalysisRequestValidation.Invalid(errors)
    }

    return AnalysisRequestValidation.Valid(
        request = request.copy(
            repositoryUrl = repository.url,
            roleText = roleText,
            githubConnectionId = connectionId?.toString()
        ),
        idempotencyKey = key
    )
}

private fun parseUuid(value: String?): UUID? {
    val text = value?.trim() ?: return null

    return try {
        UUID.fromString(text).takeIf { it.toString().equals(text, ignoreCase = true) }
    } catch (_: IllegalArgumentException) {
        null
    }
}