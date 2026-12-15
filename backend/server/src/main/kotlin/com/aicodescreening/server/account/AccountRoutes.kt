package com.aicodescreening.server.account

import com.aicodescreening.application.account.Account
import com.aicodescreening.application.account.AccountException
import com.aicodescreening.application.account.AccountLogin
import com.aicodescreening.application.account.AccountService
import com.aicodescreening.contracts.account.LoginRequest
import com.aicodescreening.contracts.account.LoginResponse
import com.aicodescreening.contracts.account.PasswordChange
import com.aicodescreening.contracts.account.PasswordConfirmation
import com.aicodescreening.contracts.account.ProfileRequest
import com.aicodescreening.contracts.account.ProfileResponse
import com.aicodescreening.contracts.account.RegisterRequest
import com.aicodescreening.contracts.account.PasswordReset
import com.aicodescreening.contracts.account.RecoveryResponse
import com.aicodescreening.contracts.error.ApiError
import com.aicodescreening.contracts.session.SessionResponse
import com.aicodescreening.server.session.SESSION_AUTH
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.utils.io.readAvailable
import java.util.UUID
import java.util.Base64
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal val accountRateLimit = RateLimitName("account-credentials")

internal fun Route.accountRoutes(accounts: AccountService) {
    rateLimit(accountRateLimit) {
        post("/v1/accounts") {
            call.accountResponse {
                val request = body<RegisterRequest>()
                respond(HttpStatusCode.Created, accounts.register(request.email, request.password, request.name, request.termsVersion).response())
            }
        }
        post("/v1/accounts/login") {
            call.accountResponse {
                val request = body<LoginRequest>()
                respond(accounts.login(request.email, request.password).response())
            }
        }
        post("/v1/accounts/recover") {
            call.accountResponse {
                val request = body<PasswordReset>()
                respond(RecoveryResponse(accounts.resetPassword(request.email, request.recoveryCode, request.replacement)))
            }
        }
    }

    authenticate(SESSION_AUTH) {
        get("/v1/account") {
            call.accountResponse { respond(accounts.profile(sessionId()).response()) }
        }
        put("/v1/account") {
            call.accountResponse {
                val request = body<ProfileRequest>(48 * 1024)
                val id = sessionId()
                accounts.profile(id)
                val photo = request.avatarPhoto?.let { readAvatarPhoto(it) }
                respond(accounts.updateProfile(id, request.name, request.avatar, photo).response())
            }
        }
        post("/v1/account/logout") {
            call.accountResponse {
                accounts.logout(sessionId())
                respond(HttpStatusCode.NoContent)
            }
        }
        rateLimit(accountRateLimit) {
            put("/v1/account/password") {
                call.accountResponse {
                    val request = body<PasswordChange>()
                    accounts.changePassword(sessionId(), request.current, request.replacement)
                    respond(HttpStatusCode.NoContent)
                }
            }
            delete("/v1/account") {
                call.accountResponse {
                    accounts.delete(sessionId(), body<PasswordConfirmation>().password)
                    respond(HttpStatusCode.NoContent)
                }
            }
        }
    }
}

internal suspend fun ApplicationCall.accountResponse(block: suspend ApplicationCall.() -> Unit) {
    response.headers.append(HttpHeaders.CacheControl, "no-store")
    try {
        block()
    } catch (problem: AccountException) {
        val status = when (problem.code) {
            "ACCOUNT_REQUIRED", "INVALID_CREDENTIALS" -> HttpStatusCode.Forbidden
            "REGISTRATION_FAILED" -> HttpStatusCode.Conflict
            else -> HttpStatusCode.BadRequest
        }
        respond(status, ApiError(problem.code, problem.message, false, UUID.randomUUID().toString(), emptyList()))
    }
}

internal suspend inline fun <reified T> ApplicationCall.body(limit: Int = 8192): T {
    val channel = receiveChannel()
    val buffer = ByteArray(limit + 1)
    var bytes = 0
    while (bytes < buffer.size) {
        val count = channel.readAvailable(buffer, bytes, buffer.size - bytes)
        if (count < 0) break
        bytes += count
    }
    if (bytes == buffer.size) throw AccountException("INVALID_BODY", "Слишком большой запрос.")
    return try {
        Json.decodeFromString<T>(buffer.decodeToString(endIndex = bytes, throwOnInvalidSequence = true))
    } catch (_: SerializationException) {
        throw AccountException("INVALID_BODY", "Проверьте данные запроса.")
    } catch (_: java.nio.charset.CharacterCodingException) {
        throw AccountException("INVALID_BODY", "Проверьте кодировку запроса.")
    }
}

internal fun ApplicationCall.sessionId(): UUID = UUID.fromString(checkNotNull(principal<UserIdPrincipal>()).name)

private fun Account.response() = ProfileResponse(
    id.toString(), email, name, avatar, avatarPhoto?.let { Base64.getEncoder().encodeToString(it) }
)

private fun AccountLogin.response() = LoginResponse(
    account.response(), SessionResponse(session.sessionId.toString(), session.token, session.expiresAt.toString()), recoveryCode
)
