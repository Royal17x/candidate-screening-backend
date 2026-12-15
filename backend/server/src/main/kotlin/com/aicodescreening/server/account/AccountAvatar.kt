package com.aicodescreening.server.account

import com.aicodescreening.application.account.AccountException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun readAvatarPhoto(encoded: String): ByteArray = withContext(Dispatchers.Default) {
    if (encoded.length !in 4..43_692) invalidAvatar()
    try {
        val bytes = Base64.getDecoder().decode(encoded)
        if (bytes.size > 32_768) invalidAvatar()
        MemoryCacheImageInputStream(ByteArrayInputStream(bytes)).use { input ->
            val readers = ImageIO.getImageReaders(input)
            if (!readers.hasNext()) invalidAvatar()
            val reader = readers.next()
            val image = try {
                if (!reader.formatName.equals("JPEG", ignoreCase = true)) invalidAvatar()
                reader.setInput(input, true, true)
                if (reader.getWidth(0) !in 1..256 || reader.getHeight(0) !in 1..256) invalidAvatar()
                reader.read(0)
            } finally {
                reader.dispose()
            }
            val output = ByteArrayOutputStream()
            MemoryCacheImageOutputStream(output).use { ImageIO.write(image, "jpeg", it) }
            output.toByteArray().takeIf { it.size in 1..32_768 } ?: invalidAvatar()
        }
    } catch (_: IllegalArgumentException) {
        invalidAvatar()
    } catch (_: IOException) {
        invalidAvatar()
    }
}

private fun invalidAvatar(): Nothing =
    throw AccountException("INVALID_AVATAR_PHOTO", "Не удалось обработать фото. Выберите другое изображение.")
