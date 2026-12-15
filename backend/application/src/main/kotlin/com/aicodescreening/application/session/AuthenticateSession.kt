package com.aicodescreening.application.session

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

internal val SESSION_LIFETIME: Duration = Duration.ofDays(30)

interface ActiveSessionRepository {
    suspend fun renewIfActive(
        tokenHash: String,
        now: Instant,
        newExpiry: Instant
    ): UUID?
}

class AuthenticateSession(
    private val repository: ActiveSessionRepository,
    private val tokens: SessionTokens,
    private val clock: Clock = Clock.systemUTC()
) {
    suspend fun execute(token: String): UUID? {
        if (token.isBlank()) return null

        val now = clock.instant()
        return repository.renewIfActive(
            tokenHash = tokens.hash(token),
            now = now,
            newExpiry = now.plus(SESSION_LIFETIME)
        )
    }
}