package com.moa.amenmoa.api.domain.feed

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.UUID
import javax.imageio.ImageIO
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service

internal data class AvatarUpload(val png: String)

@Service
internal class PrayerAvatars(private val jdbc: JdbcTemplate) {
    fun read(account: Long, version: String): ByteArray = jdbc.query(
        "SELECT avatar_png FROM visible_accounts WHERE id = ? AND avatar_version = ?",
        { row, _ -> row.getBytes(1) }, account, version,
    ).firstOrNull() ?: throw FeedFailure(HttpStatus.NOT_FOUND, "프로필 사진을 찾지 못했어요.")

    fun update(account: Long, upload: AvatarUpload) {
        if (upload.png.length > maxEncodedSize) invalid()
        val image = try {
            val bytes = Base64.getDecoder().decode(upload.png)
            if (bytes.size > maxBytes) invalid()
            ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { stream ->
                val readers = ImageIO.getImageReaders(stream)
                if (!readers.hasNext()) invalid()
                val reader = readers.next()
                try {
                    if (!reader.formatName.equals("PNG", ignoreCase = true)) invalid()
                    reader.setInput(stream, true, true)
                    if (reader.getWidth(0) !in 1..maxSide || reader.getHeight(0) !in 1..maxSide) invalid()
                    reader.read(0)
                } finally {
                    reader.dispose()
                }
            }
        } catch (_: IllegalArgumentException) {
            invalid()
        } catch (_: IOException) {
            invalid()
        }
        val output = ByteArrayOutputStream()
        ImageIO.write(image, "PNG", output)
        jdbc.update("UPDATE accounts SET avatar_version = ?, avatar_png = ? WHERE id = ?",
            UUID.randomUUID().toString(), output.toByteArray(), account)
    }

    fun remove(account: Long) {
        jdbc.update("UPDATE accounts SET avatar_version = NULL, avatar_png = NULL WHERE id = ?", account)
    }

    private fun invalid(): Nothing = throw FeedFailure(HttpStatus.BAD_REQUEST, "프로필 사진을 읽지 못했어요.")

    private companion object {
        const val maxSide = 192
        const val maxBytes = 192 * 1024
        const val maxEncodedSize = maxBytes * 4 / 3
    }
}
