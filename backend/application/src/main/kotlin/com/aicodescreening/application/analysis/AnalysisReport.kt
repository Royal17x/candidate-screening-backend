package com.aicodescreening.application.analysis

import kotlinx.serialization.Serializable
import java.util.UUID

class InspectedFile(val fileId: UUID, val bytes: ByteArray)

data class BuiltAnalysisReport(val report: AnalysisReport, val sources: List<InspectedFile>)

@Serializable
data class AnalysisReport(
    val commitSha: String,
    val branch: String,
    val rubricVersion: String,
    val summary: String,
    val fileCount: Int,
    val inspectedFileCount: Int,
    val technologies: List<TechnologyEvidence>,
    val keyPlaces: List<KeyPlace>,
    val questions: List<InterviewQuestion>,
    val aiSignals: List<AiSignal>,
    val components: Map<String, String>,
    val warnings: List<String>
) {
    val isPartial: Boolean get() = warnings.isNotEmpty()
}

@Serializable
data class SourceEvidence(
    val fileId: String,
    val path: String,
    val fromLine: Int,
    val toLine: Int,
    val lines: List<String>
)

@Serializable
data class TechnologyEvidence(val name: String, val evidence: SourceEvidence)

@Serializable
data class KeyPlace(
    val id: String,
    val title: String,
    val topic: String,
    val ruleId: String,
    val relevanceScore: Int,
    val complexity: String,
    val evidence: SourceEvidence,
    val relatedKeyPlaceIds: List<String> = emptyList(),
    val targetEvidence: SourceEvidence? = null
)

@Serializable
data class InterviewQuestion(
    val id: String,
    val text: String,
    val topic: String,
    val keyPlaceId: String,
    val evidence: SourceEvidence,
    val sourceType: String = "CODE"
)

@Serializable
data class AiSignal(
    val observation: String,
    val alternativeExplanation: String,
    val evidence: SourceEvidence
)

@Serializable
internal data class ReportSettings(
    val roleProfile: String = "",
    val level: String = "MIDDLE",
    val options: ReportOptions = ReportOptions(),
    val aiConsent: ReportConsent = ReportConsent()
)

@Serializable
internal data class ReportOptions(
    val analyzeReadme: Boolean = false,
    val analyzeStructure: Boolean = true,
    val analyzeTechnologies: Boolean = true,
    val analyzeKeyPlaces: Boolean = true,
    val analyzeAiSignals: Boolean = false
)

@Serializable
internal data class ReportConsent(val granted: Boolean = false, val noticeVersion: String = "")
