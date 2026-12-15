package com.aicodescreening.contracts.analysis

import kotlinx.serialization.Serializable

@Serializable
data class CreateAnalysisRequest(
    val repositoryUrl: String,
    val roleText: String,
    val roleProfile: String,
    val level: CandidateLevel,
    val accessMode: RepositoryAccessMode,
    val githubConnectionId: String? = null,
    val options: AnalysisOptions,
    val aiConsent: AiConsent
)

@Serializable
enum class CandidateLevel {
    JUNIOR, MIDDLE, SENIOR
}

@Serializable
enum class RepositoryAccessMode {
    PUBLIC, PRIVATE
}

@Serializable
data class AnalysisOptions(
    val analyzeReadme: Boolean,
    val analyzeStructure: Boolean,
    val analyzeTechnologies: Boolean,
    val analyzeKeyPlaces: Boolean,
    val analyzeAiSignals: Boolean
)

@Serializable
data class AiConsent(
    val granted: Boolean,
    val noticeVersion: String
)