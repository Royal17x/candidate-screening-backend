package com.aicodescreening.contracts.analysis

import kotlinx.serialization.Serializable

@Serializable
data class CreateAnalysisResponse(
    val analysisId: String,
    val status: AnalysisStatus,
    val statusUrl: String,
    val createdAt: String
)

@Serializable
enum class AnalysisStatus {
    QUEUED, RUNNING, COMPLETED, PARTIAL, FAILED, CANCELLED
}