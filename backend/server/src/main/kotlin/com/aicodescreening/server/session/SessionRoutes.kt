package com.aicodescreening.server.session

import com.aicodescreening.application.session.CreateSession
import com.aicodescreening.contracts.session.SessionResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post

fun Route.sessionRoutes(createSession: CreateSession) {
    post("/v1/sessions") {
        val session = createSession.execute()

        val response = SessionResponse(
            sessionId = session.sessionId.toString(),
            sessionToken = session.token,
            expiresAt = session.expiresAt.toString()
        )

        call.response.headers.append(
            HttpHeaders.CacheControl,
            "no-store"
        )
        call.respond(HttpStatusCode.Created, response)
    }
}
