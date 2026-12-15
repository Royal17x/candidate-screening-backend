package com.aicodescreening.infrastructure.analysis

import com.aicodescreening.application.analysis.Analysis
import com.aicodescreening.application.analysis.AnalysisRepository
import com.aicodescreening.application.analysis.AnalysisReport
import com.aicodescreening.application.analysis.CreateAnalysisResult
import com.aicodescreening.application.analysis.NewAnalysis
import com.aicodescreening.infrastructure.session.SessionsTable
import com.aicodescreening.infrastructure.github.githubConnectionActive
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import com.aicodescreening.application.analysis.RepositoryTreeEntry
import com.aicodescreening.application.analysis.SnapshotFile
import com.aicodescreening.application.analysis.RepositoryTreePage

private const val QUEUED = "QUEUED"
private const val RUNNING = "RUNNING"
private const val ADMISSION_LOCK = 42101

internal class PostgresAnalysisRepository(
    private val database: Database,
    private val maxAnalysesPerHour: Int = 5,
    private val maxQueuedJobs: Int = 20
) : AnalysisRepository {
    override suspend fun create(request: NewAnalysis): CreateAnalysisResult =
        withContext(Dispatchers.IO) {
            val requestHash = MessageDigest.getInstance("SHA-256")
                .digest(request.settingsJson.toByteArray(Charsets.UTF_8))

            transaction(db = database) {
                SessionsTable.select(SessionsTable.id)
                    .where { SessionsTable.id eq request.ownerSessionId }
                    .forUpdate()
                    .single()

                val previous = IdempotencyRecordsTable.selectAll()
                    .where {
                        (IdempotencyRecordsTable.ownerSessionId eq request.ownerSessionId) and
                                (IdempotencyRecordsTable.key eq request.idempotencyKey)
                    }
                    .singleOrNull()

                if (previous != null) {
                    if (!previous[IdempotencyRecordsTable.requestHash].contentEquals(requestHash)) {
                        return@transaction CreateAnalysisResult.IdempotencyConflict
                    }

                    val analysis = AnalysesTable.selectAll()
                        .where { AnalysesTable.id eq previous[IdempotencyRecordsTable.analysisId] }
                        .single()
                        .toAnalysis()
                    return@transaction CreateAnalysisResult.Accepted(analysis)
                }

                if (request.accessMode == "PRIVATE" &&
                    !githubConnectionActive(request.ownerSessionId, request.githubConnectionId)
                ) return@transaction CreateAnalysisResult.RepositoryAccessDenied

                val hasActiveAnalysis = AnalysesTable.select(AnalysesTable.id)
                    .where {
                        (AnalysesTable.ownerSessionId eq request.ownerSessionId) and
                                (AnalysesTable.status inList listOf(QUEUED, RUNNING))
                    }
                    .limit(1)
                    .any()

                if (hasActiveAnalysis) {
                    return@transaction CreateAnalysisResult.ActiveAnalysisExists
                }

                val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
                val createdAt = now.atOffset(ZoneOffset.UTC)
                val hourAgo = createdAt.minusHours(1)
                val recentAnalyses = AnalysisAdmissionsTable.select(AnalysisAdmissionsTable.admittedAt)
                    .where {
                        (AnalysisAdmissionsTable.ownerSessionId eq request.ownerSessionId) and
                                (AnalysisAdmissionsTable.admittedAt greater hourAgo)
                    }
                    .orderBy(AnalysisAdmissionsTable.admittedAt)
                    .limit(maxAnalysesPerHour)
                    .toList()

                if (recentAnalyses.size >= maxAnalysesPerHour) {
                    val quotaResetsAt = recentAnalyses.first()[AnalysisAdmissionsTable.admittedAt]
                        .plusHours(1)
                        .toInstant()
                    val retryAfter = (Duration.between(now, quotaResetsAt).seconds + 1)
                        .coerceAtLeast(1)
                    return@transaction CreateAnalysisResult.RateLimited(
                        "ANALYSIS_QUOTA_EXCEEDED",
                        retryAfter
                    )
                }

                exec("SELECT pg_advisory_xact_lock($ADMISSION_LOCK)")
                val queuedJobs = AnalysisJobsTable.select(AnalysisJobsTable.analysisId)
                    .where { AnalysisJobsTable.status eq QUEUED }
                    .count()

                if (queuedJobs >= maxQueuedJobs.toLong()) {
                    return@transaction CreateAnalysisResult.RateLimited("QUEUE_FULL", 30)
                }

                val analysisId = UUID.randomUUID()

                AnalysesTable.insert {
                    it[id] = analysisId
                    it[ownerSessionId] = request.ownerSessionId
                    it[repositoryUrl] = request.repositoryUrl
                    it[accessMode] = request.accessMode
                    it[githubConnectionId] = request.githubConnectionId
                    it[settingsSnapshot] = request.settingsJson
                    it[status] = QUEUED
                    it[AnalysesTable.createdAt] = createdAt
                }

                AnalysisJobsTable.insert {
                    it[AnalysisJobsTable.analysisId] = analysisId
                    it[status] = QUEUED
                    it[nextAttemptAt] = createdAt
                }

                IdempotencyRecordsTable.insert {
                    it[ownerSessionId] = request.ownerSessionId
                    it[key] = request.idempotencyKey
                    it[IdempotencyRecordsTable.analysisId] = analysisId
                    it[IdempotencyRecordsTable.requestHash] = requestHash
                }

                AnalysisAdmissionsTable.insert {
                    it[AnalysisAdmissionsTable.analysisId] = analysisId
                    it[ownerSessionId] = request.ownerSessionId
                    it[admittedAt] = createdAt
                }

                CreateAnalysisResult.Accepted(Analysis(analysisId, QUEUED, now))
            }
        }

    override suspend fun findByOwnerAndId(ownerSessionId: UUID, id: UUID): Analysis? =
        withContext(Dispatchers.IO) {
            transaction(db = database) {
                AnalysesTable.selectAll()
                    .where {
                        (AnalysesTable.ownerSessionId eq ownerSessionId) and
                                (AnalysesTable.id eq id)
                    }
                    .singleOrNull()
                    ?.toAnalysis()
            }
        }

    override suspend fun findTree(
        ownerSessionId: UUID,
        id: UUID,
        cursor: String?,
        limit: Int
    ): RepositoryTreePage? = withContext(Dispatchers.IO) {
        transaction(db = database) {
            val analysis = AnalysesTable.selectAll()
                .where {
                    (AnalysesTable.id eq id) and
                            (AnalysesTable.ownerSessionId eq ownerSessionId) and
                            (AnalysesTable.treeReady eq true) and
                            (AnalysesTable.expiresAt.isNull() or
                                (AnalysesTable.expiresAt greater Instant.now().atOffset(ZoneOffset.UTC)))
                }
                .singleOrNull() ?: return@transaction null
            if (analysis.accessRevoked()) return@transaction null

            val rows = RepositoryTreeEntriesTable.selectAll()
                .where {
                    val sameAnalysis = RepositoryTreeEntriesTable.analysisId eq id
                    if (cursor == null) {
                        sameAnalysis
                    } else {
                        sameAnalysis and (RepositoryTreeEntriesTable.path greater cursor)
                    }
                }
                .orderBy(RepositoryTreeEntriesTable.path)
                .limit(limit + 1)
                .toList()

            val page = rows.take(limit)
            RepositoryTreePage(
                commitSha = checkNotNull(analysis[AnalysesTable.commitSha]),
                entries = page.map { row ->
                    RepositoryTreeEntry(
                        path = row[RepositoryTreeEntriesTable.path],
                        kind = row[RepositoryTreeEntriesTable.kind],
                        mode = row[RepositoryTreeEntriesTable.mode],
                        objectSha = row[RepositoryTreeEntriesTable.objectSha],
                        sizeBytes = row[RepositoryTreeEntriesTable.sizeBytes],
                        fileId = row[RepositoryTreeEntriesTable.fileId]
                    )
                },
                nextCursor = if (rows.size > limit) {
                    page.last()[RepositoryTreeEntriesTable.path]
                } else {
                    null
                },
                truncated = analysis[AnalysesTable.treeTruncated]
            )
        }
    }

    override suspend fun findFile(
        ownerSessionId: UUID,
        id: UUID,
        fileId: UUID
    ): SnapshotFile? = withContext(Dispatchers.IO) {
        transaction(db = database) {
            val analysis = AnalysesTable.selectAll()
                .where {
                    (AnalysesTable.id eq id) and
                        (AnalysesTable.ownerSessionId eq ownerSessionId) and
                        (AnalysesTable.treeReady eq true) and
                        (AnalysesTable.expiresAt.isNull() or
                            (AnalysesTable.expiresAt greater Instant.now().atOffset(ZoneOffset.UTC)))
                }
                .singleOrNull() ?: return@transaction null
            if (analysis.accessRevoked()) return@transaction null

            val entry = RepositoryTreeEntriesTable.selectAll()
                .where {
                    (RepositoryTreeEntriesTable.analysisId eq id) and
                        (RepositoryTreeEntriesTable.fileId eq fileId)
                }
                .singleOrNull() ?: return@transaction null

            SnapshotFile(
                repositoryUrl = analysis[AnalysesTable.repositoryUrl],
                commitSha = checkNotNull(analysis[AnalysesTable.commitSha]),
                objectSha = entry[RepositoryTreeEntriesTable.objectSha],
                path = entry[RepositoryTreeEntriesTable.path],
                mode = entry[RepositoryTreeEntriesTable.mode],
                kind = entry[RepositoryTreeEntriesTable.kind],
                sizeBytes = entry[RepositoryTreeEntriesTable.sizeBytes],
                githubConnectionId = analysis[AnalysesTable.githubConnectionId],
                cachedContent = SourceFilesTable.select(SourceFilesTable.content)
                    .where { SourceFilesTable.fileId eq fileId }
                    .singleOrNull()?.get(SourceFilesTable.content)
            )
        }
    }
    override suspend fun findReport(ownerSessionId: UUID, id: UUID): AnalysisReport? =
        withContext(Dispatchers.IO) {
            transaction(db = database) {
                val owned = AnalysesTable.selectAll().where {
                    (AnalysesTable.id eq id) and (AnalysesTable.ownerSessionId eq ownerSessionId) and
                        (AnalysesTable.expiresAt greater Instant.now().atOffset(ZoneOffset.UTC))
                }.singleOrNull() ?: return@transaction null
                if (owned.accessRevoked()) return@transaction null
                AnalysisReportsTable.select(AnalysisReportsTable.payload)
                    .where { AnalysisReportsTable.analysisId eq id }
                    .singleOrNull()
                    ?.get(AnalysisReportsTable.payload)
                    ?.let { Json.decodeFromString<AnalysisReport>(it) }
            }
        }

    override suspend fun cancel(ownerSessionId: UUID, id: UUID): Analysis? =
        withContext(Dispatchers.IO) {
            transaction(db = database) {
                if (!lockOwnedJob(ownerSessionId, id)) return@transaction null
                val analysis = AnalysesTable.selectAll().where { AnalysesTable.id eq id }
                    .single().toAnalysis()
                if (analysis.status != "QUEUED" && analysis.status != "RUNNING") {
                    return@transaction analysis
                }

                val now = Instant.now().atOffset(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
                AnalysisJobsTable.update({ AnalysisJobsTable.analysisId eq id }) {
                    it[status] = "CANCELLED"
                    it[cancelRequestedAt] = now
                    it[leaseToken] = null
                    it[leaseUntil] = null
                }
                AnalysesTable.update({ AnalysesTable.id eq id }) {
                    it[status] = "CANCELLED"
                    it[expiresAt] = now.plusDays(7)
                }
                analysis.copy(status = "CANCELLED", expiresAt = now.plusDays(7).toInstant())
            }
        }

    override suspend fun delete(ownerSessionId: UUID, id: UUID): Boolean =
        withContext(Dispatchers.IO) {
            transaction(db = database) {
                if (!lockOwnedJob(ownerSessionId, id)) return@transaction false
                AnalysesTable.deleteWhere { AnalysesTable.id eq id } == 1
            }
        }

    override suspend fun purgeExpired() = withContext(Dispatchers.IO) {
        transaction(db = database) {
            val now = Instant.now().atOffset(ZoneOffset.UTC)
            AnalysisAdmissionsTable.deleteWhere { AnalysisAdmissionsTable.admittedAt lessEq now.minusHours(1) }
            val expired = AnalysesTable.select(AnalysesTable.id)
                .where { AnalysesTable.expiresAt lessEq now }
                .orderBy(AnalysesTable.expiresAt)
                .limit(100)
                .map { it[AnalysesTable.id] }
            if (expired.isNotEmpty()) {
                val locked = AnalysisJobsTable.select(AnalysisJobsTable.analysisId)
                    .where { AnalysisJobsTable.analysisId inList expired }
                    .orderBy(AnalysisJobsTable.analysisId)
                    .forUpdate(ForUpdateOption.PostgreSQL.ForUpdate(ForUpdateOption.PostgreSQL.MODE.SKIP_LOCKED))
                    .map { it[AnalysisJobsTable.analysisId] }
                if (locked.isNotEmpty()) {
                    AnalysesTable.deleteWhere { AnalysesTable.id inList locked }
                }
            }
        }
        Unit
    }

    private fun lockOwnedJob(ownerSessionId: UUID, id: UUID): Boolean {
        val owned = AnalysesTable.select(AnalysesTable.id).where {
            (AnalysesTable.id eq id) and (AnalysesTable.ownerSessionId eq ownerSessionId)
        }.any()
        return owned && AnalysisJobsTable.select(AnalysisJobsTable.analysisId)
            .where { AnalysisJobsTable.analysisId eq id }
            .forUpdate().singleOrNull() != null
    }
}

private fun ResultRow.toAnalysis() = Analysis(
    id = this[AnalysesTable.id],
    status = this[AnalysesTable.status],
    createdAt = this[AnalysesTable.createdAt].toInstant(),
    stage = this[AnalysesTable.stage],
    progressPercent = this[AnalysesTable.progressPercent],
    failureCode = this[AnalysesTable.failureCode],
    expiresAt = this[AnalysesTable.expiresAt]?.toInstant(),
    repositoryAccessRevoked = accessRevoked()
)

private fun ResultRow.accessRevoked(): Boolean =
    this[AnalysesTable.accessMode] == "PRIVATE" &&
        !githubConnectionActive(this[AnalysesTable.ownerSessionId], this[AnalysesTable.githubConnectionId])
