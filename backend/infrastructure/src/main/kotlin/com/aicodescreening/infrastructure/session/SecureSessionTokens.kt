package com.aicodescreening.infrastructure.session

import com.aicodescreening.application.session.SessionTokens
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.HexFormat

class SecureSessionTokens : SessionTokens {
    private val random = SecureRandom()

    override fun generate(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)

        return Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(bytes)
    }

    override fun hash(token: String): String {
        val bytes = token.toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(bytes)

        return HexFormat.of().formatHex(digest)
    }
}