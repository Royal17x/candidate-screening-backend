package com.aicodescreening.application.account

import com.aicodescreening.application.session.CreatedSession
import com.aicodescreening.application.session.SESSION_LIFETIME
import com.aicodescreening.application.session.SessionTokens
import com.aicodescreening.domain.session.Session
import java.time.Clock
import java.time.Instant
import java.util.Locale
import java.util.UUID

data class Account(val id: UUID, val email: String, val name: String, val avatar: String, val avatarPhoto: ByteArray? = null)

data class AccountLogin(val account: Account, val session: CreatedSession, val recoveryCode: String? = null)

data class AccountCredentials(val account: Account, val passwordHash: String)

interface AccountRepository {
    suspend fun register(credentials: AccountCredentials, terms: String, acceptedAt: Instant, session: Session, recoveryHash: String): Boolean
    suspend fun credentials(email: String): AccountCredentials?
    suspend fun attachSession(account: AccountCredentials, session: Session): Boolean
    suspend fun profile(sessionId: UUID): Account?
    suspend fun updateProfile(sessionId: UUID, name: String, avatar: String, photo: ByteArray?): Account?
    suspend fun currentCredentials(sessionId: UUID): AccountCredentials?
    suspend fun replacePassword(sessionId: UUID, oldHash: String, newHash: String): Boolean
    suspend fun revokeSession(sessionId: UUID)
    suspend fun deleteAccount(sessionId: UUID, passwordHash: String): Boolean
    suspend fun resetPassword(email: String, recoveryHash: String, passwordHash: String, newRecoveryHash: String): Boolean
}

interface PasswordHashes {
    suspend fun hash(password: String): String
    suspend fun verifies(password: String, hash: String?): Boolean
}

class AccountException(val code: String, override val message: String) : RuntimeException(message)

class AccountService(
    private val repository: AccountRepository,
    private val passwords: PasswordHashes,
    private val tokens: SessionTokens,
    private val clock: Clock = Clock.systemUTC()
) {
    suspend fun register(email: String, password: String, name: String, terms: String): AccountLogin {
        if (terms != TERMS_VERSION) fail("TERMS_REQUIRED", "Примите действующее пользовательское соглашение.")
        val account = Account(UUID.randomUUID(), normalizedEmail(email), validName(name), "violet")
        val credentials = AccountCredentials(account, passwords.hash(validPassword(password)))
        val recoveryCode = tokens.generate()
        return issueSession(account) { session ->
            if (!repository.register(credentials, terms, clock.instant(), session, tokens.hash(recoveryCode))) {
                fail("REGISTRATION_FAILED", "Не удалось создать аккаунт. Если он уже есть, войдите.")
            }
        }.copy(recoveryCode = recoveryCode)
    }

    suspend fun login(email: String, password: String): AccountLogin {
        val saved = repository.credentials(normalizedEmail(email))
        val valid = password.length in 12..128 && passwords.verifies(password, saved?.passwordHash)
        if (saved == null || !valid) invalidCredentials()
        return issueSession(saved.account) { session ->
            if (!repository.attachSession(saved, session)) invalidCredentials()
        }
    }

    suspend fun profile(sessionId: UUID): Account = repository.profile(sessionId) ?: accountRequired()

    suspend fun updateProfile(sessionId: UUID, name: String, avatar: String, photo: ByteArray?): Account {
        if (avatar !in AVATARS || (avatar == "photo") != (photo != null)) {
            fail("INVALID_PROFILE", "Выберите фотографию или один из доступных цветов.")
        }
        return repository.updateProfile(sessionId, validName(name), avatar, photo) ?: accountRequired()
    }

    suspend fun changePassword(sessionId: UUID, current: String, replacement: String) {
        val saved = verifyPassword(sessionId, current)
        if (!repository.replacePassword(sessionId, saved.passwordHash, passwords.hash(validPassword(replacement)))) {
            invalidCredentials()
        }
    }

    suspend fun logout(sessionId: UUID) = repository.revokeSession(sessionId)

    suspend fun delete(sessionId: UUID, password: String) {
        val saved = verifyPassword(sessionId, password)
        if (!repository.deleteAccount(sessionId, saved.passwordHash)) invalidCredentials()
    }

    suspend fun resetPassword(email: String, recoveryCode: String, replacement: String): String {
        val normalized = normalizedEmail(email)
        val code = recoveryCode.trim()
        if (code.length !in 24..128) fail("INVALID_RECOVERY", "Проверьте email и код восстановления.")
        val newHash = passwords.hash(validPassword(replacement))
        val nextCode = tokens.generate()
        if (!repository.resetPassword(normalized, tokens.hash(code), newHash, tokens.hash(nextCode))) {
            fail("INVALID_RECOVERY", "Проверьте email и код восстановления.")
        }
        return nextCode
    }

    private suspend fun verifyPassword(sessionId: UUID, password: String): AccountCredentials {
        val saved = repository.currentCredentials(sessionId) ?: accountRequired()
        if (password.length !in 12..128 || !passwords.verifies(password, saved.passwordHash)) invalidCredentials()
        return saved
    }

    private suspend fun issueSession(account: Account, save: suspend (Session) -> Unit): AccountLogin {
        val raw = tokens.generate()
        val now = clock.instant()
        val session = Session(UUID.randomUUID(), tokens.hash(raw), now, now, now.plus(SESSION_LIFETIME))
        save(session)
        return AccountLogin(account, CreatedSession(session.id, raw, session.expiresAt))
    }

    private fun normalizedEmail(email: String): String {
        val value = email.trim().lowercase(Locale.ROOT)
        if (value.length > 254 || !EMAIL.matches(value)) fail("INVALID_EMAIL", "Введите действующий адрес email.")
        return value
    }

    private fun validName(name: String): String {
        val value = name.trim()
        if (value.length !in 1..80 || value.any(Char::isISOControl)) fail("INVALID_PROFILE", "Введите имя до 80 символов.")
        return value
    }

    private fun validPassword(password: String): String {
        if (password.length !in 12..128 || password.isBlank()) {
            fail("INVALID_PASSWORD", "Пароль должен содержать от 12 до 128 символов.")
        }
        return password
    }

    private fun invalidCredentials(): Nothing = fail("INVALID_CREDENTIALS", "Проверьте email и пароль.")
    private fun accountRequired(): Nothing = fail("ACCOUNT_REQUIRED", "Войдите в аккаунт.")
    private fun fail(code: String, message: String): Nothing = throw AccountException(code, message)

    companion object {
        const val TERMS_VERSION = "2026-12-11"
        private val AVATARS = setOf("violet", "green", "blue", "orange", "photo")
        private val EMAIL = Regex("""[^\s@]+@[^\s@.]+(?:\.[^\s@.]+)+""")
    }
}
