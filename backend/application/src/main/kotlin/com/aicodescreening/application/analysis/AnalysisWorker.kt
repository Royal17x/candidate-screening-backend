package com.aicodescreening.application.analysis

import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class AnalysisWorker(
    private val jobs: AnalysisJobRepository,
    private val sources: RepositorySourceProvider,
    private val reports: RepositoryReportBuilder
) {
    suspend fun processNext(): Boolean {
        val job = jobs.claimNext() ?: return false

        coroutineScope {
            val processing = launch {
                try {
                    val finished = withTimeoutOrNull(300_000) {
                        process(job)
                        true
                    }
                    if (finished == null) jobs.fail(job, "ANALYSIS_TIMEOUT")
                } catch (error: RepositoryFetchException) {
                    jobs.fail(job, error.code)
                }
            }

            val heartbeat = launch {
                while (isActive) {
                    delay(15_000)
                    if (!jobs.renew(job)) {
                        processing.cancel()
                        break
                    }
                }
            }

            try {
                processing.join()
            } finally {
                heartbeat.cancelAndJoin()
            }
        }

        return true
    }

    private suspend fun process(job: ClaimedAnalysisJob) {
        val source = sources.resolve(job.ownerSessionId, job.githubConnectionId)
        val revision = job.revision ?: fetchWithRetry { source.resolveRevision(job.repositoryUrl) }
        if (job.revision == null && !jobs.saveRevision(job, revision)) return
        val fetched = fetchWithRetry { source.fetchTree(job.repositoryUrl, revision.treeSha) }
        val tree = fetched.copy(entries = fetched.entries.map { entry ->
            entry.copy(fileId = UUID.nameUUIDFromBytes("${job.analysisId}:${entry.path}".encodeToByteArray()))
        })
        if (!jobs.markReportStarted(job)) return
        val report = reports.build(job, revision, tree, source)
        jobs.publishTree(job, tree, report)
    }
}

private suspend fun <T> fetchWithRetry(fetch: suspend () -> T): T {
    repeat(2) { attempt ->
        try {
            return fetch()
        } catch (error: RepositoryFetchException) {
            val baseDelay = 300L shl attempt
            val wait = when (error.code) {
                "GITHUB_UNAVAILABLE", "GITHUB_TIMEOUT" -> baseDelay
                "GITHUB_ACCESS_LIMITED" -> error.retryAfterMillis
                    ?.takeIf { it <= 5_000 }?.coerceAtLeast(baseDelay) ?: throw error
                else -> throw error
            }
            delay(wait + Random.nextLong(100, 301))
        }
    }
    return fetch()
}
