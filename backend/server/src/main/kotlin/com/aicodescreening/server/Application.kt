package com.aicodescreening.server

import com.aicodescreening.application.account.AccountService
import com.aicodescreening.application.account.AccountHistory
import com.aicodescreening.application.account.AccountGigaChat
import com.aicodescreening.server.account.accountGigaChatRoutes
import com.aicodescreening.server.account.accountHistoryRoutes
import com.aicodescreening.server.account.accountRateLimit
import com.aicodescreening.server.account.accountRoutes

import com.aicodescreening.application.analysis.AnalysisRepository
import com.aicodescreening.application.analysis.AiAnalysisException
import com.aicodescreening.application.analysis.GigaChatGateway
import com.aicodescreening.application.analysis.GitHubConnections
import com.aicodescreening.application.analysis.ReadAnalysisFile
import com.aicodescreening.application.analysis.RepositoryReportBuilder
import com.aicodescreening.application.session.AuthenticateSession
import com.aicodescreening.application.session.CreateSession
import com.aicodescreening.contracts.error.ApiError
import com.aicodescreening.contracts.analysis.GigaChatConnectionResponse
import com.aicodescreening.infrastructure.database.DatabaseConnection
import com.aicodescreening.infrastructure.database.loadDatabaseConfig
import com.aicodescreening.infrastructure.session.SecureSessionTokens
import com.aicodescreening.server.analysis.analysisRoutes
import com.aicodescreening.server.analysis.githubConnectionRoutes
import com.aicodescreening.server.session.configureSessionAuthentication
import com.aicodescreening.server.session.SESSION_AUTH
import com.aicodescreening.server.session.sessionRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.application.pluginOrNull
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import java.util.UUID
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import com.aicodescreening.application.analysis.AnalysisWorker
import com.aicodescreening.infrastructure.github.GitHubRepositoryClient
import com.aicodescreening.infrastructure.github.GitHubRepositorySources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

