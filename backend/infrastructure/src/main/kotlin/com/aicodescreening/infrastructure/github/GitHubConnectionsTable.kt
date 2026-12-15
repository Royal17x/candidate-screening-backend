package com.aicodescreening.infrastructure.github

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object GitHubConnectionsTable : Table("github_connections") {
    val id = javaUUID("id")
    val ownerSessionId = javaUUID("owner_session_id")
    val status = text("status")
    val stateHash = varchar("state_hash", 64).nullable()
    val tokenCipher = binary("token_cipher").nullable()
    val expiresAt = timestampWithTimeZone("expires_at")
}
