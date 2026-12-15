package com.aicodescreening.server.analysis

import com.aicodescreening.application.analysis.AnalysisRepository
import com.aicodescreening.application.analysis.Analysis
import com.aicodescreening.application.analysis.CreateAnalysisResult
import com.aicodescreening.application.analysis.NewAnalysis
import com.aicodescreening.application.analysis.ReadAnalysisFile
import com.aicodescreening.contracts.analysis.AnalysisStatus
import com.aicodescreening.contracts.analysis.AnalysisStatusResponse
import com.aicodescreening.contracts.analysis.CreateAnalysisRequest
import com.aicodescreening.contracts.analysis.CreateAnalysisResponse
import com.aicodescreening.contracts.analysis.RepositoryAccessMode
import com.aicodescreening.contracts.error.ApiError
import com.aicodescreening.contracts.error.FieldError
import com.aicodescreening.contracts.analysis.AnalysisTreeEntry
import com.aicodescreening.contracts.analysis.AnalysisTreeResponse
import com.aicodescreening.server.session.SESSION_AUTH
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.delete
import io.ktor.server.routing.post
import java.util.UUID
import kotlinx.serialization.json.Json

private val settingsJson = Json { encodeDefaults = true }

internal fun Route.analysisRoutes(repository: AnalysisRepository, readFile: ReadAnalysisFile? = null) {
    authenticate(SESSION_AUTH) {
        post("/v1/analyses") {
            val request = try {
                call.receive<CreateAnalysisRequest>()
            } catch (_: BadRequestException) {
                call.respondAnalysisError(
                    HttpStatusCode.BadRequest,
                    "INVALID_JSON",
                    "Проверьте формат и поля JSON."
                )
                return@post
            }

            val validation = validateAnalysisRequest(
                request,
                call.request.headers["Idempotency-Key"]
            )

            if (validation is AnalysisRequestValidation.Invalid) {
                call.respondAnalysisError(
                    HttpStatusCode.UnprocessableEntity,
                    "VALIDATION_ERROR",
                    "Проверьте параметры анализа.",
                    fieldErrors = validation.errors
                )
                return@post
            }

            val valid = validation as AnalysisRequestValidation.Valid
            val result = repository.create(
                NewAnalysis(
                    ownerSessionId = call.ownerSessionId(),
                    idempotencyKey = valid.idempotencyKey,
                    repositoryUrl = valid.request.repositoryUrl,
                    accessMode = valid.request.accessMode.name,
                    githubConnectionId = if (valid.request.accessMode == RepositoryAccessMode.PRIVATE) {
                        valid.request.githubConnectionId?.let(UUID::fromString)
                    } else null,
                    settingsJson = settingsJson.encodeToString(
                        CreateAnalysisRequest.serializer(),
                        valid.request
                    )
                )
            )

            when (result) {
                is CreateAnalysisResult.Accepted -> {
                    val analysis = result.analysis
                    call.respond(
                        HttpStatusCode.Accepted,
                        CreateAnalysisResponse(
                            analysisId = analysis.id.toString(),
                            status = AnalysisStatus.valueOf(analysis.status),
                            statusUrl = "/v1/analyses/${analysis.id}",
                            createdAt = analysis.createdAt.toString()
                        )
                    )
                }

                CreateAnalysisResult.IdempotencyConflict -> call.respondAnalysisError(
                    HttpStatusCode.Conflict,
                    "IDEMPOTENCY_CONFLICT",
                    "Этот ключ уже использован для анализа с другими параметрами."
                )

                CreateAnalysisResult.ActiveAnalysisExists -> call.respondAnalysisError(
                    HttpStatusCode.Conflict,
                    "ACTIVE_ANALYSIS_EXISTS",
                    "У этой сессии уже есть активный анализ."
                )

                CreateAnalysisResult.RepositoryAccessDenied -> call.respondGitHubAccessRevoked()

                is CreateAnalysisResult.RateLimited -> {
                    call.response.headers.append(
                        HttpHeaders.RetryAfter,
                        result.retryAfterSeconds.toString()
                    )
                    val message = if (result.code == "QUEUE_FULL") {
                        "Очередь анализа заполнена. Попробуйте позже."
                    } else {
                        "Исчерпан лимит анализов за час. Попробуйте позже."
                    }
                    call.respondAnalysisError(
                        HttpStatusCode.TooManyRequests,
                        result.code,
                        message,
                        retryable = true
                    )
                }
            }
        }

        get("/v1/analyses/{id}") {
            val id = parseAnalysisId(call.parameters["id"])
            val analysis = id?.let { repository.findByOwnerAndId(call.ownerSessionId(), it) }

            if (analysis == null) {
                call.respondAnalysisError(
                    HttpStatusCode.NotFound,
                    "ANALYSIS_NOT_FOUND",
                    "Анализ не найден."
                )
                return@get
            }

            if (analysis.isExpired()) {
                call.respondExpiredAnalysis()
                return@get
            }
            if (analysis.repositoryAccessRevoked) {
                call.respondGitHubAccessRevoked()
                return@get
            }
            val warnings = repository.findReport(call.ownerSessionId(), analysis.id)?.warnings
            call.respond(analysis.toStatusResponse(warnings))
        }

        get("/v1/analyses/{id}/tree") {
            val id = parseAnalysisId(call.parameters["id"])
            val owner = call.ownerSessionId()

            val analysis = id?.let { repository.findByOwnerAndId(owner, it) }
            if (id == null || analysis == null) {
                call.respondAnalysisError(
                    HttpStatusCode.NotFound,
                    "ANALYSIS_NOT_FOUND",
                    "Анализ не найден."
                )
                return@get
            }
            if (analysis.isExpired()) {
                call.respondExpiredAnalysis()
                return@get
            }

            if (analysis.repositoryAccessRevoked) {
                call.respondGitHubAccessRevoked()
                return@get
            }
            val query = call.request.queryParameters
            val rawLimit = query["limit"]
            val limit = rawLimit?.toIntOrNull() ?: if (rawLimit == null) 100 else 0
            val cursor = query["cursor"]

            if (limit !in 1..500 || (cursor != null && cursor.toByteArray().size > 2_000)) {
                call.respondAnalysisError(
                    HttpStatusCode.BadRequest,
                    "INVALID_TREE_PAGE",
                    "Проверьте параметры страницы дерева."
                )
                return@get
            }

            val page = repository.findTree(owner, id, cursor, limit)
            if (page == null) {
                call.respondAnalysisError(
                    HttpStatusCode.Conflict,
                    "ANALYSIS_NOT_READY",
                    "Дерево проекта пока недоступно."
                )
                return@get
            }

            call.respond(
                AnalysisTreeResponse(
                    commitSha = page.commitSha,
                    entries = page.entries.map { entry ->
                        AnalysisTreeEntry(
                            path = entry.path,
                            kind = entry.kind,
                            mode = entry.mode,
                            sizeBytes = entry.sizeBytes,
                            fileId = entry.fileId?.takeIf { entry.kind == "blob" }?.toString()
                        )
                    },
                    nextCursor = page.nextCursor,
                    truncated = page.truncated
                )
            )
        }
        post("/v1/analyses/{id}/cancel") {
            val analysis = parseAnalysisId(call.parameters["id"])
                ?.let { repository.cancel(call.ownerSessionId(), it) }
            when {
                analysis == null -> call.respondAnalysisNotFound()
                analysis.isExpired() -> call.respondExpiredAnalysis()
                else -> call.respond(analysis.toStatusResponse(
                    repository.findReport(call.ownerSessionId(), analysis.id)?.warnings
                ))
            }
        }

        get("/v1/analyses/{id}/report") {
            val owner = call.ownerSessionId()
            val id = parseAnalysisId(call.parameters["id"])
            val analysis = id?.let { repository.findByOwnerAndId(owner, it) }
            if (id == null || analysis == null) {
                call.respondAnalysisNotFound()
                return@get
            }
            if (analysis.isExpired()) {
                call.respondExpiredAnalysis()
                return@get
            }
            if (analysis.repositoryAccessRevoked) {
                call.respondGitHubAccessRevoked()
                return@get
            }
            val report = repository.findReport(owner, id)
            if (report == null) {
                call.respondAnalysisError(
                    HttpStatusCode.Conflict, "REPORT_NOT_AVAILABLE", "Отчёт ещё недоступен."
                )
            } else {
                call.respond(report)
            }
        }

        delete("/v1/analyses/{id}") {
            val id = parseAnalysisId(call.parameters["id"])
            if (id == null || !repository.delete(call.ownerSessionId(), id)) {
                call.respondAnalysisNotFound()
            } else {
                call.respond(HttpStatusCode.NoContent)
            }
        }

        if (readFile != null) {
            analysisFileRoutes(readFile)
        }
    }
}