fun main() {
    val config = loadServerConfig()
    val databaseConfig = loadDatabaseConfig()

    DatabaseConnection(databaseConfig).use { database ->
        database.migrate()

        val tokens = SecureSessionTokens()
        val createSession = CreateSession(database.sessionRepository(), tokens)
        val authenticateSession = AuthenticateSession(database.activeSessionRepository(), tokens)
        val github = GitHubRepositoryClient()
        val connections = database.githubConnections()
        val sources = GitHubRepositorySources(github, connections)
        val analyses = database.analysisRepository()
        val ai = database.aiAnalysisGateway()
        val personalAi = database.accountGigaChat()
        val worker = AnalysisWorker(
            database.analysisJobRepository(), sources,
            RepositoryReportBuilder(github, ai) { sessionId -> personalAi?.gatewayForSession(sessionId) }
        )

        embeddedServer(Netty, host = config.host, port = config.port) {
            configureSessionAuthentication(authenticateSession)
            module(
                createSession = createSession,
                sessionRequestsPerHour = config.sessionRequestsPerHour,
                trustLocalProxy = config.trustLocalProxy,
                analysisRepository = analyses,
                readFile = ReadAnalysisFile(analyses, sources, github),
                githubConnections = connections,
                gigaChat = ai as? GigaChatGateway,
                accounts = database.accounts(tokens),
                accountHistory = database.accountHistory(),
                accountGigaChat = personalAi
            )
            launch {
                while (isActive) {
                    try {
                        analyses.purgeExpired()
                        connections?.purgeExpired()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        log.error("Ошибка очистки просроченных анализов: {}", error.javaClass.simpleName)
                    }
                    delay(60_000)
                }
            }
            repeat(2) {
                launch {
                    while (isActive) {
                        try {
                            if (!worker.processNext()) {
                                delay(1_000)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            log.error("Ошибка фоновой обработки анализа: {}", error.javaClass.simpleName)
                            delay(1_000)
                        }
                    }
                }
            }
        }.start(wait = true)
    }
}

fun Application.module(
    createSession: CreateSession? = null,
    sessionRequestsPerHour: Int = DEFAULT_SESSION_REQUESTS_PER_HOUR,
    analysisRepository: AnalysisRepository? = null,
    readFile: ReadAnalysisFile? = null,
    githubConnections: GitHubConnections? = null,
    gigaChat: GigaChatGateway? = null,
    accounts: AccountService? = null,
    accountHistory: AccountHistory? = null,
    accountGigaChat: AccountGigaChat? = null,
    trustLocalProxy: Boolean = false
) {
    log.info("Настройка маршрутов приложения")

    install(ContentNegotiation) {
        json()
    }

    val clientAddress: (ApplicationCall) -> String = { call ->
        rateLimitAddress(
            call.request.local.remoteAddress,
            call.request.headers.getAll("X-Real-IP")?.singleOrNull(),
            trustLocalProxy
        )
    }
    val sessionLimit = RateLimitName("session-creation")
    val gigaChatLimit = RateLimitName("gigachat-check")
    install(RateLimit) {
        register(sessionLimit) {
            rateLimiter(limit = sessionRequestsPerHour, refillPeriod = 1.hours)
            requestKey { clientAddress(it) }
        }
        register(gigaChatLimit) {
            rateLimiter(limit = 6, refillPeriod = 1.minutes)
            requestKey { clientAddress(it) }
        }
        register(accountRateLimit) {
            rateLimiter(limit = 12, refillPeriod = 5.minutes)
            requestKey { clientAddress(it) }
        }
    }

    install(StatusPages) {
        exception<Exception> { call, error ->
            if (error is CancellationException) throw error
            val requestId = UUID.randomUUID().toString()
            call.application.log.error("Ошибка HTTP-запроса {}: {}", requestId, error.javaClass.simpleName)
            call.respond(
                HttpStatusCode.InternalServerError,
                ApiError("INTERNAL_ERROR", "Не удалось обработать запрос.", true, requestId, emptyList())
            )
        }

        status(HttpStatusCode.Unauthorized) { call, status ->
            call.respond(
                status,
                ApiError(
                    code = "INVALID_SESSION",
                    message = "Сессия недействительна или истекла.",
                    retryable = false,
                    requestId = UUID.randomUUID().toString(),
                    fieldErrors = emptyList()
                )
            )
        }

        status(HttpStatusCode.TooManyRequests) { call, status ->
            if (call.request.path() in setOf(
                    "/v1/sessions", "/v1/ai/gigachat/check", "/v1/accounts",
                    "/v1/accounts/login", "/v1/accounts/recover", "/v1/account/password",
                    "/v1/account/gigachat", "/v1/account/gigachat/balance", "/v1/account"
                )
            ) {
                call.respond(
                    status,
                    ApiError(
                        code = "RATE_LIMIT_EXCEEDED",
                        message = "Слишком много запросов. Попробуйте позже.",
                        retryable = true,
                        requestId = UUID.randomUUID().toString(),
                        fieldErrors = emptyList()
                    )
                )
            }
        }
    }

    routing {
        get("/health") {
            call.respondText("OK")
        }

        if (createSession != null) {
            rateLimit(sessionLimit) {
                sessionRoutes(createSession)
            }
        }

        if (analysisRepository != null) {
            analysisRoutes(analysisRepository, readFile)
        }
        if (pluginOrNull(Authentication) != null) {
            accounts?.let(::accountRoutes)
            if (accounts != null && accountHistory != null) accountHistoryRoutes(accounts, accountHistory)
            if (accounts != null) accountGigaChatRoutes(accounts, accountGigaChat)
            githubConnectionRoutes(githubConnections)
            authenticate(SESSION_AUTH) {
                rateLimit(gigaChatLimit) {
                    post("/v1/ai/gigachat/check") {
                        val principal = call.principal<UserIdPrincipal>()
                        val personal = principal?.let { accountGigaChat?.gatewayForSession(UUID.fromString(it.name)) }
                        val gateway = personal ?: gigaChat
                        val status = if (gateway == null) {
                            "NOT_CONFIGURED"
                        } else {
                            try {
                                gateway.checkConnection()
                                "READY"
                            } catch (error: AiAnalysisException) {
                                error.code
                            }
                        }
                        call.respond(GigaChatConnectionResponse(status))
                    }
                }
            }
        }
    }
}
