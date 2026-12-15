package com.aicodescreening.server.account

import com.aicodescreening.application.account.AccountException
import com.aicodescreening.application.account.AccountHistory
import com.aicodescreening.application.account.AccountService
import com.aicodescreening.server.session.SESSION_AUTH
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun Route.accountHistoryRoutes(accounts: AccountService, history: AccountHistory) {
    authenticate(SESSION_AUTH) {
        get("/v1/account/history") {
            call.accountResponse {
                val owner = accounts.profile(sessionId()).id
                respondText(history.list(owner).joinToString(",", "[", "]"), ContentType.Application.Json)
            }
        }
        put("/v1/account/history/{id}") {
            call.accountResponse {
                val owner = accounts.profile(sessionId()).id
                val id = historyId()
                val input = body<JsonObject>(524_288)
                val item = input["item"] as? JsonObject ?: invalidReport()
                val record = input["record"] as? JsonObject ?: invalidReport()
                val analysis = record["analysis"] as? JsonObject ?: invalidReport()
                if ((item["id"] as? JsonPrimitive)?.content != id || (analysis["id"] as? JsonPrimitive)?.content != id ||
                    item.toString().length > 4096
                ) invalidReport()
                history.save(owner, id, item.toString(), record.toString())
                respond(HttpStatusCode.NoContent)
            }
        }
        get("/v1/account/history/{id}") {
            call.accountResponse {
                val owner = accounts.profile(sessionId()).id
                val value = history.load(owner, historyId())
                if (value == null) respond(HttpStatusCode.NotFound) else respondText(value, ContentType.Application.Json)
            }
        }
        delete("/v1/account/history/{id}") {
            call.accountResponse {
                history.delete(accounts.profile(sessionId()).id, historyId())
                respond(HttpStatusCode.NoContent)
            }
        }
    }
}

private fun ApplicationCall.historyId(): String = parameters["id"]
    ?.takeIf { it.length in 1..200 && it.all { c -> c.isLetterOrDigit() || c in "-_./@" } }
    ?: invalidReport()

private fun invalidReport(): Nothing = throw AccountException("INVALID_REPORT", "Проверьте данные отчёта.")
