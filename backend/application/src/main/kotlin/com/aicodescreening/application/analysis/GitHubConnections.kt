package com.aicodescreening.application.analysis

import java.util.UUID

data class GitHubConnectionStart(val connectionId: UUID, val authorizationUrl: String)

interface GitHubConnections {
    suspend fun start(owner: UUID): GitHubConnectionStart
    suspend fun complete(state: String, code: String?): Boolean
    suspend fun status(owner: UUID, id: UUID): String?
    suspend fun revoke(owner: UUID, id: UUID): Boolean
    suspend fun token(owner: UUID, id: UUID): String?
    suspend fun purgeExpired()
}

interface RepositorySource : RepositorySnapshotSource, RepositoryBlobSource

fun interface RepositorySourceProvider {
    suspend fun resolve(owner: UUID, connectionId: UUID?): RepositorySource
}
