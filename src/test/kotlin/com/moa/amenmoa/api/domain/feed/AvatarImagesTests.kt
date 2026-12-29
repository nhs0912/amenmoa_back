package com.moa.amenmoa.api.domain.feed

import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

class AvatarImagesTests {
    @Test
    fun storageClientInitializesWithoutCallingCloud() {
        AvatarObjects(org.springframework.jdbc.core.JdbcTemplate(), "testnamespace", "testbucket", "test", "test").close()
    }

    @Test
    fun variantsPreserveAspectAndDoNotEnlargeOldPhotos() {
        val original = BufferedImage(1024, 2048, BufferedImage.TYPE_INT_ARGB)
        for (size in AvatarSize.entries) {
            val image = ImageIO.read(avatarJpeg(original, size).inputStream())
            assertEquals(size.side, image.height)
            assertEquals(size.side / 2, image.width)
            assertEquals(-1, image.getRGB(0, 0))
        }
        val old = BufferedImage(192, 96, BufferedImage.TYPE_INT_RGB)
        assertEquals(192, ImageIO.read(avatarJpeg(old, AvatarSize.FULL).inputStream()).width)
    }
}
