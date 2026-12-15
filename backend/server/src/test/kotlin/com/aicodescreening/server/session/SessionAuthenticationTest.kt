package com.aicodescreening.server.session

import com.aicodescreening.application.session.ActiveSessionRepository
import com.aicodescreening.application.session.AuthenticateSession
import com.aicodescreening.infrastructure.session.SecureSessionTokens
import com.aicodescreening.server.module
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SessionAuthenticationTest {
    @Test
    fun requiresValidBearerToken() = testApplication {
        val tokens = SecureSessionTokens()
        val token = tokens.generate()
        val expectedHash = tokens.hash(token)
        val sessionId = UUID.randomUUID()

        val activeSessions = object : ActiveSessionRepository {
            override suspend fun renewIfActive(
                tokenHash: String,
                now: Instant,
                newExpiry: Instant
            ): UUID? = sessionId.takeIf { tokenHash == expectedHash }
        }
        application {
            configureSessionAuthentication(AuthenticateSession(activeSessions, tokens))
            module()

            routing {
                authenticate(SESSION_AUTH) {
                    get("/test/protected") {
                        val principal = checkNotNull(call.principal<UserIdPrincipal>())
                        call.respondText(principal.name)
                    }
                }
            }
        }

        val missing = client.get("/test/protected")
        assertEquals(HttpStatusCode.Unauthorized, missing.status)
        val challenge = assertNotNull(missing.headers[HttpHeaders.WWWAuthenticate])
        assertTrue(challenge.startsWith("Bearer"))

        val invalid = client.get("/test/protected") {
            bearerAuth("invalid-token")
        }
        assertEquals(HttpStatusCode.Unauthorized, invalid.status)
        val error = Json.parseToJsonElement(invalid.bodyAsText()).jsonObject
        assertEquals("INVALID_SESSION", error.getValue("code").jsonPrimitive.content)

        val valid = client.get("/test/protected") {
            bearerAuth(token)
        }
        assertEquals(HttpStatusCode.OK, valid.status)
        assertEquals(sessionId.toString(), valid.bodyAsText())
    }
}
