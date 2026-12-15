package com.aicodescreening.contracts.analysis

import kotlinx.serialization.Serializable

@Serializable
data class AnalysisStatusResponse(
    val analysisId: String,
    val status: AnalysisStatus,
    val createdAt: String,
    val stage: String?,
    val progressPercent: Int,
    val cancelRequested: Boolean,
    val warnings: List<String>,
    val failureCode: String? = null,
    val expiresAt: String? = null
)
