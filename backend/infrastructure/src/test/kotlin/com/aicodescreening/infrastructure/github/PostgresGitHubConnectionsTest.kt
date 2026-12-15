package com.aicodescreening.infrastructure.github

import com.aicodescreening.application.analysis.CreateAnalysisResult
import com.aicodescreening.application.analysis.NewAnalysis
import com.aicodescreening.domain.session.Session
import com.aicodescreening.infrastructure.database.DatabaseConfig
import com.aicodescreening.infrastructure.database.DatabaseConnection
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import org.testcontainers.postgresql.PostgreSQLContainer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class PostgresGitHubConnectionsTest {
    @Test
    fun usesStateOnceAndIsolatesPrivateAccessByOwner() = runTest(timeout = 120.seconds) {
        PostgreSQLContainer("postgres:17.11-bookworm").use { postgres ->
            postgres.start()
            val config = DatabaseConfig(postgres.jdbcUrl, postgres.username, postgres.password)
            DatabaseConnection(config).use { database ->
                database.migrate()
                val now = Instant.now()
                val owner = UUID.randomUUID()
                val otherOwner = UUID.randomUUID()
                database.sessionRepository().create(Session(owner, "a".repeat(64), now, now, now.plusSeconds(600)))
                database.sessionRepository().create(Session(otherOwner, "b".repeat(64), now, now, now.plusSeconds(600)))

                var deliveredState = ""
                var exchanges = 0
                val connections = PostgresGitHubConnections(
                    Database.connect(postgres.jdbcUrl, user = postgres.username, password = postgres.password),
                    object : GitHubOAuth {
                        override fun authorizationUrl(state: String, challenge: String): String {
                            deliveredState = state
                            assertEquals(43, challenge.length)
                            return "https://github.com/login/oauth/authorize"
                        }

                        override suspend fun exchange(code: String, verifier: String): GitHubUserToken {
                            assertEquals(43, verifier.length)
                            exchanges++
                            return GitHubUserToken("test-user-access", 60)
                        }
                    },
                    ByteArray(32) { it.toByte() }
                )
                val connection = connections.start(owner)
                assertEquals("PENDING", connections.status(owner, connection.connectionId))
                assertNull(connections.status(otherOwner, connection.connectionId))
                assertTrue(connections.complete(deliveredState, "sample-code"))
                assertFalse(connections.complete(deliveredState, "sample-code"))
                assertEquals(1, exchanges)
                assertEquals("test-user-access", connections.token(owner, connection.connectionId))
                assertNull(connections.token(otherOwner, connection.connectionId))

                val analyses = database.analysisRepository()
                val request = NewAnalysis(
                    owner, UUID.randomUUID(), "https://github.com/example/private-repo",
                    "PRIVATE", "{}", connection.connectionId
                )
                assertEquals(CreateAnalysisResult.RepositoryAccessDenied, analyses.create(request.copy(ownerSessionId = otherOwner)))
                val analysis = assertIs<CreateAnalysisResult.Accepted>(analyses.create(request)).analysis
                assertFalse(assertNotNull(analyses.findByOwnerAndId(owner, analysis.id)).repositoryAccessRevoked)
                assertTrue(connections.revoke(owner, connection.connectionId))
                assertNull(connections.token(owner, connection.connectionId))
                assertTrue(assertNotNull(analyses.findByOwnerAndId(owner, analysis.id)).repositoryAccessRevoked)
            }
        }
    }
}
