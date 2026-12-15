package com.aicodescreening.contracts.account

import com.aicodescreening.contracts.session.SessionResponse
import kotlinx.serialization.Serializable

@Serializable data class RegisterRequest(val email: String, val password: String, val name: String, val termsVersion: String)
@Serializable data class LoginRequest(val email: String, val password: String)
@Serializable data class ProfileRequest(val name: String, val avatar: String, val avatarPhoto: String? = null)
@Serializable data class PasswordChange(val current: String, val replacement: String)
@Serializable data class PasswordConfirmation(val password: String)
@Serializable data class ProfileResponse(
    val id: String, val email: String, val name: String, val avatar: String, val avatarPhoto: String? = null
)
@Serializable data class LoginResponse(val account: ProfileResponse, val session: SessionResponse, val recoveryCode: String? = null)
@Serializable data class PasswordReset(val email: String, val recoveryCode: String, val replacement: String)
@Serializable data class RecoveryResponse(val recoveryCode: String)
@Serializable data class GigaChatKeyRequest(val key: String, val scope: String)
@Serializable data class GigaChatDayResponse(val date: String, val tokens: Long)
@Serializable data class GigaChatBalanceEntry(val model: String, val tokens: Long)
@Serializable data class GigaChatBalanceResponse(val entries: List<GigaChatBalanceEntry>)
@Serializable data class GigaChatBudgetRequest(val tokens: Long)
@Serializable data class PersonalGigaChatResponse(
    val available: Boolean,
    val scope: String? = null,
    val usedTokens: Long = 0,
    val tokenBudget: Long = 100_000,
    val dailyUsage: List<GigaChatDayResponse> = emptyList(),
    val today: String? = null
)
