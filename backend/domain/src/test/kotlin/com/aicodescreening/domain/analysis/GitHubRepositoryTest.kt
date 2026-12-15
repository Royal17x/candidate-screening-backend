package com.aicodescreening.domain.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class GitHubRepositoryTest {
    @Test
    fun normalizesRepositoryUrl() {
        val repository = assertNotNull(
            GitHubRepository.parse(" https://github.com/Owner/Repo.git/ ")
        )

        assertEquals("owner", repository.owner)
        assertEquals("repo", repository.name)
        assertEquals("https://github.com/owner/repo", repository.url)
    }

    @Test
    fun rejectsUnsupportedUrls() {
        val urls = listOf(
            "http://github.com/owner/repo",
            "https://github.com.example.org/owner/repo",
            "https://user:password@github.com/owner/repo",
            "https://github.com/owner/repo/tree/main",
            "https://github.com/owner/..",
            "git@github.com:owner/repo.git"
        )

        for (url in urls) {
            assertNull(GitHubRepository.parse(url), url)
        }
    }
}