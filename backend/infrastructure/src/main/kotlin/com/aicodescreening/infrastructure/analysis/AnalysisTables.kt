package com.aicodescreening.infrastructure.analysis

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

internal object AnalysesTable : Table("analyses") {
    val id = javaUUID("id")
    val ownerSessionId = javaUUID("owner_session_id")
    val repositoryUrl = text("repository_url")
    val accessMode = text("access_mode")
    val githubConnectionId = javaUUID("github_connection_id").nullable()
    val settingsSnapshot = jsonb<String>("settings_snapshot", { it }, { it })
    val status = text("status")
    val createdAt = timestampWithTimeZone("created_at")
    val expiresAt = timestampWithTimeZone("expires_at").nullable()
    val stage = text("stage").nullable()
    val progressPercent = integer("progress_percent").default(0)
    val failureCode = text("failure_code").nullable()
    val repositoryBranch = text("repository_branch").nullable()
    val commitSha = text("commit_sha").nullable()
    val treeSha = text("tree_sha").nullable()
    val treeReady = bool("tree_ready").default(false)
    val treeTruncated = bool("tree_truncated").default(false)
}

internal object AnalysisJobsTable : Table("analysis_jobs") {
    val analysisId = javaUUID("analysis_id")
    val status = text("status")
    val nextAttemptAt = timestampWithTimeZone("next_attempt_at")
    val attempts = integer("attempts").default(0)
    val leaseUntil = timestampWithTimeZone("lease_until").nullable()
    val leaseToken = javaUUID("lease_token").nullable()
    val cancelRequestedAt = timestampWithTimeZone("cancel_requested_at").nullable()
}

internal object IdempotencyRecordsTable : Table("idempotency_records") {
    val ownerSessionId = javaUUID("owner_session_id")
    val key = javaUUID("idempotency_key")
    val analysisId = javaUUID("analysis_id")
    val requestHash = binary("request_hash")
}

internal object RepositoryTreeEntriesTable : Table("repository_tree_entries") {
    val analysisId = javaUUID("analysis_id")
    val fileId = javaUUID("file_id").databaseGenerated()
    val path = text("path")
    val kind = text("kind")
    val mode = text("mode")
    val objectSha = text("object_sha")
    val sizeBytes = long("size_bytes").nullable()
}

internal object AnalysisReportsTable : Table("analysis_reports") {
    val analysisId = javaUUID("analysis_id")
    val payload = jsonb<String>("payload", { it }, { it })
}

internal object SourceFilesTable : Table("source_files") {
    val fileId = javaUUID("file_id")
    val content = binary("content")
}

internal object AnalysisAdmissionsTable : Table("analysis_admissions") {
    val analysisId = javaUUID("analysis_id")
    val ownerSessionId = javaUUID("owner_session_id")
    val admittedAt = timestampWithTimeZone("admitted_at")
}
