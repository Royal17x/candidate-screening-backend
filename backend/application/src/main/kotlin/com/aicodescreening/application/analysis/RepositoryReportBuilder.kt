package com.aicodescreening.application.analysis

import kotlinx.serialization.json.Json
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

class RepositoryReportBuilder(
    private val blobs: RepositoryBlobSource,
    private val ai: AiAnalysisGateway? = null,
    private val personalAi: suspend (UUID) -> GigaChatGateway? = { null }
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun build(
        job: ClaimedAnalysisJob,
        revision: RepositoryRevision,
        tree: RepositoryTree,
        blobSource: RepositoryBlobSource = blobs
    ): BuiltAnalysisReport {
        val settings = json.decodeFromString<ReportSettings>(job.settingsJson)
        val options = settings.options
        val warnings = mutableListOf<String>()
        if (tree.truncated) warnings += "Дерево репозитория усечено."
        val candidates = if (options.analyzeTechnologies || options.analyzeKeyPlaces || options.analyzeAiSignals) {
            prioritizeRepositorySources(tree.entries.filter { isCandidate(it, options.analyzeReadme) }, ::isManifest)
        } else if (options.analyzeStructure) {
            tree.entries.filter { isGradleSettings(it.path) && isCandidate(it, readme = false) }.sortedBy { it.path }
        } else {
            emptyList()
        }
        val sources = mutableListOf<IndexedSource>()
        val inspected = mutableListOf<InspectedFile>()
        withTimeoutOrNull(180_000) {
            val remaining = candidates.associateByTo(linkedMapOf()) { it.path }
            val kotlinFilesByName = candidates.filter { it.path.endsWith(".kt") }
                .groupBy { it.path.substringAfterLast('/') }
            val importTargets = linkedSetOf<String>()
            repeat(minOf(candidates.size, 16)) {
                val nextPath = importTargets.firstOrNull() ?: remaining.keys.first()
                importTargets.remove(nextPath)
                val entry = remaining.getValue(nextPath)
                remaining.remove(nextPath)
                try {
                    val bytes = blobSource.fetchBlob(job.repositoryUrl, entry.objectSha)
                    val source = IndexedSource(entry, decodeSnapshotText(bytes).lines())
                    sources += source
                    inspected += InspectedFile(checkNotNull(entry.fileId), bytes)
                    if (options.analyzeKeyPlaces) {
                        importedKotlinFiles(source).forEach { name ->
                            val target = kotlinFilesByName[name]?.singleOrNull() ?: return@forEach
                            if (target.path in remaining) importTargets += target.path
                        }
                    }
                } catch (_: AnalysisFileException) {
                    return@repeat
                } catch (error: RepositoryFetchException) {
                    if (error.code == "GITHUB_ACCESS_REVOKED") throw error
                    if (error.code == "GITHUB_ACCESS_LIMITED") return@withTimeoutOrNull
                }
            }
        }
        val incomplete = sources.size < candidates.size
        if (incomplete) {
            warnings += "Прочитано ${sources.size} из ${candidates.size} подходящих файлов."
        } else if (candidates.isEmpty() && tree.entries.isNotEmpty() &&
            (options.analyzeTechnologies || options.analyzeKeyPlaces || options.analyzeAiSignals)
        ) {
            warnings += "В снимке нет поддерживаемых файлов для выбранных факторов."
        }
        val technologies = if (options.analyzeTechnologies) detectTechnologies(sources) else emptyList()
        val structure = if (options.analyzeKeyPlaces || options.analyzeStructure) {
            inspectRepositoryRelationships(sources)
        } else {
            RepositoryRelationships(0, emptyList())
        }
        val links = if (options.analyzeKeyPlaces) {
            structure.relationships
                .distinctBy { it.source.path to it.source.fromLine }
                .take(6)
                .associateBy(::relationshipPlace)
        } else {
            emptyMap()
        }
        val ranked = if (options.analyzeKeyPlaces) {
            keyPlaces(sources, settings.roleProfile).take(12 - links.size) + links.keys
        } else {
            emptyList()
        }
        val places = ranked.map { place ->
            val link = links[place]
            place.copy(relatedKeyPlaceIds = ranked.asSequence()
                .filter {
                    if (link != null) it.evidence.path == link.target.path
                    else it.id != place.id && it.topic == place.topic
                }
                .take(3).map { it.id }.toList())
        }
        val linksById = links.mapKeys { (place, _) -> place.id }
        val questions = enrich(
            places.map { question(it, settings.level, linksById[it.id]) },
            settings,
            warnings,
            linksById.keys,
            publicRepository = job.githubConnectionId == null,
            ai = if (settings.aiConsent.granted && settings.aiConsent.noticeVersion == "2" && job.githubConnectionId == null) {
                personalAi(job.ownerSessionId) ?: ai
            } else ai
        )
        val signals = if (options.analyzeAiSignals) repeatedComments(sources) else emptyList()
        val files = tree.entries.count { it.kind == "blob" }
        val summary = buildString {
            append("В снимке найдено файлов: $files. Изучено текстовых файлов: ${sources.size}.")
            if (technologies.isNotEmpty()) {
                append(" Обнаружены технологии: ${technologies.joinToString { it.name }}.")
            }
            if (options.analyzeStructure && structure.modules > 0) {
                append(" Модулей, объявленных в настройках Gradle: ${structure.modules}.")
            }
            if (options.analyzeKeyPlaces && structure.relationships.isNotEmpty()) {
                append(" Подтверждено связей между прочитанными файлами: ${structure.relationships.size}.")
            }
        }
        val report = AnalysisReport(
            commitSha = revision.commitSha,
            branch = revision.branch,
            rubricVersion = "2",
            summary = summary,
            fileCount = files,
            inspectedFileCount = sources.size,
            technologies = technologies,
            keyPlaces = places,
            questions = questions.items,
            aiSignals = signals,
            components = mapOf(
                "structure" to component(options.analyzeStructure, tree.truncated, tree.entries.isNotEmpty()),
                "technologies" to component(options.analyzeTechnologies, incomplete, technologies.isNotEmpty()),
                "keyPlaces" to component(options.analyzeKeyPlaces, incomplete, places.isNotEmpty()),
                "questions" to component(options.analyzeKeyPlaces, incomplete, questions.items.isNotEmpty()),
                "aiSignals" to component(options.analyzeAiSignals, incomplete, signals.isNotEmpty()),
                "aiEnrichment" to questions.state
            ),
            warnings = warnings
        )
        return BuiltAnalysisReport(report, inspected)
    }

    private data class Questions(val items: List<InterviewQuestion>, val state: String)

    private suspend fun enrich(
        questions: List<InterviewQuestion>,
        settings: ReportSettings,
        warnings: MutableList<String>,
        relationshipPlaceIds: Set<String>,
        publicRepository: Boolean,
        ai: AiAnalysisGateway?
    ): Questions {
        val gigaChat = ai is GigaChatGateway
        val sourceConsent = settings.aiConsent.noticeVersion == "2"
        if (!settings.aiConsent.granted || settings.aiConsent.noticeVersion !in setOf("1", "2") ||
            sourceConsent && !publicRepository || gigaChat && !sourceConsent
        ) {
            return Questions(questions, "DISABLED")
        }
        if (questions.isEmpty()) return Questions(questions, "EMPTY")
        if (ai == null || sourceConsent && !gigaChat) {
            warnings += "AI_NOT_CONFIGURED: вопросы подготовлены по правилам анализа."
            return Questions(questions, "UNAVAILABLE")
        }
        val eligible = questions.filterNot { it.keyPlaceId in relationshipPlaceIds }
            .filter { !gigaChat || it.sourceType == "CODE" && it.evidence.lines.none(secretMarker::containsMatchIn) }
        val editable = if (gigaChat) {
            (eligible.distinctBy { it.topic } + eligible).distinctBy { it.id }.take(6)
        } else {
            eligible.take(6)
        }
        if (editable.isEmpty()) return Questions(questions, "EMPTY")
        val role = settings.roleProfile.uppercase().takeIf { it in supportedAiRoles } ?: "GENERAL"
        val topics = editable.mapIndexed { index, question ->
            if (gigaChat) {
                AiQuestionTopic(
                    index + 1, question.topic, role,
                    question.evidence.lines.joinToString("\n").take(480)
                )
            } else {
                AiQuestionTopic(index + 1, question.topic)
            }
        }
        val numberById = editable.mapIndexed { index, question -> question.id to (index + 1) }.toMap()
        val byNumber = mutableMapOf<Int, AiQuestionDraft>()
        val acceptedTexts = mutableSetOf<String>()
        var failure: AiAnalysisException? = null
        for (attempt in 1..2) {
            val pending = topics.filterNot { it.number in byNumber }
            try {
                val requested = pending.map { it.number }.toSet()
                val drafts = ai.questions(pending, settings.level)
                    .filter { it.number in requested }
                    .map { draft -> draft.copy(text = draft.text.replace(questionWhitespace, " ").trim()) }
                    .filter { it.text.length in 10..500 && it.text.none(Char::isISOControl) }
                    .groupBy { it.number }.toSortedMap().values.mapNotNull { it.singleOrNull() }
                for (draft in drafts) {
                    if (acceptedTexts.add(draft.text.lowercase())) byNumber[draft.number] = draft
                }
                if (byNumber.isEmpty()) throw AiAnalysisException("AI_INVALID_RESPONSE", "NO_VALID_QUESTIONS")
                if (!gigaChat || byNumber.size == topics.size) break
            } catch (error: AiAnalysisException) {
                if (error.code == "AI_INVALID_RESPONSE" && attempt == 1) continue
                failure = error
                break
            }
        }
        if (byNumber.isEmpty()) {
            val error = checkNotNull(failure)
            val detail = error.detail?.let { " ($it)" }.orEmpty()
            warnings += "${error.code}$detail: вопросы подготовлены по правилам анализа."
            return Questions(questions, "UNAVAILABLE")
        }
        val complete = byNumber.size == topics.size
        if (!complete) {
            val provider = if (gigaChat) "GigaChat" else "ИИ"
            warnings += "$provider уточнил ${byNumber.size} из ${topics.size} вопросов. Остальные подготовлены по правилам анализа."
        }
        return Questions(
            questions.map { question ->
                val draft = numberById[question.id]?.let(byNumber::get) ?: return@map question
                question.copy(text = "${question.evidence.path}:${question.evidence.fromLine}. ${draft.text}")
            },
            if (complete) "READY" else "PARTIAL"
        )
    }

    private fun component(enabled: Boolean, incomplete: Boolean, hasResults: Boolean): String =
        when {
            !enabled -> "DISABLED"
            incomplete && !hasResults -> "UNAVAILABLE"
            incomplete -> "PARTIAL"
            !hasResults -> "EMPTY"
            else -> "READY"
        }

    private fun isCandidate(entry: RepositoryTreeEntry, readme: Boolean): Boolean {
        if (entry.kind != "blob" || entry.mode !in setOf("100644", "100755") ||
            entry.sizeBytes == null || entry.sizeBytes > MAX_TEXT_FILE_BYTES
        ) return false
        val path = entry.path.lowercase()
        if (isExcludedRepositoryPath(path)) return false
        val name = path.substringAfterLast('/')
        if (name.startsWith("readme")) return readme
        if (name.startsWith('.')) return false
        return isManifest(path) || name.substringAfterLast('.', "") in sourceExtensions
    }

    private fun isManifest(path: String): Boolean =
        path.substringAfterLast('/').lowercase() in manifests

    private fun detectTechnologies(sources: List<IndexedSource>): List<TechnologyEvidence> {
        return technologyRules.mapNotNull { (name, pattern) ->
            sources.firstNotNullOfOrNull { source ->
                val line = source.lines.indexOfFirst { pattern.containsMatchIn(it) }
                if (line < 0) null else TechnologyEvidence(name, source.evidence(line, line))
            }
        }
    }

    private fun keyPlaces(sources: List<IndexedSource>, role: String): List<KeyPlace> {
        val preferred = when (role.uppercase()) {
            "ANDROID" -> setOf("UI", "ASYNC", "STATE")
            "FRONTEND" -> setOf("UI", "STATE", "API")
            "BACKEND" -> setOf("API", "DATA", "ASYNC")
            else -> emptySet()
        }
        return sources.flatMap { source ->
            placeRules.mapNotNull { rule ->
                val line = source.lines.indexOfFirst { rule.pattern.containsMatchIn(it) }
                if (line < 0) return@mapNotNull null
                val end = (line + 4).coerceAtMost(source.lines.lastIndex)
                val snippet = source.lines.subList(line, end + 1)
                val declaration = snippet.any { declarationPattern.containsMatchIn(it) }
                val boundaries = placeRules.count { candidate ->
                    snippet.any { candidate.pattern.containsMatchIn(it) }
                }
                val branchCount = snippet.count { branchPattern.containsMatchIn(it) }
                val score = (if (rule.topic in preferred) 40 else if (preferred.isNotEmpty()) 20 else 0) +
                    (if (declaration) 20 else 10) + (if (rule.topic == "UI") 10 else 20) +
                    (if (boundaries >= 2 || branchCount > 0) 20 else 10)
                KeyPlace(
                    id = "${source.entry.fileId}:${line + 1}:${rule.id}",
                    title = rule.title,
                    topic = rule.topic,
                    ruleId = rule.id,
                    relevanceScore = score,
                    complexity = if (branchCount >= 2 || boundaries >= 2) "MEDIUM" else "LOW",
                    evidence = source.evidence(line, end)
                )
            }
        }.sortedByDescending { it.relevanceScore }
            .groupBy { it.evidence.fileId }
            .values.flatMap { places ->
                val selected = mutableListOf<KeyPlace>()
                for (place in places) {
                    if (selected.none {
                            it.evidence.toLine >= place.evidence.fromLine &&
                                place.evidence.toLine >= it.evidence.fromLine
                        }
                    ) selected += place
                }
                selected
            }.sortedByDescending { it.relevanceScore }.take(12)
    }

    private fun relationshipPlace(relationship: RepositoryRelationship): KeyPlace {
        val evidence = relationship.source
        return KeyPlace(
            id = "${evidence.fileId}:${evidence.fromLine}:${relationship.ruleId}",
            title = relationship.title,
            topic = "STRUCTURE",
            ruleId = relationship.ruleId,
            relevanceScore = 80,
            complexity = "MEDIUM",
            evidence = evidence,
            targetEvidence = relationship.target
        )
    }

    private fun question(place: KeyPlace, level: String, relationship: RepositoryRelationship?): InterviewQuestion {
        val context = "${place.evidence.path}:${place.evidence.fromLine}"
        val topicQuestion = relationship?.let { "${it.observation} ${it.question}" } ?: when (place.topic) {
            "UI" -> "Как фрагмент определяет структуру интерфейса и за что отвечает?"
            "STATE" -> "Как здесь обновляется состояние и кто получает обновление?"
            "API" -> "Как обрабатываются входные данные и ошибки на этой границе?"
            "DATA" -> "Как здесь читаются или изменяются данные и что гарантирует согласованность?"
            else -> "Когда эта операция начинается и как она завершается или отменяется?"
        }
        val followUp = when {
            relationship != null -> ""
            level == "JUNIOR" -> ""
            level == "SENIOR" -> " Какие ограничения появятся при росте нагрузки и как их проверить?"
            else -> " Какой тест подтвердит поведение при ошибке?"
        }
        return InterviewQuestion(
            "${place.id}:question", "$context. $topicQuestion$followUp",
            place.topic, place.id, place.evidence,
            when {
                isManifest(place.evidence.path) -> "MANIFEST"
                place.evidence.path.substringAfterLast('/').startsWith("readme", ignoreCase = true) -> "README"
                else -> "CODE"
            }
        )
    }

    private fun repeatedComments(sources: List<IndexedSource>): List<AiSignal> {
        return sources.mapNotNull { source ->
            val repeated = source.lines.withIndex()
                .filter { it.value.trim().startsWith("//") && it.value.trim().length >= 35 }
                .groupBy { it.value.trim() }.values.firstOrNull { it.size >= 3 } ?: return@mapNotNull null
            val first = repeated.first().index
            AiSignal(
                observation = "Одинаковый длинный комментарий встречается ${repeated.size} раз в файле.",
                alternativeExplanation = "Повтор мог появиться из шаблона команды или при копировании. Авторство по нему не определяется.",
                evidence = source.evidence(first, first)
            )
        }.take(8)
    }

    private data class PlaceRule(val id: String, val topic: String, val title: String, val pattern: Regex)

    private companion object {
        val supportedAiRoles = setOf("ANDROID", "BACKEND", "FRONTEND", "KMP", "MULTIPLATFORM")
        val questionWhitespace = Regex("[ \\t\\r\\n]+")
        val secretMarker = Regex(
            """(?i)(BEGIN .{0,30}PRIVATE KEY|\b(?:api[_-]?key|client[_-]?secret|password|token)\s*[:=]\s*["']|\b(?:ghp_|github_pat_|sk-)[A-Za-z0-9_-]{12,})"""
        )
        val manifests = setOf("package.json", "settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts", "libs.versions.toml", "pom.xml", "cargo.toml", "go.mod", "pyproject.toml", "requirements.txt")
        val sourceExtensions = setOf("kt", "kts", "java", "js", "ts", "jsx", "tsx", "html", "css", "py", "go", "rs", "sql", "vue")
        val technologyRules = listOf(
            "Ktor" to Regex("io\\.ktor"),
            "Jetpack Compose" to Regex("androidx\\.compose|org\\.jetbrains\\.kotlin\\.plugin\\.compose"),
            "Kotlin" to Regex("org\\.jetbrains\\.kotlin|^\\s*import kotlin\\."),
            "React" to Regex("[\"']react[\"']"),
            "Next.js" to Regex("[\"']next[\"']|from [\"']next/"),
            "PostgreSQL" to Regex("org\\.postgresql|jdbc:postgresql"),
            "HTML" to Regex("<!doctype html|<html(?:\\s|>)", RegexOption.IGNORE_CASE)
        )
        val declarationPattern = Regex("\\b(fun|function|class|const|val|def)\\b")
        val branchPattern = Regex("\\b(if|when|catch|else|switch)\\b")
        val placeRules = listOf(
            PlaceRule("UI-01", "UI", "Структура интерфейса", Regex("@Composable|<(html|main|form|section|nav)(?:\\s|>)", RegexOption.IGNORE_CASE)),
            PlaceRule("STATE-01", "STATE", "Обновление состояния", Regex("\\b(useState|useReducer|MutableStateFlow|mutableStateOf|rememberSaveable)\\b")),
            PlaceRule("API-01", "API", "Граница API", Regex("routing\\s*\\{|\\b(fetch|axios)\\s*\\(|\\b(post|get|put|delete)\\s*\\(\\s*[\"']/")),
            PlaceRule("DATA-01", "DATA", "Доступ к данным", Regex("\\btransaction\\s*[(\\{]|\\bSELECT\\s+.+\\s+FROM\\s+|\\b(RoomDatabase|EntityManager)\\b")),
            PlaceRule("ASYNC-01", "ASYNC", "Асинхронная операция", Regex("\\b(suspend fun|async function|coroutineScope|launch|await)\\b"))
        )
    }
}
