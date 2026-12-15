package com.aicodescreening.infrastructure.analysis

import com.aicodescreening.application.analysis.AnalysisJobRepository
import com.aicodescreening.application.analysis.BuiltAnalysisReport
import com.aicodescreening.application.analysis.ClaimedAnalysisJob
import com.aicodescreening.application.analysis.RepositoryRevision
import com.aicodescreening.application.analysis.RepositoryTree
import com.aicodescreening.infrastructure.github.githubConnectionActive
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.batchInsert
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update

internal class PostgresAnalysisJobRepository(
    private val database: Database
) : AnalysisJobRepository {
    override suspend fun claimNext(): ClaimedAnalysisJob? = withContext(Dispatchers.IO) {
        transaction(db = database) {
            val now = OffsetDateTime.now(ZoneOffset.UTC)

            val job = AnalysisJobsTable.selectAll()
                .where {
                    val queued = (AnalysisJobsTable.status eq "QUEUED") and
                            (AnalysisJobsTable.nextAttemptAt lessEq now)
                    val expired = (AnalysisJobsTable.status eq "RUNNING") and
                            (AnalysisJobsTable.leaseUntil lessEq now)

                    (queued or expired) and AnalysisJobsTable.cancelRequestedAt.isNull()
                }
                .orderBy(
                    AnalysisJobsTable.nextAttemptAt to SortOrder.ASC,
                    AnalysisJobsTable.analysisId to SortOrder.ASC
                )
                .limit(1)
                .forUpdate(
                    ForUpdateOption.PostgreSQL.ForUpdate(
                        ForUpdateOption.PostgreSQL.MODE.SKIP_LOCKED
                    )
                )
                .singleOrNull() ?: return@transaction null

            val analysisId = job[AnalysisJobsTable.analysisId]
            if (job[AnalysisJobsTable.attempts] >= 3) {
                closeAsFailed(analysisId, "JOB_RECOVERY_LIMIT")
                return@transaction null
            }

            val analysis = AnalysesTable.selectAll()
                .where { AnalysesTable.id eq analysisId }
                .single()
            if (job[AnalysisJobsTable.status] == "QUEUED" &&
                analysis[AnalysesTable.createdAt].isBefore(now.minusMinutes(15))
            ) {
                closeAsFailed(analysisId, "QUEUE_WAIT_TIMEOUT")
                return@transaction null
            }
            if (analysis[AnalysesTable.accessMode] == "PRIVATE" && !githubConnectionActive(
                    analysis[AnalysesTable.ownerSessionId], analysis[AnalysesTable.githubConnectionId]
                )
            ) {
                closeAsFailed(analysisId, "GITHUB_ACCESS_REVOKED")
                return@transaction null
            }
            val token = UUID.randomUUID()

            AnalysisJobsTable.update({ AnalysisJobsTable.analysisId eq analysisId }) {
                it[status] = "RUNNING"
                it[attempts] = job[AnalysisJobsTable.attempts] + 1
                it[leaseToken] = token
                it[leaseUntil] = now.plusSeconds(60)
            }

            AnalysesTable.update({ AnalysesTable.id eq analysisId }) {
                it[status] = "RUNNING"
                it[stage] = "FETCHING"
            }

            ClaimedAnalysisJob(
                analysisId = analysisId,
                leaseToken = token,
                repositoryUrl = analysis[AnalysesTable.repositoryUrl],
                revision = analysis[AnalysesTable.commitSha]?.let { commitSha ->
                    RepositoryRevision(
                        branch = checkNotNull(analysis[AnalysesTable.repositoryBranch]),
                        commitSha = commitSha,
                        treeSha = checkNotNull(analysis[AnalysesTable.treeSha])
                    )
                },
                settingsJson = analysis[AnalysesTable.settingsSnapshot],
                ownerSessionId = analysis[AnalysesTable.ownerSessionId],
                githubConnectionId = analysis[AnalysesTable.githubConnectionId]
            )
        }
    }
    override suspend fun renew(job: ClaimedAnalysisJob): Boolean = withLease(job) {
        AnalysisJobsTable.update({ AnalysisJobsTable.analysisId eq job.analysisId }) {
            it[leaseUntil] = OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(60)
        }
    }

    override suspend fun saveRevision(
        job: ClaimedAnalysisJob,
        revision: RepositoryRevision
    ): Boolean = withLease(job) {
        AnalysesTable.update({ AnalysesTable.id eq job.analysisId }) {
            it[repositoryBranch] = revision.branch
            it[commitSha] = revision.commitSha
            it[treeSha] = revision.treeSha
        }
    }

    override suspend fun markReportStarted(job: ClaimedAnalysisJob): Boolean = withLease(job) {
        AnalysesTable.update({ AnalysesTable.id eq job.analysisId }) {
            it[stage] = "ROLE_ANALYSIS"
            it[progressPercent] = 25
        }
    }

    override suspend fun publishTree(
        job: ClaimedAnalysisJob,
        tree: RepositoryTree,
        report: BuiltAnalysisReport?
    ): Boolean = withLease(job) {
        if (job.githubConnectionId != null && !githubConnectionActive(job.ownerSessionId, job.githubConnectionId, lock = true)) {
            closeAsFailed(job.analysisId, "GITHUB_ACCESS_REVOKED")
            return@withLease
        }
        if (tree.entries.isNotEmpty()) {
            RepositoryTreeEntriesTable.batchInsert(tree.entries) { entry ->
                this[RepositoryTreeEntriesTable.analysisId] = job.analysisId
                entry.fileId?.let { this[RepositoryTreeEntriesTable.fileId] = it }
                this[RepositoryTreeEntriesTable.path] = entry.path
                this[RepositoryTreeEntriesTable.kind] = entry.kind
                this[RepositoryTreeEntriesTable.mode] = entry.mode
                this[RepositoryTreeEntriesTable.objectSha] = entry.objectSha
                this[RepositoryTreeEntriesTable.sizeBytes] = entry.sizeBytes
            }
        }
        if (report != null) {
            if (report.sources.isNotEmpty()) {
                SourceFilesTable.batchInsert(report.sources) { source ->
                    this[SourceFilesTable.fileId] = source.fileId
                    this[SourceFilesTable.content] = source.bytes
                }
            }
            AnalysisReportsTable.insert {
                it[analysisId] = job.analysisId
                it[payload] = Json.encodeToString(report.report)
            }
        }

        AnalysesTable.update({ AnalysesTable.id eq job.analysisId }) {
            it[status] = if (report == null || report.report.isPartial) "PARTIAL" else "COMPLETED"
            it[stage] = if (report == null) "STRUCTURE" else "PUBLISHING"
            it[progressPercent] = if (report == null) 25 else 100
            it[treeReady] = true
            it[treeTruncated] = tree.truncated
            it[expiresAt] = OffsetDateTime.now(ZoneOffset.UTC).plusDays(7)
        }

        AnalysisJobsTable.update({ AnalysisJobsTable.analysisId eq job.analysisId }) {
            it[status] = "COMPLETED"
            it[leaseToken] = null
            it[leaseUntil] = null
        }
    }

    override suspend fun fail(job: ClaimedAnalysisJob, code: String): Boolean =
        withLease(job) {
            closeAsFailed(job.analysisId, code)
        }

    private fun closeAsFailed(analysisId: UUID, code: String) {
        AnalysesTable.update({ AnalysesTable.id eq analysisId }) {
            it[status] = "FAILED"
            it[failureCode] = code
            it[expiresAt] = OffsetDateTime.now(ZoneOffset.UTC).plusDays(7)
        }

        AnalysisJobsTable.update({ AnalysisJobsTable.analysisId eq analysisId }) {
            it[status] = "FAILED"
            it[leaseToken] = null
            it[leaseUntil] = null
        }
    }

    private suspend fun withLease(job: ClaimedAnalysisJob, action: () -> Unit): Boolean =
        withContext(Dispatchers.IO) {
            transaction(db = database) {
                val current = AnalysisJobsTable.selectAll()
                    .where { AnalysisJobsTable.analysisId eq job.analysisId }
                    .forUpdate()
                    .singleOrNull() ?: return@transaction false

                val now = OffsetDateTime.now(ZoneOffset.UTC)
                if (current[AnalysisJobsTable.status] != "RUNNING" ||
                    current[AnalysisJobsTable.leaseToken] != job.leaseToken ||
                    current[AnalysisJobsTable.leaseUntil]?.isAfter(now) != true ||
                    current[AnalysisJobsTable.cancelRequestedAt] != null
                ) {
                    return@transaction false
                }

                action()
                true
            }
        }
}
