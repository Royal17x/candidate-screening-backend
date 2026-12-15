package com.aicodescreening.infrastructure.account

import com.aicodescreening.application.account.AccountException
import com.aicodescreening.application.account.AccountGigaChat
import com.aicodescreening.application.account.PersonalGigaChatStatus
import com.aicodescreening.application.account.GigaChatBalance
import com.aicodescreening.application.account.GigaChatDay
import com.aicodescreening.application.analysis.AiAnalysisException
import com.aicodescreening.application.analysis.GigaChatGateway
import com.aicodescreening.infrastructure.ai.GigaChatAnalysisGateway
import java.net.http.HttpClient
import java.security.SecureRandom
import java.sql.Connection
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.sql.DataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class PostgresAccountGigaChat(
    private val pool: DataSource,
    encryptionKey: ByteArray,
    private val http: HttpClient,
    private val model: String
) : AccountGigaChat {
    private val encryption = SecretKeySpec(encryptionKey, "AES")
    private val random = SecureRandom()

    override suspend fun status(accountId: UUID): PersonalGigaChatStatus = query { connection ->
        val today = LocalDate.now(ZoneOffset.UTC)
        val summary = connection.prepareStatement(
            """SELECT g.scope, a.gigachat_used_tokens, a.gigachat_token_budget FROM accounts a
               LEFT JOIN account_gigachat g ON g.account_id = a.id WHERE a.id = ?"""
        ).use { sql ->
            sql.setObject(1, accountId)
            sql.executeQuery().use { rows ->
                if (rows.next()) PersonalGigaChatStatus(rows.getString(1), rows.getLong(2), rows.getLong(3))
                else PersonalGigaChatStatus()
            }
        }
        val days = connection.prepareStatement(
            """SELECT usage_day, used_tokens FROM account_gigachat_daily_usage
               WHERE account_id = ? AND usage_day >= ? ORDER BY usage_day"""
        ).use { sql ->
            sql.setObject(1, accountId)
            sql.setObject(2, today.minusDays(83))
            sql.executeQuery().use { rows ->
                buildList { while (rows.next()) add(GigaChatDay(rows.getObject(1, LocalDate::class.java).toString(), rows.getLong(2))) }
            }
        }
        summary.copy(dailyUsage = days, today = today.toString())
    }

    override suspend fun updateBudget(accountId: UUID, tokens: Long): PersonalGigaChatStatus {
        if (tokens !in 1..1_000_000_000) {
            throw AccountException("INVALID_TOKEN_BUDGET", "Введите бюджет от 1 до 1 000 000 000 токенов.")
        }
        query { connection ->
            connection.prepareStatement("UPDATE accounts SET gigachat_token_budget = ? WHERE id = ?").use { sql ->
                sql.setLong(1, tokens)
                sql.setObject(2, accountId)
                sql.executeUpdate()
            }
        }
        return status(accountId)
    }

    override suspend fun balance(accountId: UUID): List<GigaChatBalance> {
        val client = query { connection ->
            connection.prepareStatement("SELECT secret, scope FROM account_gigachat WHERE account_id = ?").use { sql ->
                sql.setObject(1, accountId)
                sql.executeQuery().use { rows ->
                    if (rows.next()) gateway(decrypt(rows.getBytes(1), accountId), rows.getString(2)) else null
                }
            }
        } ?: return emptyList()
        return try {
            client.remainingBalance()
        } catch (_: AiAnalysisException) {
            emptyList()
        }
    }

    override suspend fun connect(accountId: UUID, key: String, scope: String): PersonalGigaChatStatus {
        val normalized = key.trim()
        if (scope !in SCOPES || !KEY.matches(normalized)) {
            throw AccountException("INVALID_GIGACHAT_KEY", "Введите ключ авторизации из Сбер Studio и выберите тип доступа.")
        }
        gateway(normalized, scope).checkConnection()
        val nonce = ByteArray(12).also(random::nextBytes)
        val encrypted = nonce + cipher(Cipher.ENCRYPT_MODE, nonce, accountId).doFinal(normalized.encodeToByteArray())
        query { connection ->
            connection.prepareStatement(
                """INSERT INTO account_gigachat (account_id, secret, scope) VALUES (?, ?, ?)
                   ON CONFLICT (account_id) DO UPDATE SET secret = EXCLUDED.secret, scope = EXCLUDED.scope"""
            ).use { sql ->
                sql.setObject(1, accountId)
                sql.setBytes(2, encrypted)
                sql.setString(3, scope)
                sql.executeUpdate()
            }
        }
        return status(accountId)
    }

    override suspend fun disconnect(accountId: UUID): Unit = query { connection ->
        connection.prepareStatement("DELETE FROM account_gigachat WHERE account_id = ?").use { sql ->
            sql.setObject(1, accountId)
            sql.executeUpdate()
        }
    }

    override suspend fun gatewayForSession(sessionId: UUID): GigaChatGateway? = query { connection ->
        connection.prepareStatement(
            """SELECT g.account_id, g.secret, g.scope FROM account_gigachat g
               JOIN sessions s ON s.account_id = g.account_id WHERE s.id = ? AND NOT s.revoked"""
        ).use { sql ->
            sql.setObject(1, sessionId)
            sql.executeQuery().use { rows ->
                if (!rows.next()) return@query null
                val accountId = rows.getObject(1, UUID::class.java)
                val secret = rows.getBytes(2)
                gateway(decrypt(secret, accountId), rows.getString(3)) { used -> recordUsage(accountId, used) }
            }
        }
    }

    private suspend fun recordUsage(accountId: UUID, used: Long): Unit = query { connection ->
        connection.prepareStatement(
            """WITH counted AS (
                   UPDATE accounts SET gigachat_used_tokens = gigachat_used_tokens + ? WHERE id = ? RETURNING id
               )
               INSERT INTO account_gigachat_daily_usage (account_id, usage_day, used_tokens)
               SELECT id, ?, ? FROM counted
               ON CONFLICT (account_id, usage_day) DO UPDATE
               SET used_tokens = account_gigachat_daily_usage.used_tokens + EXCLUDED.used_tokens"""
        ).use { sql ->
            sql.setLong(1, used)
            sql.setObject(2, accountId)
            sql.setObject(3, LocalDate.now(ZoneOffset.UTC))
            sql.setLong(4, used)
            sql.executeUpdate()
        }
    }

    private fun decrypt(secret: ByteArray, accountId: UUID): String =
        cipher(Cipher.DECRYPT_MODE, secret.copyOfRange(0, 12), accountId)
            .doFinal(secret, 12, secret.size - 12).decodeToString()

    private fun gateway(key: String, scope: String, usage: suspend (Long) -> Unit = {}) =
        GigaChatAnalysisGateway(key, scope, model, { true }, http, recordUsage = usage)

    private fun cipher(mode: Int, nonce: ByteArray, accountId: UUID) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, encryption, GCMParameterSpec(128, nonce))
        updateAAD(accountId.toString().encodeToByteArray())
    }

    private suspend fun <T> query(action: (Connection) -> T): T = withContext(Dispatchers.IO) {
        pool.connection.use(action)
    }

    companion object {
        private val SCOPES = setOf("GIGACHAT_API_PERS", "GIGACHAT_API_B2B", "GIGACHAT_API_CORP")
        private val KEY = Regex("[A-Za-z0-9+/=_-]{16,512}")
    }
}
