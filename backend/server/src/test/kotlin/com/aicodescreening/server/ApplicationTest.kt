package com.aicodescreening.server

import com.aicodescreening.application.session.CreateSession
import com.aicodescreening.application.session.SessionRepository
import com.aicodescreening.domain.session.Session
import com.aicodescreening.infrastructure.session.SecureSessionTokens
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals

class ApplicationTest {
    @Test
    fun healthReturnsOk() {
        val repository = object : SessionRepository {
            override suspend fun create(session: Session) {
                error("Проверка health не должна создавать сессию")
            }
        }
        val createSession = CreateSession(
            repository = repository,
            tokens = SecureSessionTokens()
        )

        testApplication {
            application {
                module(createSession)
            }

            val response = client.get("/health")

            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals("OK", response.bodyAsText())
        }
    }
}