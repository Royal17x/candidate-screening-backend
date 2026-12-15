package com.aicodescreening.application.analysis

import java.time.Instant
import java.util.UUID

data class Analysis(
    val id: UUID,
    val status: String,
    val createdAt: Instant,
    val stage: String? = null,
    val progressPercent: Int = 0,
    val failureCode: String? = null,
    val expiresAt: Instant? = null,
    val repositoryAccessRevoked: Boolean = false
) {
    fun isExpired(now: Instant = Instant.now()): Boolean =
        expiresAt?.let { !it.isAfter(now) } == true
}

data class NewAnalysis(
    val ownerSessionId: UUID,
    val idempotencyKey: UUID,
    val repositoryUrl: String,
    val accessMode: String,
    val settingsJson: String,
    val githubConnectionId: UUID? = null
)

sealed interface CreateAnalysisResult {
    data class Accepted(val analysis: Analysis) : CreateAnalysisResult
    data object IdempotencyConflict : CreateAnalysisResult
    data object ActiveAnalysisExists : CreateAnalysisResult
    data object RepositoryAccessDenied : CreateAnalysisResult
    data class RateLimited(
        val code: String,
        val retryAfterSeconds: Long
    ) : CreateAnalysisResult
}

data class RepositoryTreePage(
    val commitSha: String,
    val entries: List<RepositoryTreeEntry>,
    val nextCursor: String?,
    val truncated: Boolean
)

data class SnapshotFile(
    val repositoryUrl: String,
    val commitSha: String,
    val objectSha: String,
    val path: String,
    val mode: String,
    val kind: String,
    val sizeBytes: Long?,
    val githubConnectionId: UUID? = null,
    val cachedContent: ByteArray? = null
)

interface AnalysisRepository {
    suspend fun create(request: NewAnalysis): CreateAnalysisResult
    suspend fun findByOwnerAndId(ownerSessionId: UUID, id: UUID): Analysis?
    suspend fun findTree(
        ownerSessionId: UUID,
        id: UUID,
        cursor: String?,
        limit: Int
    ): RepositoryTreePage?

    suspend fun findFile(ownerSessionId: UUID, id: UUID, fileId: UUID): SnapshotFile?
    suspend fun findReport(ownerSessionId: UUID, id: UUID): AnalysisReport?
    suspend fun cancel(ownerSessionId: UUID, id: UUID): Analysis?
    suspend fun delete(ownerSessionId: UUID, id: UUID): Boolean
    suspend fun purgeExpired()
}
