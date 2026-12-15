package com.aicodescreening.application.analysis

import java.util.UUID

data class ClaimedAnalysisJob(
    val analysisId: UUID,
    val leaseToken: UUID,
    val repositoryUrl: String,
    val revision: RepositoryRevision?,
    val settingsJson: String,
    val ownerSessionId: UUID,
    val githubConnectionId: UUID?
)

interface AnalysisJobRepository {
    suspend fun claimNext(): ClaimedAnalysisJob?
    suspend fun renew(job: ClaimedAnalysisJob): Boolean
    suspend fun saveRevision(job: ClaimedAnalysisJob, revision: RepositoryRevision): Boolean
    suspend fun publishTree(
        job: ClaimedAnalysisJob,
        tree: RepositoryTree,
        report: BuiltAnalysisReport? = null
    ): Boolean
    suspend fun markReportStarted(job: ClaimedAnalysisJob): Boolean
    suspend fun fail(job: ClaimedAnalysisJob, code: String): Boolean
}
