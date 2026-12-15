package com.aicodescreening.application.analysis

internal data class IndexedSource(val entry: RepositoryTreeEntry, val lines: List<String>) {
    fun evidence(start: Int, end: Int = start) = SourceEvidence(
        fileId = checkNotNull(entry.fileId).toString(),
        path = entry.path,
        fromLine = start + 1,
        toLine = end + 1,
        lines = lines.subList(start, end + 1).toList()
    )
}

internal data class RepositoryRelationship(
    val ruleId: String,
    val title: String,
    val source: SourceEvidence,
    val target: SourceEvidence,
    val observation: String,
    val question: String
)

internal data class RepositoryRelationships(
    val modules: Int,
    val relationships: List<RepositoryRelationship>
)

internal fun prioritizeRepositorySources(
    entries: List<RepositoryTreeEntry>,
    isManifest: (String) -> Boolean
): List<RepositoryTreeEntry> {
    val (manifests, code) = entries.partition { isManifest(it.path) }
    val orderedManifests = manifests.sortedWith(compareBy<RepositoryTreeEntry>(
        { !isGradleSettings(it.path) },
        { it.path.count { character -> character == '/' } },
        { it.path }
    ))
    val kotlinSources = code.filter { it.path.endsWith(".kt") && "/src/main/" in "/${it.path}" }
        .sortedWith(compareBy<RepositoryTreeEntry>({ !entryPoint.containsMatchIn(it.path) }, { it.path }))
        .groupBy { "/${it.path}".substringBefore("/src/main/") }
    val moduleSamples = kotlinSources.values.map { it.first() }
    val remaining = code.sortedWith(compareBy<RepositoryTreeEntry>(
        { "/src/main/" !in "/${it.path}" },
        { !entryPoint.containsMatchIn(it.path) },
        { it.path }
    ))
    // Reserve room for production source files even in projects with many build scripts.
    return (orderedManifests.take(6) + moduleSamples + orderedManifests.drop(6) + remaining)
        .distinctBy { it.path }
}

internal fun inspectRepositoryRelationships(sources: List<IndexedSource>): RepositoryRelationships {
    val parsed = sources.associateWith { codeLines(it.lines) }
    val kotlin = sources.filter { it.entry.path.endsWith(".kt") }
    val declarations = buildList {
        for (source in kotlin) {
            val lines = parsed.getValue(source)
            val packageName = lines.firstNotNullOfOrNull { packageLine.matchEntire(it)?.groupValues?.get(1) }
                ?: continue
            lines.forEachIndexed { index, line ->
                val name = declaration.find(line)?.groupValues?.get(1) ?: return@forEachIndexed
                add("$packageName.$name" to source.evidence(index, (index + 4).coerceAtMost(source.lines.lastIndex)))
            }
        }
    }.groupBy({ it.first }, { it.second })
    val imports = kotlin.flatMap { source ->
        parsed.getValue(source).mapIndexedNotNull { index, line ->
            val symbol = importLine.matchEntire(line)?.groupValues?.get(1) ?: return@mapIndexedNotNull null
            val target = declarations[symbol]?.singleOrNull() ?: return@mapIndexedNotNull null
            if (source.entry.path == target.path) return@mapIndexedNotNull null
            RepositoryRelationship(
                "KOTLIN-IMPORT",
                "Локальный импорт ${symbol.substringAfterLast('.')}",
                source.evidence(index),
                target,
                "Файл импортирует ${symbol.substringAfterLast('.')} из ${target.path}:${target.fromLine}.",
                "Какая ответственность у каждого из этих файлов и как вы бы проверили их взаимодействие?"
            )
        }
    }.distinctBy { it.source.path to it.target.path }

    val buildsByPath = sources.filter { isGradleBuild(it.entry.path) }.associateBy { it.entry.path }
    val modulePaths = mutableSetOf<String>()
    val dependencies = mutableListOf<RepositoryRelationship>()
    for (settings in sources.filter { isGradleSettings(it.entry.path) }) {
        val directory = settings.entry.path.substringBeforeLast('/', "")
        val settingsLines = parsed.getValue(settings)
        val modules = gradleIncludes.findAll(settingsLines.joinToString("\n")).flatMap { include ->
            modulePath.findAll(include.groupValues[1].ifEmpty { include.groupValues[2] })
                .map { ":" + it.groupValues[1].removePrefix(":") }
        }.toSet()
        modulePaths += modules.map { joinRepositoryPath(directory, it.drop(1).replace(':', '/')) }
        if (settingsLines.any { customGradleLayout.containsMatchIn(it) }) continue
        val builds = (modules + ":").mapNotNull { module ->
            val moduleDirectory = joinRepositoryPath(directory, module.drop(1).replace(':', '/'))
            val build = buildsByPath[joinRepositoryPath(moduleDirectory, "build.gradle.kts")]
                ?: buildsByPath[joinRepositoryPath(moduleDirectory, "build.gradle")]
            build?.let { module to it }
        }.toMap()
        for ((module, build) in builds) {
            parsed.getValue(build).forEachIndexed { index, line ->
                val targetModule = projectDependency.find(line)?.groupValues?.get(1) ?: return@forEachIndexed
                val target = builds[targetModule] ?: return@forEachIndexed
                if (module == targetModule) return@forEachIndexed
                val targetLines = parsed.getValue(target)
                val targetLine = targetLines.indexOfFirst { it.isNotBlank() }
                if (targetLine < 0) return@forEachIndexed
                dependencies += RepositoryRelationship(
                    "GRADLE-PROJECT",
                    "Зависимость $module → $targetModule",
                    build.evidence(index),
                    target.evidence(targetLine, (targetLine + 4).coerceAtMost(target.lines.lastIndex)),
                    "Модуль $module зависит от $targetModule (${target.entry.path}:${targetLine + 1}).",
                    "Почему зависимость направлена в эту сторону и где должна проходить граница между модулями?"
                )
            }
        }
    }

    return RepositoryRelationships(
        modulePaths.size,
        (dependencies + imports).distinctBy { Triple(it.ruleId, it.source.path, it.target.path) }
    )
}

