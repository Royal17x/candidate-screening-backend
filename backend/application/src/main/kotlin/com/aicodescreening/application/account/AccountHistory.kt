package com.aicodescreening.application.account

import java.util.UUID

interface AccountHistory {
    suspend fun list(accountId: UUID): List<String>
    suspend fun load(accountId: UUID, reportId: String): String?
    suspend fun save(accountId: UUID, reportId: String, summary: String, payload: String)
    suspend fun delete(accountId: UUID, reportId: String)
}
