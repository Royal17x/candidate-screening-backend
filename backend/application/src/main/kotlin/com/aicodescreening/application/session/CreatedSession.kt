package com.aicodescreening.application.session

import java.time.Instant
import java.util.UUID

class CreatedSession(
    val sessionId: UUID,
    val token: String,
    val expiresAt: Instant
)