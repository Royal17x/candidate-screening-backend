package com.aicodescreening.infrastructure.database

import com.aicodescreening.application.account.AccountService
import com.aicodescreening.application.account.AccountHistory
import com.aicodescreening.application.account.AccountGigaChat
import com.aicodescreening.application.session.SessionTokens
import com.aicodescreening.infrastructure.account.Pbkdf2Passwords
import com.aicodescreening.infrastructure.account.PostgresAccounts
import com.aicodescreening.infrastructure.account.PostgresAccountHistory
import com.aicodescreening.infrastructure.account.PostgresAccountGigaChat

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import com.aicodescreening.application.session.SessionRepository
import com.aicodescreening.infrastructure.session.PostgresSessionRepository
import org.jetbrains.exposed.v1.jdbc.Database
import com.aicodescreening.application.session.ActiveSessionRepository
import com.aicodescreening.application.analysis.AnalysisRepository
import com.aicodescreening.application.analysis.AiAnalysisGateway
import com.aicodescreening.application.analysis.GitHubConnections
import com.aicodescreening.infrastructure.ai.OpenAiAnalysisGateway
import com.aicodescreening.infrastructure.ai.GigaChatAnalysisGateway
import com.aicodescreening.infrastructure.ai.gigaChatHttpClient
import com.aicodescreening.infrastructure.ai.PostgresAiBudget
import com.aicodescreening.infrastructure.github.GitHubAppOAuth
import com.aicodescreening.infrastructure.github.PostgresGitHubConnections
import java.net.URI
import java.util.Base64
import com.aicodescreening.infrastructure.analysis.PostgresAnalysisRepository
import com.aicodescreening.application.analysis.AnalysisJobRepository
import com.aicodescreening.infrastructure.analysis.PostgresAnalysisJobRepository

class DatabaseConnection(
    config: DatabaseConfig
) : AutoCloseable {
    private val pool = HikariDataSource(
        HikariConfig().apply {
            jdbcUrl = config.jdbcUrl
            username = config.user
            password = config.password
            maximumPoolSize = 5
            connectionTimeout = 10_000
            validationTimeout = 5_000
            poolName = "screening"
            addDataSourceProperty("tcpKeepAlive", "true")
        }
    )

    private val database by lazy {
        Database.connect(pool)
    }

    fun migrate() {
        Flyway.configure()
            .dataSource(pool)
            .locations("classpath:db/migration")
            .load()
            .migrate()
    }

    fun sessionRepository(): SessionRepository {
        return PostgresSessionRepository(database)
    }

    fun activeSessionRepository(): ActiveSessionRepository {
        return PostgresSessionRepository(database)
    }

    fun accounts(tokens: SessionTokens): AccountService = AccountService(PostgresAccounts(database), Pbkdf2Passwords(), tokens)
    fun accountHistory(): AccountHistory = PostgresAccountHistory(pool)

    fun accountGigaChat(environment: Map<String, String> = System.getenv()): AccountGigaChat? {
        val configured = environment["ACCOUNT_SECRET_KEY"]?.takeIf { it.isNotBlank() } ?: return null
        val encryption = Base64.getDecoder().decode(configured)
        require(encryption.size == 32) { "ACCOUNT_SECRET_KEY должен содержать 32 байта в Base64." }
        return PostgresAccountGigaChat(
            pool, encryption, gigaChatHttpClient(environment["GIGACHAT_CA_CERT"]),
            environment["GIGACHAT_MODEL"]?.trim()?.takeIf { it.isNotEmpty() } ?: "GigaChat-2-Pro"
        )
    }

    fun analysisRepository(): AnalysisRepository {
        return PostgresAnalysisRepository(database)
    }

    fun analysisJobRepository(): AnalysisJobRepository {
        return PostgresAnalysisJobRepository(database)
    }

    fun aiAnalysisGateway(environment: Map<String, String> = System.getenv()): AiAnalysisGateway? {
        val gigaChatKey = environment["GIGACHAT_AUTH_KEY"]?.trim()?.takeIf { it.isNotEmpty() }
        if (gigaChatKey != null) {
            val scope = environment["GIGACHAT_SCOPE"] ?: "GIGACHAT_API_PERS"
            require(scope in setOf("GIGACHAT_API_PERS", "GIGACHAT_API_B2B", "GIGACHAT_API_CORP")) {
                "Некорректный GIGACHAT_SCOPE."
            }
            val limit = environment["AI_DAILY_TOKEN_BUDGET"]?.toLongOrNull() ?: 120_000L
            require(limit > 0) { "AI_DAILY_TOKEN_BUDGET должен быть больше нуля." }
            return GigaChatAnalysisGateway(
                gigaChatKey,
                scope,
                environment["GIGACHAT_MODEL"]?.trim()?.takeIf { it.isNotEmpty() } ?: "GigaChat-2-Pro",
                PostgresAiBudget(pool, limit)::reserve,
                gigaChatHttpClient(environment["GIGACHAT_CA_CERT"])
            )
        }
        val key = environment["OPENAI_API_KEY"]?.takeIf { it.isNotBlank() } ?: return null
        val model = environment["OPENAI_MODEL"]?.takeIf { it.isNotBlank() } ?: return null
        val budget = environment["AI_DAILY_TOKEN_BUDGET"]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return OpenAiAnalysisGateway(key, model, PostgresAiBudget(pool, budget))
    }

    fun githubConnections(environment: Map<String, String> = System.getenv()): GitHubConnections? {
        val clientId = environment["GITHUB_APP_CLIENT_ID"]?.takeIf { it.isNotBlank() } ?: return null
        val secret = environment["GITHUB_APP_CLIENT_SECRET"]?.takeIf { it.isNotBlank() } ?: return null
        val callback = environment["GITHUB_APP_CALLBACK_URL"]?.takeIf { it.isNotBlank() } ?: return null
        val encodedKey = environment["GITHUB_TOKEN_KEY"]?.takeIf { it.isNotBlank() } ?: return null
        val callbackUri = URI.create(callback)
        val secure = callbackUri.scheme == "https" ||
            callbackUri.scheme == "http" && callbackUri.host in setOf("localhost", "127.0.0.1")
        require(secure && callbackUri.host != null && callbackUri.path == "/v1/github/callback" &&
            callbackUri.userInfo == null && callbackUri.rawQuery == null && callbackUri.rawFragment == null
        ) { "Некорректный GITHUB_APP_CALLBACK_URL" }
        val key = Base64.getDecoder().decode(encodedKey)
        require(key.size == 32) { "GITHUB_TOKEN_KEY должен содержать 32 байта в Base64" }
        return PostgresGitHubConnections(database, GitHubAppOAuth(clientId, secret, callback), key)
    }

    override fun close() {
        pool.close()
    }

}
