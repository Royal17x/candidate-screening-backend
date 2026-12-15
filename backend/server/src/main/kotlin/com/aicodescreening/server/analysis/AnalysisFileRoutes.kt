package com.aicodescreening.server.analysis

import com.aicodescreening.application.analysis.AnalysisFileError
import com.aicodescreening.application.analysis.AnalysisFileException
import com.aicodescreening.application.analysis.MAX_FILE_PAGE_LINES
import com.aicodescreening.application.analysis.ReadAnalysisFile
import com.aicodescreening.application.analysis.RepositoryFetchException
import com.aicodescreening.contracts.analysis.AnalysisFileResponse
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

internal fun Route.analysisFileRoutes(readFile: ReadAnalysisFile) {
    get("/v1/analyses/{id}/files/{fileId}") {
        val analysisId = parseAnalysisId(call.parameters["id"])
        val fileId = parseAnalysisId(call.parameters["fileId"])
        if (analysisId == null || fileId == null) {
            call.respondFileError(AnalysisFileError.FILE_NOT_FOUND)
            return@get
        }

        val query = call.request.queryParameters
        val fromLine = (query["fromLine"] ?: "1").toIntOrNull()
        val limit = (query["limit"] ?: "100").toIntOrNull()
        if (fromLine == null || fromLine < 1 || limit == null || limit !in 1..MAX_FILE_PAGE_LINES) {
            call.respondAnalysisError(
                HttpStatusCode.BadRequest,
                "INVALID_LINE_RANGE",
                "Укажите fromLine от 1 и limit от 1 до $MAX_FILE_PAGE_LINES."
            )
            return@get
        }

        try {
            val file = readFile.execute(call.ownerSessionId(), analysisId, fileId, fromLine, limit)
            call.respond(
                AnalysisFileResponse(
                    commitSha = file.commitSha,
                    path = file.path,
                    sizeBytes = file.sizeBytes,
                    fromLine = file.fromLine,
                    totalLines = file.totalLines,
                    lines = file.lines
                )
            )
        } catch (error: AnalysisFileException) {
            call.respondFileError(error.error)
        } catch (error: RepositoryFetchException) {
            when (error.code) {
                "GITHUB_ACCESS_REVOKED" -> call.respondGitHubAccessRevoked()
                "GITHUB_UNAVAILABLE", "GITHUB_TIMEOUT", "GITHUB_ACCESS_LIMITED" ->
                    call.respondAnalysisError(
                        HttpStatusCode.ServiceUnavailable,
                        error.code,
                        "Не удалось получить файл с GitHub. Попробуйте позже.",
                        retryable = true
                    )
                else ->
                    call.respondAnalysisError(
                        HttpStatusCode.BadGateway,
                        error.code,
                        "GitHub не вернул содержимое файла."
                    )
            }
        }
    }
}

private suspend fun ApplicationCall.respondFileError(error: AnalysisFileError) {
    val status = when (error) {
        AnalysisFileError.FILE_NOT_FOUND, AnalysisFileError.FILE_SOURCE_NOT_FOUND -> HttpStatusCode.NotFound
        AnalysisFileError.ANALYSIS_EXPIRED -> HttpStatusCode.Gone
        AnalysisFileError.GITHUB_ACCESS_REVOKED -> HttpStatusCode.Forbidden
        else -> HttpStatusCode.UnprocessableEntity
    }
    val message = when (error) {
        AnalysisFileError.FILE_NOT_FOUND -> "Файл не найден."
        AnalysisFileError.FILE_SOURCE_NOT_FOUND -> "Файл больше недоступен на GitHub."
        AnalysisFileError.FILE_TOO_LARGE -> "Размер файла превышает 256 КиБ."
        AnalysisFileError.FILE_NOT_TEXT -> "Файл не удалось прочитать как текст UTF-8."
        AnalysisFileError.FILE_NOT_SUPPORTED -> "Этот тип файла недоступен для просмотра."
        AnalysisFileError.ANALYSIS_EXPIRED -> "Срок хранения анализа истёк."
        AnalysisFileError.GITHUB_ACCESS_REVOKED -> "Доступ к репозиторию отозван."
    }
    respondAnalysisError(status, error.name, message)
}
