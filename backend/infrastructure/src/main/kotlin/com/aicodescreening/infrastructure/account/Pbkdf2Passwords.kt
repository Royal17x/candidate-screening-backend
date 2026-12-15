package com.aicodescreening.infrastructure.account

import com.aicodescreening.application.account.PasswordHashes
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class Pbkdf2Passwords : PasswordHashes {
    private val random = SecureRandom()
    private val encoder = Base64.getEncoder()
    private val decoder = Base64.getDecoder()

    override suspend fun hash(password: String): String = withContext(Dispatchers.Default) {
        val salt = ByteArray(16).also(random::nextBytes)
        "${encoder.encodeToString(salt)}:${encoder.encodeToString(derive(password, salt))}"
    }

    override suspend fun verifies(password: String, hash: String?): Boolean = withContext(Dispatchers.Default) {
        val parts = hash?.split(':', limit = 2)
        val salt = parts?.get(0)?.let(decoder::decode) ?: ByteArray(16)
        val expected = parts?.get(1)?.let(decoder::decode) ?: ByteArray(32)
        MessageDigest.isEqual(derive(password, salt), expected) && hash != null
    }

    private fun derive(password: String, salt: ByteArray): ByteArray {
        val chars = password.toCharArray()
        val spec = PBEKeySpec(chars, salt, 600_000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }
}
