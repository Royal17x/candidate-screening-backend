package com.aicodescreening.contracts.analysis

import kotlinx.serialization.Serializable

@Serializable
data class AnalysisFileResponse(
    val commitSha: String,
    val path: String,
    val sizeBytes: Int,
    val fromLine: Int,
    val totalLines: Int,
    val lines: List<String>
)
