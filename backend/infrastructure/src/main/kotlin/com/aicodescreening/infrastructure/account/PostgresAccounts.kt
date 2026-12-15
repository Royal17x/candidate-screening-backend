package com.aicodescreening.infrastructure.account

import com.aicodescreening.application.account.Account
import com.aicodescreening.application.account.AccountCredentials
import com.aicodescreening.application.account.AccountRepository
import com.aicodescreening.domain.session.Session
import com.aicodescreening.infrastructure.session.SessionsTable
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update

internal object AccountsTable : Table("accounts") {
    val id = javaUUID("id")
    val email = varchar("email", 254)
    val passwordHash = varchar("password_hash", 256)
    val displayName = varchar("display_name", 80)
    val avatar = varchar("avatar", 24)
    val avatarPhoto = binary("avatar_photo").nullable()
    val terms = varchar("terms_version", 32)
    val acceptedAt = timestampWithTimeZone("accepted_at")
    val recoveryHash = varchar("recovery_hash", 64).nullable()
    override val primaryKey = PrimaryKey(id)
}

internal class PostgresAccounts(private val database: Database) : AccountRepository {
    override suspend fun register(
        credentials: AccountCredentials,
        terms: String,
        acceptedAt: Instant,
        session: Session,
        recoveryHash: String
    ) = query {
        val account = credentials.account
        val inserted = AccountsTable.insertIgnore {
            it[id] = account.id
            it[email] = account.email
            it[passwordHash] = credentials.passwordHash
            it[displayName] = account.name
            it[avatar] = account.avatar
            it[AccountsTable.terms] = terms
            it[AccountsTable.acceptedAt] = acceptedAt.atOffset(ZoneOffset.UTC)
            it[AccountsTable.recoveryHash] = recoveryHash
        }.insertedCount == 1
        if (inserted) insertSession(account.id, session)
        inserted
    }

    override suspend fun credentials(email: String) = query {
        AccountsTable.selectAll().where { AccountsTable.email eq email }.singleOrNull()?.credentials()
    }

    override suspend fun attachSession(account: AccountCredentials, session: Session) = query {
        val current = AccountsTable.selectAll().where { AccountsTable.id eq account.account.id }.forUpdate().singleOrNull()
        val matches = current?.get(AccountsTable.passwordHash) == account.passwordHash
        if (matches) insertSession(account.account.id, session)
        matches
    }

    override suspend fun profile(sessionId: UUID) = currentCredentials(sessionId)?.account

    override suspend fun currentCredentials(sessionId: UUID) = query {
        accountId(sessionId)?.let { id ->
            AccountsTable.selectAll().where { AccountsTable.id eq id }.singleOrNull()?.credentials()
        }
    }

    override suspend fun updateProfile(sessionId: UUID, name: String, avatar: String, photo: ByteArray?) = query {
        val accountId = accountId(sessionId) ?: return@query null
        AccountsTable.update({ AccountsTable.id eq accountId }) {
            it[displayName] = name
            it[AccountsTable.avatar] = avatar
            it[avatarPhoto] = photo
        }
        AccountsTable.selectAll().where { AccountsTable.id eq accountId }.singleOrNull()?.credentials()?.account
    }

    override suspend fun replacePassword(sessionId: UUID, oldHash: String, newHash: String) = query {
        val accountId = accountId(sessionId) ?: return@query false
        val changed = AccountsTable.update({ (AccountsTable.id eq accountId) and (AccountsTable.passwordHash eq oldHash) }) {
            it[passwordHash] = newHash
        } == 1
        if (changed) {
            SessionsTable.update({ (SessionsTable.accountId eq accountId) and (SessionsTable.id neq sessionId) }) {
                it[revoked] = true
            }
        }
        changed
    }

    override suspend fun revokeSession(sessionId: UUID) {
        query { SessionsTable.update({ SessionsTable.id eq sessionId }) { it[revoked] = true } }
    }

    override suspend fun deleteAccount(sessionId: UUID, passwordHash: String) = query {
        val accountId = accountId(sessionId) ?: return@query false
        AccountsTable.deleteWhere { (id eq accountId) and (AccountsTable.passwordHash eq passwordHash) } == 1
    }

    override suspend fun resetPassword(email: String, recoveryHash: String, passwordHash: String, newRecoveryHash: String) = query {
        val current = AccountsTable.selectAll()
            .where { (AccountsTable.email eq email) and (AccountsTable.recoveryHash eq recoveryHash) }
            .forUpdate().singleOrNull() ?: return@query false
        val accountId = current[AccountsTable.id]
        AccountsTable.update({ AccountsTable.id eq accountId }) {
            it[AccountsTable.passwordHash] = passwordHash
            it[AccountsTable.recoveryHash] = newRecoveryHash
        }
        SessionsTable.update({ SessionsTable.accountId eq accountId }) { it[revoked] = true }
        true
    }

    private fun accountId(sessionId: UUID): UUID? = SessionsTable.selectAll()
        .where { (SessionsTable.id eq sessionId) and (SessionsTable.revoked eq false) }
        .singleOrNull()?.get(SessionsTable.accountId)

    private fun insertSession(accountId: UUID, session: Session) {
        SessionsTable.insert {
            it[id] = session.id
            it[tokenHash] = session.tokenHash
            it[createdAt] = session.createdAt.atOffset(ZoneOffset.UTC)
            it[lastActivityAt] = session.lastActivityAt.atOffset(ZoneOffset.UTC)
            it[expiresAt] = session.expiresAt.atOffset(ZoneOffset.UTC)
            it[SessionsTable.accountId] = accountId
        }
    }

    private fun ResultRow.credentials() = AccountCredentials(
        Account(
            this[AccountsTable.id], this[AccountsTable.email], this[AccountsTable.displayName],
            this[AccountsTable.avatar], this[AccountsTable.avatarPhoto]
        ),
        this[AccountsTable.passwordHash]
    )

    private suspend fun <T> query(action: () -> T): T = withContext(Dispatchers.IO) {
        transaction(db = database) { action() }
    }
}
