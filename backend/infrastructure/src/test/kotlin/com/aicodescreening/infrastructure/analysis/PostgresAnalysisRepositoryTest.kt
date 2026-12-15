package com.aicodescreening.infrastructure.analysis

import com.aicodescreening.application.analysis.AnalysisFileError
import com.aicodescreening.application.analysis.AnalysisFileException
import com.aicodescreening.application.analysis.AiAnalysisException
import com.aicodescreening.application.analysis.AiQuestionDraft
import com.aicodescreening.application.analysis.CreateAnalysisResult
import com.aicodescreening.application.analysis.MAX_TEXT_FILE_BYTES
import com.aicodescreening.application.analysis.NewAnalysis
import com.aicodescreening.application.analysis.ReadAnalysisFile
import com.aicodescreening.application.analysis.RepositoryRevision
import com.aicodescreening.application.analysis.RepositoryReportBuilder
import com.aicodescreening.application.analysis.RepositoryTree
import com.aicodescreening.application.analysis.RepositoryTreeEntry
import com.aicodescreening.domain.session.Session
import com.aicodescreening.infrastructure.database.DatabaseConfig
import com.aicodescreening.infrastructure.database.DatabaseConnection
import java.sql.DriverManager
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.testcontainers.postgresql.PostgreSQLContainer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class PostgresAnalysisJobRepositoryTest {
    @Test
    fun claimsJobOnceAndReadsItsSnapshot() = runTest(timeout = 120.seconds) {
        PostgreSQLContainer("postgres:17.11-bookworm").use { postgres ->
            postgres.start()

            val config = DatabaseConfig(
                jdbcUrl = postgres.jdbcUrl,
                user = postgres.username,
                password = postgres.password
            )

            DatabaseConnection(config).use { database ->
                database.migrate()

                val now = Instant.now()
                val ownerId = UUID.randomUUID()

                database.sessionRepository().create(
                    Session(
                        id = ownerId,
                        tokenHash = "a".repeat(64),
                        createdAt = now,
                        lastActivityAt = now,
                        expiresAt = now.plusSeconds(3600)
                    )
                )

                val analyses = database.analysisRepository()
                val created = assertIs<CreateAnalysisResult.Accepted>(
                    analyses.create(
                        NewAnalysis(
                            ownerSessionId = ownerId,
                            idempotencyKey = UUID.randomUUID(),
                            repositoryUrl = "https://github.com/octocat/Hello-World",
                            accessMode = "PUBLIC",
                            settingsJson = "{}"
                        )
                    )
                )

                val jobs = database.analysisJobRepository()
                val start = CompletableDeferred<Unit>()
                val workers = List(2) {
                    async {
                        start.await()
                        jobs.claimNext()
                    }
                }

                start.complete(Unit)
                val claimed = workers.awaitAll().filterNotNull()

                assertEquals(1, claimed.size)
                assertEquals(created.analysis.id, claimed.single().analysisId)
                assertEquals(
                    "RUNNING",
                    analyses.findByOwnerAndId(ownerId, created.analysis.id)?.status
                )
                val winner = claimed.single()
                val stale = winner.copy(leaseToken = UUID.randomUUID())
                assertEquals(false, jobs.fail(stale, "TEST_FAILURE"))
                assertEquals(true, jobs.renew(winner))

                val revision = RepositoryRevision("main", "a".repeat(40), "b".repeat(40))
                val entry = RepositoryTreeEntry("index.html", "blob", "100644", "c".repeat(40), 12, UUID.randomUUID())
                val extra = RepositoryTreeEntry("excerpt.txt", "blob", "100644", "d".repeat(40), 12, UUID.randomUUID())
                val tree = RepositoryTree(listOf(entry, extra), false)
                val report = RepositoryReportBuilder(blobs = { _, _ ->
                    "<!doctype html>\n<html>\n</html>".encodeToByteArray()
                }).build(winner, revision, tree)
                assertEquals(true, jobs.saveRevision(winner, revision))
                assertEquals(true, jobs.publishTree(winner, tree, report))
                assertEquals(report.report, analyses.findReport(ownerId, created.analysis.id))
                assertNull(analyses.findReport(UUID.randomUUID(), created.analysis.id))
                assertEquals("HTML", report.report.technologies.single().name)
                assertEquals(2, report.report.questions.single().evidence.fromLine)
                val withConsent = winner.copy(settingsJson = """{"aiConsent":{"granted":true,"noticeVersion":"1"}}""")
                val enriched = RepositoryReportBuilder(
                    blobs = { _, _ -> "<html>".encodeToByteArray() },
                    ai = { topics, _ -> topics.map { AiQuestionDraft(it.number, "Что определяет структуру интерфейса?") } }
                ).build(withConsent, revision, tree).report
                assertEquals("READY", enriched.components["aiEnrichment"])
                assertEquals(entry.fileId.toString(), enriched.questions.single().evidence.fileId)
                val fallback = RepositoryReportBuilder(
                    blobs = { _, _ -> "<html>".encodeToByteArray() },
                    ai = { _, _ -> throw AiAnalysisException("AI_BUDGET_EXCEEDED") }
                ).build(withConsent, revision, tree).report
                assertEquals("UNAVAILABLE", fallback.components["aiEnrichment"])
                assertEquals(1, fallback.questions.size)

                val first = assertNotNull(analyses.findTree(ownerId, created.analysis.id, null, 2))
                val second = assertNotNull(analyses.findTree(ownerId, created.analysis.id, null, 2))
                assertEquals(revision.commitSha, first.commitSha)
                val fileId = assertNotNull(first.entries.single { it.path == extra.path }.fileId)
                assertEquals(fileId, second.entries.single { it.path == extra.path }.fileId)
                val cached = ReadAnalysisFile(analyses) { _, _ -> error("Ожидался файл из снимка") }
                assertEquals(listOf("<html>"), cached.execute(ownerId, created.analysis.id, assertNotNull(entry.fileId), 2, 1).lines)

                var blobReads = 0
                val reader = ReadAnalysisFile(analyses) { url, sha ->
                    blobReads++
                    assertEquals(winner.repositoryUrl, url)
                    assertEquals(extra.objectSha, sha)
                    "one\r\ntwo\r\nthree\r\n".encodeToByteArray()
                }
                val foreign = assertFailsWith<AnalysisFileException> {
                    reader.execute(UUID.randomUUID(), created.analysis.id, fileId, 1, 1)
                }
                assertEquals(AnalysisFileError.FILE_NOT_FOUND, foreign.error)
                assertEquals(0, blobReads)

                val slice = reader.execute(ownerId, created.analysis.id, fileId, 2, 1)
                assertEquals(listOf("two"), slice.lines)
                assertEquals(3, slice.totalLines)
                assertEquals(revision.commitSha, slice.commitSha)

                val binary = ReadAnalysisFile(analyses) { _, _ -> byteArrayOf(0) }
                assertEquals(AnalysisFileError.FILE_NOT_TEXT, assertFailsWith<AnalysisFileException> {
                    binary.execute(ownerId, created.analysis.id, fileId, 1, 1)
                }.error)

                val oversized = ReadAnalysisFile(analyses) { _, _ -> ByteArray(MAX_TEXT_FILE_BYTES + 1) }
                assertEquals(AnalysisFileError.FILE_TOO_LARGE, assertFailsWith<AnalysisFileException> {
                    oversized.execute(ownerId, created.analysis.id, fileId, 1, 1)
                }.error)

                val next = assertIs<CreateAnalysisResult.Accepted>(
                    analyses.create(NewAnalysis(ownerId, UUID.randomUUID(), winner.repositoryUrl, "PUBLIC", "{}"))
                ).analysis
                val running = assertNotNull(jobs.claimNext())
                DriverManager.getConnection(config.jdbcUrl, config.user, config.password).use { connection ->
                    connection.prepareStatement("UPDATE analysis_jobs SET lease_until = now() WHERE analysis_id = ?").use { statement ->
                        statement.setObject(1, next.id)
                        assertEquals(1, statement.executeUpdate())
                    }
                }
                val recovered = assertNotNull(jobs.claimNext())
                assertEquals(running.analysisId, recovered.analysisId)
                assertNotEquals(running.leaseToken, recovered.leaseToken)
                assertEquals(false, jobs.renew(running))
                assertNull(analyses.cancel(UUID.randomUUID(), next.id))
                val cancelled = assertNotNull(analyses.cancel(ownerId, next.id))
                assertEquals("CANCELLED", cancelled.status)
                assertNotNull(cancelled.expiresAt)
                assertEquals(cancelled, analyses.cancel(ownerId, next.id))
                assertEquals(false, jobs.publishTree(recovered, RepositoryTree(listOf(entry), false)))
                assertEquals(true, analyses.delete(ownerId, next.id))
                assertNull(analyses.findByOwnerAndId(ownerId, next.id))

                DriverManager.getConnection(config.jdbcUrl, config.user, config.password).use { connection ->
                    connection.prepareStatement("UPDATE analyses SET expires_at = now() - INTERVAL '1 hour' WHERE id = ?").use { statement ->
                        statement.setObject(1, created.analysis.id)
                        assertEquals(1, statement.executeUpdate())
                    }
                }
                assertNull(analyses.findReport(ownerId, created.analysis.id))
                analyses.purgeExpired()
                assertNull(analyses.findByOwnerAndId(ownerId, created.analysis.id))
                DriverManager.getConnection(config.jdbcUrl, config.user, config.password).use { connection ->
                    connection.createStatement().use { statement ->
                        statement.executeQuery("SELECT count(*) FROM source_files").use { rows ->
                            rows.next()
                            assertEquals(0, rows.getInt(1))
                        }
                    }
                }
                repeat(3) {
                    val accepted = assertIs<CreateAnalysisResult.Accepted>(
                        analyses.create(NewAnalysis(ownerId, UUID.randomUUID(), winner.repositoryUrl, "PUBLIC", "{}"))
                    )
                    assertEquals(true, analyses.delete(ownerId, accepted.analysis.id))
                }
                assertEquals(
                    "ANALYSIS_QUOTA_EXCEEDED",
                    assertIs<CreateAnalysisResult.RateLimited>(
                        analyses.create(NewAnalysis(ownerId, UUID.randomUUID(), winner.repositoryUrl, "PUBLIC", "{}"))
                    ).code
                )
            }
        }
    }
}
