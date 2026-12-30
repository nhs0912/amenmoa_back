package com.moa.amenmoa.api.domain.feed

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.UUID
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import javax.imageio.ImageIO
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service

internal data class AvatarUpload(val png: String)

@Service
internal class PrayerAvatars(
    private val jdbc: JdbcTemplate,
    private val objects: AvatarObjects?,
    @Value("\${media.migrate:false}") private val migrate: Boolean,
) {
    fun read(account: Long, version: String, size: AvatarSize): ByteArray {
        val legacy = jdbc.query(
            "SELECT avatar_png FROM visible_accounts WHERE id = ? AND avatar_version = ?",
            { row, _ -> row.getBytes(1) ?: byteArrayOf() }, account, version,
        ).firstOrNull() ?: throw FeedFailure(HttpStatus.NOT_FOUND, "프로필 사진을 찾지 못했어요.")
        if (legacy.isNotEmpty()) return legacy
        return (objects ?: unavailable()).read(version, size)
    }

    fun update(account: Long, upload: AvatarUpload) {
        if (upload.png.length > maxEncodedSize) invalid()
        val bytes = try { Base64.getDecoder().decode(upload.png) } catch (_: IllegalArgumentException) { invalid() }
        if (bytes.size > maxBytes) invalid()
        save(account, bytes)
    }

    @Synchronized
    fun upload(account: Long, input: java.io.InputStream) {
        if (objects == null) unavailable()
        val limit = 18 * 1024 * 1024
        val bytes = input.readNBytes(limit + 1)
        if (bytes.size > limit) invalid()
        save(account, bytes)
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 120000)
    fun migrateOne() {
        if (!migrate || objects == null) return
        val row = jdbc.query(
            """SELECT id,avatar_version,avatar_png FROM accounts WHERE avatar_png IS NOT NULL
               AND avatar_version IS NOT NULL AND withdrawal_requested_at IS NULL ORDER BY id LIMIT 1""",
            { r, _ -> Triple(r.getLong(1), r.getString(2), r.getBytes(3)) },
        ).firstOrNull() ?: return
        save(row.first, row.third, row.second)
    }

    @Synchronized
    private fun save(account: Long, bytes: ByteArray, previous: String? = null) {
        val maxSide = if (objects == null) 192 else AvatarSize.FULL.side
        val image = decodePhoto(bytes, maxSide)
        if (objects != null) return objects.save(account, image, previous)
        val output = ByteArrayOutputStream()
        ImageIO.write(image, "PNG", output)
        jdbc.update("UPDATE accounts SET avatar_version = ?, avatar_png = ? WHERE id = ?",
            UUID.randomUUID().toString(), output.toByteArray(), account)
    }

    fun remove(account: Long) {
        jdbc.update("UPDATE accounts SET avatar_version = NULL, avatar_png = NULL WHERE id = ?", account)
    }

    private fun unavailable(): Nothing = throw FeedFailure(HttpStatus.SERVICE_UNAVAILABLE, "사진 저장소를 사용할 수 없어요.")

    private fun invalid(): Nothing = throw FeedFailure(HttpStatus.BAD_REQUEST, "프로필 사진을 읽지 못했어요.")

    private companion object {

        const val maxBytes = 192 * 1024
        const val maxEncodedSize = maxBytes * 4 / 3
    }
}

internal fun decodePhoto(bytes: ByteArray, maxSide: Int): java.awt.image.BufferedImage {
    fun invalid(): Nothing = throw FeedFailure(HttpStatus.BAD_REQUEST, "사진을 읽지 못했어요.")
    return try {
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
}
