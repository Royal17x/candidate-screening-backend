package com.aicodescreening.infrastructure.session

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object SessionsTable : Table("sessions") {
    val id = javaUUID("id")
    val tokenHash = varchar("token_hash", 64)
    val createdAt = timestampWithTimeZone("created_at")
    val lastActivityAt = timestampWithTimeZone("last_activity_at")
    val expiresAt = timestampWithTimeZone("expires_at")
    val accountId = javaUUID("account_id").nullable()
    val revoked = bool("revoked").default(false)

    override val primaryKey = PrimaryKey(id)
}
