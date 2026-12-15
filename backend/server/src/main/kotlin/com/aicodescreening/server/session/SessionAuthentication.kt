package com.aicodescreening.server.session

import com.aicodescreening.application.session.AuthenticateSession
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.bearer

internal const val SESSION_AUTH = "session"

internal fun Application.configureSessionAuthentication(
    authenticateSession: AuthenticateSession
) {
    install(Authentication) {
        bearer(SESSION_AUTH) {
            realm = "candidate-screening"
            authenticate { credentials ->
                authenticateSession.execute(credentials.token)
                    ?.let { sessionId -> UserIdPrincipal(sessionId.toString()) }
            }
        }
    }
}