private fun joinRepositoryPath(directory: String, name: String): String =
    listOf(directory, name).filter { it.isNotEmpty() }.joinToString("/")

internal fun isGradleSettings(path: String): Boolean =
    path.substringAfterLast('/') in setOf("settings.gradle", "settings.gradle.kts")

private fun isGradleBuild(path: String): Boolean =
    path.substringAfterLast('/') in setOf("build.gradle", "build.gradle.kts")

internal fun importedKotlinFiles(source: IndexedSource): List<String> {
    if (!source.entry.path.endsWith(".kt")) return emptyList()
    return codeLines(source.lines).mapNotNull { line ->
        val symbol = importLine.matchEntire(line)?.groupValues?.get(1) ?: return@mapNotNull null
        symbol.substringAfterLast('.') + ".kt"
    }.distinct()
}

// Keep quoted Gradle arguments while ignoring comments and multiline Kotlin strings.
private fun codeLines(lines: List<String>): List<String> {
    var commentDepth = 0
    var rawString = false
    return lines.map { line ->
        buildString {
            var index = 0
            for (token in sourceTokens.findAll(line)) {
                if (commentDepth == 0 && !rawString) append(line.substring(index, token.range.first))
                index = token.range.last + 1
                when {
                    rawString -> if (token.value == "\"\"\"") rawString = false
                    commentDepth > 0 -> when (token.value) {
                        "/*" -> commentDepth++
                        "*/" -> commentDepth--
                        else -> Unit
                    }
                    token.value == "/*" -> {
                        commentDepth++
                        append(' ')
                    }
                    token.value == "\"\"\"" -> {
                        rawString = true
                        append(' ')
                    }
                    token.value == "//" -> return@buildString
                    else -> append(token.value)
                }
            }
            if (commentDepth == 0 && !rawString) append(line.substring(index))
        }
    }
}

private val identifier = "[A-Za-z_][A-Za-z0-9_]*"
private val qualifiedName = "$identifier(?:\\.$identifier)*"
private val packageLine = Regex("^\\s*package +($qualifiedName)\\s*;?\\s*$")
private val importLine = Regex("^\\s*import +($qualifiedName)(?: +as +$identifier)?\\s*;?\\s*$")
private val declaration = Regex(
    "^(?:(?:public|internal|open|abstract|sealed|data|enum|annotation|value|expect|actual|final|suspend|inline|tailrec|operator|infix|external|const) +)*" +
        "(?:class|interface|object|typealias|fun|val|var) +($identifier)(?![\\w.])"
)
private val moduleId = "[A-Za-z0-9_.-]+(?::[A-Za-z0-9_.-]+)*"
private val modulePath = Regex("""["'](:?$moduleId)["']""")
private val gradleIncludes = Regex("""(?m)^\h*include(?:\s*\(([^()]*)\)|\h+([^\n]+))""")
private val customGradleLayout = Regex("""\b(projectDir|buildFileName)\s*=""")
private val projectDependency =
    Regex("""^\s*(?:api|implementation|compileOnly|runtimeOnly|testImplementation|androidTestImplementation)\s*(?:\(\s*|\s+)project\s*\(\s*(?:path\s*[:=]\s*)?["'](:$moduleId)["']\s*\)""")
private val sourceTokens = Regex("\"\"\"|/\\*|\\*/|//|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'")
private val entryPoint = Regex(
    "(Main|Application|Activity|Screen|ViewModel|Routes?|Service|UseCase|Repository|Controller|Dao)\\.kt$"
)
