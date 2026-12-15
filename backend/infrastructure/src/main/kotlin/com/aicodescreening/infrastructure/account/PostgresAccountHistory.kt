package com.aicodescreening.infrastructure.account

import com.aicodescreening.application.account.AccountHistory
import java.util.UUID
import javax.sql.DataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class PostgresAccountHistory(private val pool: DataSource) : AccountHistory {
    override suspend fun list(accountId: UUID): List<String> = withContext(Dispatchers.IO) {
        pool.connection.use { connection ->
            connection.prepareStatement("SELECT summary FROM account_history WHERE account_id = ? ORDER BY updated_at DESC").use { sql ->
                sql.setObject(1, accountId)
                sql.executeQuery().use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } }
            }
        }
    }

    override suspend fun load(accountId: UUID, reportId: String): String? = withContext(Dispatchers.IO) {
        pool.connection.use { connection ->
            connection.prepareStatement("SELECT payload FROM account_history WHERE account_id = ? AND report_id = ?").use { sql ->
                sql.setObject(1, accountId)
                sql.setString(2, reportId)
                sql.executeQuery().use { rows -> if (rows.next()) rows.getString(1) else null }
            }
        }
    }

    override suspend fun save(accountId: UUID, reportId: String, summary: String, payload: String): Unit = withContext(Dispatchers.IO) {
        pool.connection.use { connection ->
            connection.autoCommit = false
            try {
                connection.prepareStatement("SELECT id FROM accounts WHERE id = ? FOR UPDATE").use { sql ->
                    sql.setObject(1, accountId)
                    sql.executeQuery().use { rows -> check(rows.next()) }
                }
                connection.prepareStatement(
                    """INSERT INTO account_history (account_id, report_id, summary, payload)
                       VALUES (?, ?, ?, ?)
                       ON CONFLICT (account_id, report_id) DO UPDATE SET
                           summary = EXCLUDED.summary, payload = EXCLUDED.payload, updated_at = clock_timestamp()"""
                ).use { sql ->
                    sql.setObject(1, accountId)
                    sql.setString(2, reportId)
                    sql.setString(3, summary)
                    sql.setString(4, payload)
                    sql.executeUpdate()
                }
                connection.prepareStatement(
                    """DELETE FROM account_history WHERE account_id = ? AND report_id IN
                       (SELECT report_id FROM account_history WHERE account_id = ?
                        ORDER BY updated_at DESC, report_id DESC OFFSET 50)"""
                ).use { sql ->
                    sql.setObject(1, accountId)
                    sql.setObject(2, accountId)
                    sql.executeUpdate()
                }
                connection.commit()
            } catch (error: Exception) {
                connection.rollback()
                throw error
            }
        }
    }

    override suspend fun delete(accountId: UUID, reportId: String): Unit = withContext(Dispatchers.IO) {
        pool.connection.use { connection ->
            connection.prepareStatement("DELETE FROM account_history WHERE account_id = ? AND report_id = ?").use { sql ->
                sql.setObject(1, accountId)
                sql.setString(2, reportId)
                sql.executeUpdate()
            }
        }
    }
}
