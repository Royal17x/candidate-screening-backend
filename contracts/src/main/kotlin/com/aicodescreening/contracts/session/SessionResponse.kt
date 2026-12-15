package com.aicodescreening.contracts.session

import kotlinx.serialization.Serializable

@Serializable
class SessionResponse(
    val sessionId: String,
    val sessionToken: String,
    val expiresAt: String
)