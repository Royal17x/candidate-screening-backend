package com.aicodescreening.contracts.analysis

import kotlinx.serialization.Serializable

@Serializable
data class AnalysisTreeResponse(
    val commitSha: String,
    val entries: List<AnalysisTreeEntry>,
    val nextCursor: String?,
    val truncated: Boolean
)

@Serializable
data class AnalysisTreeEntry(
    val path: String,
    val kind: String,
    val mode: String,
    val sizeBytes: Long?,
    val fileId: String? = null
)
