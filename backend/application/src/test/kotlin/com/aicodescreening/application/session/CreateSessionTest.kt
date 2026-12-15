package com.aicodescreening.application.session

import com.aicodescreening.domain.session.Session
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame

class CreateSessionTest {
    private val now = Instant.parse("2026-11-01T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val id = UUID.fromString(
        "00000000-0000-0000-0000-000000000001"
    )

    @Test
    fun savesSessionAndReturnsToken() = runTest {
        val repository = RecordingSessionRepository()
        val createSession = CreateSession(
            repository = repository,
            tokens = FixedSessionTokens(),
            clock = clock,
            newId = { id }
        )

        val result = createSession.execute()
        val saved = assertNotNull(repository.saved)

        assertEquals(id, saved.id)
        assertEquals("a".repeat(64), saved.tokenHash)
        assertEquals(now, saved.createdAt)
        assertEquals(now, saved.lastActivityAt)
        assertEquals(
            now.plus(Duration.ofDays(30)),
            saved.expiresAt
        )

        assertEquals(id, result.sessionId)
        assertEquals("test-token", result.token)
        assertEquals(saved.expiresAt, result.expiresAt)
    }

    @Test
    fun propagatesStorageFailure() = runTest {
        val failure = IllegalStateException(
            "Тестовая ошибка сохранения"
        )
        val repository = object : SessionRepository {
            override suspend fun create(session: Session) {
                throw failure
            }
        }
        val createSession = CreateSession(
            repository = repository,
            tokens = FixedSessionTokens(),
            clock = clock,
            newId = { id }
        )

        val thrown = assertFailsWith<IllegalStateException> {
            createSession.execute()
        }

        assertSame(failure, thrown)
    }

    private class RecordingSessionRepository : SessionRepository {
        var saved: Session? = null
            private set

        override suspend fun create(session: Session) {
            saved = session
        }
    }

    private class FixedSessionTokens : SessionTokens {
        override fun generate(): String {
            return "test-token"
        }

        override fun hash(token: String): String {
            assertEquals("test-token", token)
            return "a".repeat(64)
        }
    }
}