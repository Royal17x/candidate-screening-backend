package com.aicodescreening.server.session

import com.aicodescreening.application.session.CreateSession
import com.aicodescreening.application.session.SessionRepository
import com.aicodescreening.domain.session.Session
import com.aicodescreening.infrastructure.session.SecureSessionTokens
import com.aicodescreening.server.module
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import io.ktor.client.request.get
import io.ktor.client.request.post

class SessionRoutesTest {
    @Test
    fun createsSessionAndReturnsToken() = testApplication {
        var savedSession: Session? = null
        val repository = object : SessionRepository {
            override suspend fun create(session: Session) {
                savedSession = session
            }
        }
        val tokens = SecureSessionTokens()

        application {
            module(CreateSession(repository, tokens))
        }

        val response = client.post("/v1/sessions")

        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        assertTrue(
            response.headers[HttpHeaders.ContentType]
                ?.substringBefore(';') == "application/json"
        )

        val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
        val saved = assertNotNull(savedSession)
        val token = body.getValue("sessionToken").jsonPrimitive.content

        assertTrue(token.isNotBlank())
        assertEquals(saved.id.toString(), body.getValue("sessionId").jsonPrimitive.content)
        assertEquals(saved.expiresAt.toString(), body.getValue("expiresAt").jsonPrimitive.content)
        assertEquals(tokens.hash(token), saved.tokenHash)
        assertEquals(setOf("sessionId", "sessionToken", "expiresAt"), body.keys)
    }
    @Test
    fun rejectsRequestsAboveSessionLimit() = testApplication {
        var createdSessions = 0
        val repository = object : SessionRepository {
            override suspend fun create(session: Session) {
                createdSessions++
            }
        }

        application {
            module(
                CreateSession(repository, SecureSessionTokens()),
                sessionRequestsPerHour = 1
            )
        }

        assertEquals(HttpStatusCode.Created, client.post("/v1/sessions").status)

        val response = client.post("/v1/sessions")

        assertEquals(HttpStatusCode.TooManyRequests, response.status)
        val retryAfter = assertNotNull(response.headers[HttpHeaders.RetryAfter]?.toLongOrNull())
        assertTrue(retryAfter in 1..3600)

        val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
        assertEquals("RATE_LIMIT_EXCEEDED", body.getValue("code").jsonPrimitive.content)
        assertEquals(1, createdSessions)
        assertEquals(HttpStatusCode.OK, client.get("/health").status)
    }
}