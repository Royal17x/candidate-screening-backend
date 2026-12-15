package com.aicodescreening.infrastructure.session

import com.aicodescreening.domain.session.Session
import com.aicodescreening.infrastructure.database.DatabaseConfig
import com.aicodescreening.infrastructure.database.DatabaseConnection
import java.sql.DriverManager
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.testcontainers.postgresql.PostgreSQLContainer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class PostgresSessionRepositoryTest {
    @Test
    fun savesSessionInPostgres() = runTest(timeout = 120.seconds) {
        PostgreSQLContainer("postgres:17.11-bookworm").use { postgres ->
            postgres.start()

            val config = DatabaseConfig(
                jdbcUrl = postgres.jdbcUrl,
                user = postgres.username,
                password = postgres.password
            )
            val now = Instant.parse("2026-11-01T12:00:00Z")
            val session = Session(
                id = UUID.randomUUID(),
                tokenHash = "a".repeat(64),
                createdAt = now,
                lastActivityAt = now,
                expiresAt = now.plus(Duration.ofDays(30))
            )

            DatabaseConnection(config).use { database ->
                database.migrate()
                database.migrate()

                database.sessionRepository().create(session)

                val activeSessions = database.activeSessionRepository()
                val lifetime = Duration.ofDays(30)
                val requestTime = session.expiresAt.minusSeconds(60)
                val renewedExpiry = requestTime.plus(lifetime)

                assertEquals(
                    session.id,
                    activeSessions.renewIfActive(session.tokenHash, requestTime, renewedExpiry)
                )

                val earlierRequest = requestTime.minusSeconds(1)
                assertEquals(
                    session.id,
                    activeSessions.renewIfActive(
                        session.tokenHash,
                        earlierRequest,
                        earlierRequest.plus(lifetime)
                    )
                )

                assertNull(
                    activeSessions.renewIfActive(
                        session.tokenHash,
                        renewedExpiry,
                        renewedExpiry.plus(lifetime)
                    )
                )

                assertNull(
                    activeSessions.renewIfActive("b".repeat(64), requestTime, renewedExpiry)
                )

                DriverManager.getConnection(
                    config.jdbcUrl,
                    config.user,
                    config.password
                ).use { connection ->
                    val sql = """
                        SELECT id, token_hash, created_at,
                               last_activity_at, expires_at
                        FROM sessions
                        WHERE id = ?
                    """.trimIndent()

                    connection.prepareStatement(sql).use { statement ->
                        statement.setObject(1, session.id)

                        statement.executeQuery().use { rows ->
                            assertTrue(rows.next())
                            assertEquals(
                                session.id,
                                rows.getObject("id", UUID::class.java)
                            )
                            assertEquals(
                                session.tokenHash,
                                rows.getString("token_hash")
                            )

                            for (column in listOf(
                                "created_at",
                                "last_activity_at",
                                "expires_at"
                            )) {
                                val actual = rows.getObject(
                                    column,
                                    OffsetDateTime::class.java
                                ).toInstant()

                                val expected = when (column) {
                                    "expires_at" -> renewedExpiry
                                    "last_activity_at" -> requestTime
                                    else -> now
                                }

                                assertEquals(expected, actual, column)
                            }
                        }
                    }
                }
            }
        }
    }
}
