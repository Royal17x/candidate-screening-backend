package com.aicodescreening.infrastructure.session

import com.aicodescreening.application.session.SessionRepository
import com.aicodescreening.domain.session.Session
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import com.aicodescreening.application.session.ActiveSessionRepository
import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update

internal class PostgresSessionRepository(
    private val database: Database
) : SessionRepository, ActiveSessionRepository {
    override suspend fun create(session: Session) {
        withContext(Dispatchers.IO) {
            transaction(db = database) {
                SessionsTable.insert {
                    it[SessionsTable.id] = session.id
                    it[SessionsTable.tokenHash] = session.tokenHash
                    it[SessionsTable.createdAt] =
                        session.createdAt.atOffset(ZoneOffset.UTC)
                    it[SessionsTable.lastActivityAt] =
                        session.lastActivityAt.atOffset(ZoneOffset.UTC)
                    it[SessionsTable.expiresAt] =
                        session.expiresAt.atOffset(ZoneOffset.UTC)
                }
            }
        }
    }
    override suspend fun renewIfActive(
        tokenHash: String,
        now: Instant,
        newExpiry: Instant
    ): UUID? = withContext(Dispatchers.IO) {
        transaction(db = database) {
            val row = SessionsTable
                .select(SessionsTable.id, SessionsTable.lastActivityAt, SessionsTable.expiresAt)
                .where { (SessionsTable.tokenHash eq tokenHash) and (SessionsTable.revoked eq false) }
                .forUpdate()
                .singleOrNull()
                ?: return@transaction null

            if (!row[SessionsTable.expiresAt].toInstant().isAfter(now)) {
                return@transaction null
            }

            val sessionId = row[SessionsTable.id]
            if (now.isAfter(row[SessionsTable.lastActivityAt].toInstant())) {
                SessionsTable.update({ SessionsTable.id eq sessionId }) {
                    it[SessionsTable.lastActivityAt] = now.atOffset(ZoneOffset.UTC)
                    it[SessionsTable.expiresAt] = newExpiry.atOffset(ZoneOffset.UTC)
                }
            }

            sessionId
        }
    }
}
