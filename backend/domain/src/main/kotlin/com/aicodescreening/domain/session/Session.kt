package com.aicodescreening.domain.session

import java.time.Instant
import java.util.UUID

data class Session(
    val id: UUID,
    val tokenHash: String,
    val createdAt: Instant,
    val lastActivityAt: Instant,
    val expiresAt: Instant
) {
    init {
        require(tokenHash.length == 64) {
            "Хеш токена должен содержать 64 символа"
        }
        require(!lastActivityAt.isBefore(createdAt)) {
            "Последняя активность не может предшествовать созданию сессии"
        }
        require(expiresAt.isAfter(lastActivityAt)) {
            "Срок действия должен быть позже последней активности"
        }
    }
}