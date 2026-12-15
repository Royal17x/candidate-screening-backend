package com.aicodescreening.infrastructure.github

import com.aicodescreening.application.analysis.GitHubConnections
import com.aicodescreening.application.analysis.RepositoryFetchException
import com.aicodescreening.application.analysis.RepositorySource
import com.aicodescreening.application.analysis.RepositorySourceProvider
import java.util.UUID

class GitHubRepositorySources(
    private val publicClient: GitHubRepositoryClient,
    private val connections: GitHubConnections?
) : RepositorySourceProvider {
    override suspend fun resolve(owner: UUID, connectionId: UUID?): RepositorySource {
        if (connectionId == null) return publicClient
        val token = connections?.token(owner, connectionId)
            ?: throw RepositoryFetchException("GITHUB_ACCESS_REVOKED")
        return publicClient.withAccessToken(token)
    }
}