private fun Analysis.toStatusResponse(reportWarnings: List<String>? = null) =
    AnalysisStatusResponse(
        analysisId = id.toString(),
        status = AnalysisStatus.valueOf(status),
        createdAt = createdAt.toString(),
        stage = stage,
        progressPercent = progressPercent,
        cancelRequested = false,
        warnings = reportWarnings ?: if (status == "PARTIAL") {
            listOf("Дерево репозитория готово. Отчёт пока недоступен.")
        } else {
            emptyList()
        },
        failureCode = failureCode,
        expiresAt = expiresAt?.toString()
    )

internal suspend fun ApplicationCall.respondAnalysisNotFound() =
    respondAnalysisError(HttpStatusCode.NotFound, "ANALYSIS_NOT_FOUND", "Анализ не найден.")

internal suspend fun ApplicationCall.respondExpiredAnalysis() =
    respondAnalysisError(HttpStatusCode.Gone, "ANALYSIS_EXPIRED", "Срок хранения анализа истёк.")

internal suspend fun ApplicationCall.respondGitHubAccessRevoked() =
    respondAnalysisError(HttpStatusCode.Forbidden, "GITHUB_ACCESS_REVOKED", "Привяжите GitHub и проверьте доступ приложения к репозиторию.")

internal fun ApplicationCall.ownerSessionId(): UUID =
    UUID.fromString(checkNotNull(principal<UserIdPrincipal>()).name)

internal fun parseAnalysisId(value: String?): UUID? {
    if (value == null) return null

    return try {
        UUID.fromString(value).takeIf { it.toString().equals(value, ignoreCase = true) }
    } catch (_: IllegalArgumentException) {
        null
    }
}

internal suspend fun ApplicationCall.respondAnalysisError(
    status: HttpStatusCode,
    code: String,
    message: String,
    retryable: Boolean = false,
    fieldErrors: List<FieldError> = emptyList()
) {
    respond(
        status,
        ApiError(
            code = code,
            message = message,
            retryable = retryable,
            requestId = UUID.randomUUID().toString(),
            fieldErrors = fieldErrors
        )
    )
}
