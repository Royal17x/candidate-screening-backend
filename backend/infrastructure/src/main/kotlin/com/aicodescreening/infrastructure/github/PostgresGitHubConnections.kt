package com.aicodescreening.infrastructure.github

import com.aicodescreening.application.analysis.GitHubConnectionStart
import com.aicodescreening.application.analysis.GitHubConnections
import com.aicodescreening.infrastructure.session.SessionsTable
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Base64
import java.util.HexFormat
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update

internal class PostgresGitHubConnections(
    private val database: Database,
    private val oauth: GitHubOAuth,
    private val key: ByteArray
) : GitHubConnections {
    private val random = SecureRandom()
    private val base64 = Base64.getUrlEncoder().withoutPadding()

    override suspend fun start(owner: UUID): GitHubConnectionStart {
        val state = base64.encodeToString(ByteArray(32).also(random::nextBytes))
        val challenge = base64.encodeToString(sha256(verifier(state)))
        val id = UUID.randomUUID()
        db {
            SessionsTable.selectAll().where { SessionsTable.id eq owner }.forUpdate().single()
            GitHubConnectionsTable.update({
                (GitHubConnectionsTable.ownerSessionId eq owner) and (GitHubConnectionsTable.status eq "PENDING")
            }) {
                it[status] = "EXPIRED"
                it[stateHash] = null
            }
            GitHubConnectionsTable.insert {
                it[GitHubConnectionsTable.id] = id
                it[ownerSessionId] = owner
                it[status] = "PENDING"
                it[stateHash] = hash(state)
                it[expiresAt] = now().plusMinutes(10)
            }
        }
        return GitHubConnectionStart(id, oauth.authorizationUrl(state, challenge))
    }

    override suspend fun complete(state: String, code: String?): Boolean {
        if (state.length != 43 || code != null && code.length !in 1..512) return false
        val digest = hash(state)
        val id = db {
            val row = GitHubConnectionsTable.selectAll().where {
                (GitHubConnectionsTable.stateHash eq digest) and
                    (GitHubConnectionsTable.status eq "PENDING") and (GitHubConnectionsTable.expiresAt greater now())
            }.forUpdate().singleOrNull() ?: return@db null
            val id = row[GitHubConnectionsTable.id]
            GitHubConnectionsTable.update({ GitHubConnectionsTable.id eq id }) {
                it[stateHash] = null
            }
            id
        } ?: return false

        val token = code?.let { oauth.exchange(it, verifier(state)) }
        val changed = db {
            GitHubConnectionsTable.update({
                (GitHubConnectionsTable.id eq id) and (GitHubConnectionsTable.status eq "PENDING") and
                    GitHubConnectionsTable.stateHash.isNull() and (GitHubConnectionsTable.expiresAt greater now())
            }) {
                it[status] = if (token == null) "DENIED" else "CONNECTED"
                it[tokenCipher] = token?.let { encrypt(id, it.value) }
                if (token != null) it[expiresAt] = now().plusSeconds(token.lifetimeSeconds)
            }
        }
        return token != null && changed == 1
    }

    override suspend fun status(owner: UUID, id: UUID): String? = db {
        val row = find(owner, id) ?: return@db null
        when {
            row[GitHubConnectionsTable.status] == "REVOKED" -> null
            !row[GitHubConnectionsTable.expiresAt].isAfter(now()) -> "EXPIRED"
            else -> row[GitHubConnectionsTable.status]
        }
    }

    override suspend fun revoke(owner: UUID, id: UUID): Boolean = db {
        GitHubConnectionsTable.update({ owned(owner, id) }) {
            it[status] = "REVOKED"
            it[stateHash] = null
            it[tokenCipher] = null
            it[expiresAt] = now()
        } == 1
    }

    override suspend fun token(owner: UUID, id: UUID): String? = db {
        val row = find(owner, id) ?: return@db null
        if (row[GitHubConnectionsTable.status] != "CONNECTED" ||
            !row[GitHubConnectionsTable.expiresAt].isAfter(now())
        ) return@db null
        row[GitHubConnectionsTable.tokenCipher]?.let { decrypt(id, it) }
    }

    override suspend fun purgeExpired() {
        db {
            val time = now()
            val expiredSessions = SessionsTable.select(SessionsTable.id)
                .where { SessionsTable.expiresAt lessEq time }
            GitHubConnectionsTable.update({
                (GitHubConnectionsTable.status inList listOf("PENDING", "CONNECTED")) and
                    ((GitHubConnectionsTable.expiresAt lessEq time) or
                        (GitHubConnectionsTable.ownerSessionId inSubQuery expiredSessions))
            }) {
                it[status] = "EXPIRED"
                it[stateHash] = null
                it[tokenCipher] = null
            }
        }
    }

    private fun find(owner: UUID, id: UUID) =
        GitHubConnectionsTable.selectAll().where { owned(owner, id) }.singleOrNull()

    private fun owned(owner: UUID, id: UUID) =
        (GitHubConnectionsTable.id eq id) and (GitHubConnectionsTable.ownerSessionId eq owner)

    private suspend fun <T> db(block: () -> T): T = withContext(Dispatchers.IO) {
        transaction(db = database) { block() }
    }

    private fun verifier(state: String): String =
        base64.encodeToString(Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(key, "HmacSHA256"))
        }.doFinal("github-pkce:$state".encodeToByteArray()))

    private fun hash(state: String): String = HexFormat.of().formatHex(sha256(state))
    private fun sha256(value: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray())

    private fun encrypt(id: UUID, token: String): ByteArray {
        val nonce = ByteArray(12).also(random::nextBytes)
        return nonce + cipher(Cipher.ENCRYPT_MODE, id, nonce).doFinal(token.encodeToByteArray())
    }

    private fun decrypt(id: UUID, payload: ByteArray): String =
        cipher(Cipher.DECRYPT_MODE, id, payload.copyOfRange(0, 12))
            .doFinal(payload, 12, payload.size - 12).decodeToString()

    private fun cipher(mode: Int, id: UUID, nonce: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(id.toString().encodeToByteArray())
        }
}

internal fun githubConnectionActive(owner: UUID, id: UUID?, lock: Boolean = false): Boolean {
    if (id == null) return false
    val sessionActive = SessionsTable.select(SessionsTable.id).where {
        (SessionsTable.id eq owner) and (SessionsTable.expiresAt greater now())
    }.any()
    if (!sessionActive) return false
    val connection = GitHubConnectionsTable.select(GitHubConnectionsTable.id).where {
        (GitHubConnectionsTable.id eq id) and (GitHubConnectionsTable.ownerSessionId eq owner) and
            (GitHubConnectionsTable.status eq "CONNECTED") and GitHubConnectionsTable.tokenCipher.isNotNull() and
            (GitHubConnectionsTable.expiresAt greater now())
    }
    return (if (lock) connection.forUpdate() else connection).singleOrNull() != null
}

private fun now() = OffsetDateTime.now(ZoneOffset.UTC)
