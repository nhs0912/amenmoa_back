package com.moa.amenmoa.api.domain.feed

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.springframework.jdbc.core.JdbcTemplate

class TopicPhotosTests {
    @Test
    fun invalidOrderIsRejectedBeforeDatabaseAccess() {
        val jdbc = JdbcTemplate()
        val id = UUID.randomUUID()
        assertFailsWith<FeedFailure> { jdbc.attachPhotos(1, 2, listOf(id, id)) }
        assertFailsWith<FeedFailure> { jdbc.attachPhotos(1, 2, List(11) { UUID.randomUUID() }) }
    }

    @Test
    fun validateImageDimensionsBeforeDecoding() {
        val png = ByteArrayOutputStream().also {
            ImageIO.write(BufferedImage(32, 16, BufferedImage.TYPE_INT_RGB), "png", it)
        }.toByteArray()
        assertEquals(32, decodePhoto(png, 32).width)
        assertFailsWith<FeedFailure> { decodePhoto(png, 31) }
        assertFailsWith<FeedFailure> { decodePhoto(byteArrayOf(1, 2), 2048) }
    }
}
