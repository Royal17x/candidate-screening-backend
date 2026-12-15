package com.aicodescreening.application.analysis

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.UUID

const val MAX_TEXT_FILE_BYTES = 256 * 1024
const val MAX_FILE_PAGE_LINES = 500

fun interface RepositoryBlobSource {
    suspend fun fetchBlob(repositoryUrl: String, objectSha: String): ByteArray
}

data class AnalysisFileSlice(
    val commitSha: String,
    val path: String,
    val sizeBytes: Int,
    val fromLine: Int,
    val totalLines: Int,
    val lines: List<String>
)

enum class AnalysisFileError {
    FILE_NOT_FOUND, FILE_SOURCE_NOT_FOUND, FILE_NOT_SUPPORTED, FILE_TOO_LARGE, FILE_NOT_TEXT,
    ANALYSIS_EXPIRED, GITHUB_ACCESS_REVOKED
}

class AnalysisFileException(val error: AnalysisFileError) : RuntimeException(error.name)

class ReadAnalysisFile(
    private val analyses: AnalysisRepository,
    private val sources: RepositorySourceProvider? = null,
    private val source: RepositoryBlobSource
) {
    suspend fun execute(
        ownerSessionId: UUID,
        analysisId: UUID,
        fileId: UUID,
        fromLine: Int,
        limit: Int
    ): AnalysisFileSlice {
        require(fromLine > 0 && limit in 1..MAX_FILE_PAGE_LINES)
        val analysis = analyses.findByOwnerAndId(ownerSessionId, analysisId)
        if (analysis?.isExpired() == true) {
            throw AnalysisFileException(AnalysisFileError.ANALYSIS_EXPIRED)
        }
        if (analysis?.repositoryAccessRevoked == true) {
            throw AnalysisFileException(AnalysisFileError.GITHUB_ACCESS_REVOKED)
        }
        val file = analyses.findFile(ownerSessionId, analysisId, fileId)
            ?: throw AnalysisFileException(AnalysisFileError.FILE_NOT_FOUND)

        if (file.kind != "blob" || (file.mode != "100644" && file.mode != "100755") ||
            isExcludedRepositoryPath(file.path)
        ) {
            throw AnalysisFileException(AnalysisFileError.FILE_NOT_SUPPORTED)
        }
        if (file.sizeBytes != null && file.sizeBytes > MAX_TEXT_FILE_BYTES) {
            throw AnalysisFileException(AnalysisFileError.FILE_TOO_LARGE)
        }

        val reader = if (file.githubConnectionId == null) source else {
            sources?.resolve(ownerSessionId, file.githubConnectionId)
                ?: throw AnalysisFileException(AnalysisFileError.GITHUB_ACCESS_REVOKED)
        }
        val bytes = file.cachedContent ?: reader.fetchBlob(file.repositoryUrl, file.objectSha)
        val text = decodeSnapshotText(bytes)

        val lines = if (text.isEmpty()) {
            emptyList()
        } else {
            val split = text.lines()
            if (text.endsWith('\n') || text.endsWith('\r')) split.dropLast(1) else split
        }

        return AnalysisFileSlice(
            commitSha = file.commitSha,
            path = file.path,
            sizeBytes = bytes.size,
            fromLine = fromLine,
            totalLines = lines.size,
            lines = lines.drop(fromLine - 1).take(limit)
        )
    }
}

internal fun decodeSnapshotText(bytes: ByteArray): String {
    if (bytes.size > MAX_TEXT_FILE_BYTES) {
        throw AnalysisFileException(AnalysisFileError.FILE_TOO_LARGE)
    }
    val text = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    } catch (_: CharacterCodingException) {
        throw AnalysisFileException(AnalysisFileError.FILE_NOT_TEXT)
    }
    if (text.any { it.isISOControl() && it !in "\r\n\t" }) {
        throw AnalysisFileException(AnalysisFileError.FILE_NOT_TEXT)
    }
    if (text.lineSequence().first() == "version https://git-lfs.github.com/spec/v1") {
        throw AnalysisFileException(AnalysisFileError.FILE_NOT_SUPPORTED)
    }
    return text
}
