package com.aicodescreening.domain.analysis

import java.util.Locale

class GitHubRepository private constructor(
    val owner: String,
    val name: String
) {
    val url: String
        get() = "https://github.com/$owner/$name"

    companion object {
        private val urlPattern = Regex(
            """(?i:https://github\.com)/([A-Za-z0-9]+(?:-[A-Za-z0-9]+)*)/([A-Za-z0-9._-]+)/?"""
        )

        fun parse(value: String): GitHubRepository? {
            val match = urlPattern.matchEntire(value.trim()) ?: return null
            val owner = match.groupValues[1].lowercase(Locale.ROOT)
            val name = match.groupValues[2]
                .lowercase(Locale.ROOT)
                .removeSuffix(".git")

            if (name.isEmpty() || name == "." || name == "..") {
                return null
            }

            return GitHubRepository(owner, name)
        }
    }
}