package com.aicodescreening.application.analysis

private val ignoredDirectories = setOf(".git", ".gradle", "node_modules", "build", "dist", "coverage", "vendor", "generated")
private val ignoredFiles = setOf(
    "package-lock.json", "pnpm-lock.yaml", "gradlew", "gradlew.bat",
    "local.properties", "google-services.json", "credentials.json", "secrets.json"
)

internal fun isExcludedRepositoryPath(path: String): Boolean {
    val segments = path.lowercase().split('/')
    if ('\\' in path || segments.any { it in ignoredDirectories || it.isEmpty() || it == "." || it == ".." }) {
        return true
    }
    val name = segments.last()
    return name.startsWith(".env") || name in ignoredFiles || name.contains(".min.") ||
        name.contains(".generated.") || name.endsWith(".lock") ||
        name.substringAfterLast('.', "") in setOf("pem", "key", "p12", "jks", "keystore")
}
