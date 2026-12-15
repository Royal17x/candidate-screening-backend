package com.aicodescreening.server.analysis

import com.aicodescreening.application.analysis.GitHubConnections
import com.aicodescreening.contracts.analysis.GitHubAuthorizationResponse
import com.aicodescreening.contracts.analysis.GitHubConnectionResponse
import com.aicodescreening.server.session.SESSION_AUTH
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post

internal fun Route.githubConnectionRoutes(connections: GitHubConnections?) {
    authenticate(SESSION_AUTH) {
        post("/v1/github/connections") {
            if (connections == null) {
                call.respondAnalysisError(
                    HttpStatusCode.ServiceUnavailable,
                    "GITHUB_APP_NOT_CONFIGURED",
                    "Подключение GitHub пока недоступно."
                )
                return@post
            }
            val result = connections.start(call.ownerSessionId())
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(
                HttpStatusCode.Created,
                GitHubAuthorizationResponse(result.connectionId.toString(), result.authorizationUrl)
            )
        }

        get("/v1/github/connections/{id}") {
            val id = parseAnalysisId(call.parameters["id"])
            val status = id?.let { connections?.status(call.ownerSessionId(), it) }
            if (status == null) {
                call.respondAnalysisError(HttpStatusCode.NotFound, "GITHUB_CONNECTION_NOT_FOUND", "Подключение не найдено.")
            } else {
                call.respond(GitHubConnectionResponse(id.toString(), status))
            }
        }

        delete("/v1/github/connections/{id}") {
            val id = parseAnalysisId(call.parameters["id"])
            if (id == null || connections?.revoke(call.ownerSessionId(), id) != true) {
                call.respondAnalysisError(HttpStatusCode.NotFound, "GITHUB_CONNECTION_NOT_FOUND", "Подключение не найдено.")
            } else {
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }

    get("/v1/github/callback") {
        val state = call.request.queryParameters["state"]
        val code = call.request.queryParameters["code"]
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.response.header("Referrer-Policy", "no-referrer")
        if (state != null && connections?.complete(state, code) == true) {
            call.respondText("GitHub подключён. Можно вернуться в приложение.")
        } else {
            call.respondText(
                "Подключить GitHub не удалось. Вернитесь в приложение и попробуйте снова.",
                status = HttpStatusCode.BadRequest
            )
        }
    }
}
