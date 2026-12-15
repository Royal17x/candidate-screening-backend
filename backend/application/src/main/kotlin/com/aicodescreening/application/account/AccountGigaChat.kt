package com.aicodescreening.application.account

import com.aicodescreening.application.analysis.GigaChatGateway
import java.util.UUID

data class GigaChatDay(val date: String, val tokens: Long)
data class GigaChatBalance(val model: String, val tokens: Long)

data class PersonalGigaChatStatus(
    val scope: String? = null,
    val usedTokens: Long = 0,
    val tokenBudget: Long = 100_000,
    val dailyUsage: List<GigaChatDay> = emptyList(),
    val today: String? = null
)

interface AccountGigaChat {
    suspend fun status(accountId: UUID): PersonalGigaChatStatus
    suspend fun connect(accountId: UUID, key: String, scope: String): PersonalGigaChatStatus
    suspend fun disconnect(accountId: UUID)
    suspend fun updateBudget(accountId: UUID, tokens: Long): PersonalGigaChatStatus
    suspend fun balance(accountId: UUID): List<GigaChatBalance>
    suspend fun gatewayForSession(sessionId: UUID): GigaChatGateway?
}
