package com.aicodescreening.application.analysis

import java.util.UUID

data class RepositoryRevision(
    val branch: String,
    val commitSha: String,
    val treeSha: String
)

data class RepositoryTreeEntry(
    val path: String,
    val kind: String,
    val mode: String,
    val objectSha: String,
    val sizeBytes: Long?,
    val fileId: UUID? = null
)

data class RepositoryTree(
    val entries: List<RepositoryTreeEntry>,
    val truncated: Boolean
)

interface RepositorySnapshotSource {
    suspend fun resolveRevision(repositoryUrl: String): RepositoryRevision
    suspend fun fetchTree(repositoryUrl: String, treeSha: String): RepositoryTree
}

class RepositoryFetchException(
    val code: String,
    val retryAfterMillis: Long? = null
) : RuntimeException(code)
