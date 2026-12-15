package com.aicodescreening.application.analysis

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RepositoryReportBuilderTest {
    @Test
    fun reportsGradleDependencyAndKotlinImportWithoutAi() = runTest {
        val report = analyze(
            mapOf(
                "settings.gradle.kts" to """
                    include(
                        "app",
                        ":core",
                        // ":unused"
                    )
                """.trimIndent(),
                "app/build.gradle.kts" to "dependencies {\n    implementation(project(\":core\"))\n}",
                "core/build.gradle.kts" to "plugins { kotlin(\"jvm\") }",
                "app/src/main/kotlin/demo/App.kt" to "package demo\n\nimport core.Store as DataStore\nclass App",
                "core/src/main/kotlin/core/Store.kt" to "package core\n\ninterface Store"
            )
        )

        assertEquals("DISABLED", report.components["aiEnrichment"])
        assertTrue("Модулей, объявленных в настройках Gradle: 2." in report.summary)
        val gradle = report.questions.single { it.keyPlaceId.endsWith(":GRADLE-PROJECT") }
        assertEquals("app/build.gradle.kts", gradle.evidence.path)
        assertEquals(2, gradle.evidence.fromLine)
        assertTrue("core/build.gradle.kts:1" in gradle.text)
        val kotlin = report.questions.single { it.keyPlaceId.endsWith(":KOTLIN-IMPORT") }
        assertEquals("app/src/main/kotlin/demo/App.kt", kotlin.evidence.path)
        assertEquals(3, kotlin.evidence.fromLine)
        assertEquals(listOf("import core.Store as DataStore"), kotlin.evidence.lines)
        assertTrue("core/src/main/kotlin/core/Store.kt:3" in kotlin.text)
        val places = report.keyPlaces.associateBy { it.id }
        val gradleTarget = assertNotNull(places.getValue(gradle.keyPlaceId).targetEvidence)
        assertEquals("core/build.gradle.kts", gradleTarget.path)
        assertEquals(1, gradleTarget.fromLine)
        assertEquals(listOf("plugins { kotlin(\"jvm\") }"), gradleTarget.lines)
        val kotlinTarget = assertNotNull(places.getValue(kotlin.keyPlaceId).targetEvidence)
        assertEquals("core/src/main/kotlin/core/Store.kt", kotlinTarget.path)
        assertEquals(3, kotlinTarget.fromLine)
        assertEquals(listOf("interface Store"), kotlinTarget.lines)
    }

    @Test
    fun readsImportedFileBeforeAlphabeticalFallbackAndIgnoresUnverifiedImports() = runTest {
        val files = mapOf(
            "src/main/kotlin/App.kt" to """
                package demo
                import demo.ZStore
                import outside.Library
                import demo.Missing
                /* import demo.Commented */
                class App
            """.trimIndent(),
            "src/main/kotlin/ZStore.kt" to "package demo\nclass ZStore",
            "src/main/kotlin/Missing.kt" to "package other\nclass Missing",
            "src/main/kotlin/Commented.kt" to "package demo\nclass Commented"
        ) + (1..18).associate { "src/test/kotlin/AA$it.kt" to "package demo\nclass AA$it" }

        val report = analyze(files, ReportSettings(aiConsent = ReportConsent(true, "1")))

        assertEquals(16, report.inspectedFileCount)
        assertEquals("UNAVAILABLE", report.components["aiEnrichment"])
        val question = report.questions.single { it.keyPlaceId.endsWith(":KOTLIN-IMPORT") }
        assertTrue("ZStore.kt:2" in question.text)
    }

    @Test
    fun keepsHtmlQuestionsAndHonorsDisabledKeyPlaces() = runTest {
        val files = mapOf("index.html" to "<!doctype html>\n<html lang=\"ru\">")
        val report = analyze(files)
        assertEquals("HTML", report.technologies.single().name)
        assertEquals("index.html", report.questions.single().evidence.path)

        val structureOnly = analyze(
            mapOf("settings.gradle" to "include ':app', ':core'") + files,
            ReportSettings(options = ReportOptions(analyzeTechnologies = false, analyzeKeyPlaces = false))
        )
        assertEquals("DISABLED", structureOnly.components["keyPlaces"])
        assertTrue("настройках Gradle: 2." in structureOnly.summary)
        assertFalse(structureOnly.questions.isNotEmpty())
    }

    @Test
    fun keepsEvidenceBasedQuestionsWhenAiFailsOrEnrichesOtherQuestions() = runTest {
        val files = mapOf(
            "src/main/kotlin/App.kt" to "package demo\nimport demo.Store\nsuspend fun load() = Store()",
            "src/main/kotlin/Store.kt" to "package demo\nclass Store"
        )
        val settings = ReportSettings(aiConsent = ReportConsent(true, "1"))
        val failure = analyze(files, settings, AiAnalysisGateway { _, _ ->
            throw AiAnalysisException("AI_UNAVAILABLE")
        })
        val success = analyze(files, settings, AiAnalysisGateway { topics, _ ->
            assertEquals(listOf(AiQuestionTopic(1, "ASYNC")), topics)
            listOf(AiQuestionDraft(1, "Как проверить отмену загрузки?"))
        })

        assertEquals("UNAVAILABLE", failure.components["aiEnrichment"])
        assertTrue(failure.warnings.single().startsWith("AI_UNAVAILABLE"))
        assertEquals("READY", success.components["aiEnrichment"])
        assertEquals(
            failure.questions.single { it.topic == "STRUCTURE" }.text,
            success.questions.single { it.topic == "STRUCTURE" }.text
        )
        assertTrue("Как проверить отмену загрузки?" in success.questions.single { it.topic == "ASYNC" }.text)
    }

    @Test
    fun sendsGigaChatAnExcerptOnlyWithCurrentConsentForPublicCode() = runTest {
        val files = mapOf("src/main/kotlin/App.kt" to "package test\nsuspend fun load() = fetch()")
        val seen = mutableListOf<AiQuestionTopic>()
        val gigaChat = object : GigaChatGateway {
            override suspend fun checkConnection() = Unit
            override suspend fun questions(topics: List<AiQuestionTopic>, level: String): List<AiQuestionDraft> {
                seen += topics
                return topics.map { AiQuestionDraft(it.number, "Как проверить отмену загрузки?") }
            }
        }
        val current = ReportSettings(roleProfile = "ANDROID", aiConsent = ReportConsent(true, "2"))
        val old = current.copy(aiConsent = ReportConsent(true, "1"))

        assertEquals("DISABLED", analyze(files, old, gigaChat).components["aiEnrichment"])
        val privateReport = analyze(files, current, gigaChat, connectionId = UUID.randomUUID())
        assertEquals("DISABLED", privateReport.components["aiEnrichment"])
        assertTrue(seen.isEmpty())

        val report = analyze(files, current, gigaChat)
        assertEquals("READY", report.components["aiEnrichment"])
        assertTrue(seen.any { it.role == "ANDROID" && it.excerpt?.contains("load()") == true })
        assertTrue(report.questions.any { it.text.startsWith("src/main/kotlin/App.kt:2.") })
    }

    @Test
    fun keepsValidGigaChatQuestionsWhenOtherDraftsAreMissingOrInvalid() = runTest {
        val files = mapOf(
            "src/main/kotlin/App.kt" to "package test\nsuspend fun load() = fetch()",
            "src/main/kotlin/Tasks.kt" to "package test\nsuspend fun update() = store()"
        )
        val requestedNumbers = mutableListOf<List<Int>>()
        val gigaChat = object : GigaChatGateway {
            override suspend fun checkConnection() = Unit
            override suspend fun questions(topics: List<AiQuestionTopic>, level: String): List<AiQuestionDraft> {
                requestedNumbers += topics.map { it.number }
                return if (requestedNumbers.size == 1) {
                    listOf(
                        AiQuestionDraft(topics.first().number, "Как гарантировать\nотмену фоновой операции?"),
                        AiQuestionDraft(topics.last().number, "Коротко")
                    )
                } else {
                    topics.map { AiQuestionDraft(it.number, "Коротко") }
                }
            }
        }
        val settings = ReportSettings(roleProfile = "ANDROID", aiConsent = ReportConsent(true, "2"))
        val report = analyze(files, settings, gigaChat)

        assertEquals("PARTIAL", report.components["aiEnrichment"])
        assertEquals(1, report.questions.count { it.text.contains("Как гарантировать отмену") })
        assertTrue(report.questions.none { it.text.contains("Коротко") })
        assertTrue(requestedNumbers.first().size >= 2)
        assertEquals(requestedNumbers.first().drop(1), requestedNumbers.last())
    }

    @Test
    fun fillsMissingGigaChatQuestionsWithoutReplacingAcceptedOnes() = runTest {
        val files = (1..4).associate { number ->
            "src/main/kotlin/Task$number.kt" to "package test\nsuspend fun load$number() = fetch()"
        }
        val requestedNumbers = mutableListOf<List<Int>>()
        val gigaChat = object : GigaChatGateway {
            override suspend fun checkConnection() = Unit
            override suspend fun questions(topics: List<AiQuestionTopic>, level: String): List<AiQuestionDraft> {
                requestedNumbers += topics.map { it.number }
                return if (requestedNumbers.size == 1) {
                    listOf(AiQuestionDraft(2, "Как убедиться, что операция отменяется?"))
                } else {
                    topics.map { AiQuestionDraft(it.number, "Как протестировать операцию ${it.number} при ошибке?") } +
                        AiQuestionDraft(2, "Лишний вопрос из второго ответа?")
                }
            }
        }
        val settings = ReportSettings(roleProfile = "ANDROID", aiConsent = ReportConsent(true, "2"))
        val report = analyze(files, settings, gigaChat)

        assertEquals(listOf(listOf(1, 2, 3, 4), listOf(1, 3, 4)), requestedNumbers)
        assertEquals("READY", report.components["aiEnrichment"])
        assertEquals(3, report.questions.count { "Как протестировать операцию" in it.text })
        assertEquals(1, report.questions.count { "Как убедиться" in it.text })
        assertTrue(report.questions.none { "Лишний вопрос" in it.text })
    }

    @Test
    fun prioritizesMainCodeAndSendsDifferentTopicsToGigaChat() = runTest {
        val tests = (1..18).associate { index ->
            "app/src/androidTest/kotlin/Sample${index}Test.kt" to "package test\nsuspend fun test$index() = run()"
        }
        val sources = mapOf(
            "app/src/main/kotlin/TaskRepository.kt" to "package app\nsuspend fun getTasks() = load()",
            "app/src/main/kotlin/TaskService.kt" to "package app\nsuspend fun refresh() = load()",
            "app/src/main/kotlin/ApiRoutes.kt" to "package app\nfun routes() = routing { load() }",
            "app/src/main/kotlin/TaskStore.kt" to "package app\nfun save() = transaction { store() }",
            "app/src/main/kotlin/TaskSync.kt" to "package app\nsuspend fun sync() = upload()",
            "app/src/main/kotlin/TaskCleanup.kt" to "package app\nfun cleanup() = transaction { removeOldTasks() }",
            "settings.gradle.kts" to "include(\"app\")",
            "app/build.gradle.kts" to "plugins { kotlin(\"jvm\") }"
        )
        val requested = mutableListOf<AiQuestionTopic>()
        val gigaChat = object : GigaChatGateway {
            override suspend fun checkConnection() = Unit
            override suspend fun questions(topics: List<AiQuestionTopic>, level: String): List<AiQuestionDraft> {
                requested += topics
                return topics.map { AiQuestionDraft(it.number, "Как проверить указанную операцию ${it.number}?") }
            }
        }
        val settings = ReportSettings(roleProfile = "BACKEND", aiConsent = ReportConsent(true, "2"))
        val report = analyze(tests + sources, settings, gigaChat)

        assertTrue(report.questions.first().evidence.path.contains("/src/main/"))
        assertEquals(setOf("ASYNC", "API", "DATA"), requested.take(3).map { it.topic }.toSet())
        assertEquals(6, requested.size)
        assertTrue(requested.none { "suspend fun test" in it.excerpt.orEmpty() })
        assertEquals("READY", report.components["aiEnrichment"])
    }

    private suspend fun analyze(
        files: Map<String, String>,
        settings: ReportSettings = ReportSettings(),
        ai: AiAnalysisGateway? = null,
        connectionId: UUID? = null
    ): AnalysisReport {
        val entries = files.map { (path, content) ->
            RepositoryTreeEntry(path, "blob", "100644", path, content.toByteArray().size.toLong(), UUID.randomUUID())
        }
        val revision = RepositoryRevision("main", "commit", "tree")
        val job = ClaimedAnalysisJob(
            UUID.randomUUID(), UUID.randomUUID(), "https://github.com/example/demo", revision,
            Json.encodeToString(settings), UUID.randomUUID(), connectionId
        )
        val builder = RepositoryReportBuilder(RepositoryBlobSource { _, sha -> files.getValue(sha).toByteArray() }, ai)
        return builder.build(job, revision, RepositoryTree(entries, false)).report
    }
}
