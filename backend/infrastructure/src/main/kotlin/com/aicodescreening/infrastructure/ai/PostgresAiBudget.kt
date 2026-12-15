package com.aicodescreening.infrastructure.ai

import javax.sql.DataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class PostgresAiBudget(private val pool: DataSource, private val dailyLimit: Long) {
    suspend fun reserve(tokens: Long): Boolean {
        if (tokens > dailyLimit) return false
        return withContext(Dispatchers.IO) {
            pool.connection.use { connection ->
                connection.prepareStatement(
                    """
                    INSERT INTO ai_daily_budget (budget_day, reserved_tokens)
                    VALUES ((CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date, ?)
                    ON CONFLICT (budget_day) DO UPDATE
                    SET reserved_tokens = ai_daily_budget.reserved_tokens + EXCLUDED.reserved_tokens
                    WHERE ai_daily_budget.reserved_tokens <= ?
                    """.trimIndent()
                ).use { statement ->
                    statement.setLong(1, tokens)
                    statement.setLong(2, dailyLimit - tokens)
                    statement.executeUpdate() == 1
                }
            }
        }
    }
}
