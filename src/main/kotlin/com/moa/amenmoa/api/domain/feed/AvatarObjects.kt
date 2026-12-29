package com.moa.amenmoa.api.domain.feed

import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.URI
import java.time.Duration
import java.util.UUID
import javax.imageio.ImageIO
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client

internal enum class AvatarSize(val side: Int) { SMALL(160), PROFILE(512), FULL(2048) }

internal fun avatarJpeg(source: BufferedImage, size: AvatarSize): ByteArray {
    val ratio = minOf(1.0, size.side.toDouble() / maxOf(source.width, source.height))
    val result = BufferedImage(maxOf(1, (source.width * ratio).toInt()),
        maxOf(1, (source.height * ratio).toInt()), BufferedImage.TYPE_INT_RGB)
    val g = result.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.drawImage(source, 0, 0, result.width, result.height, Color.WHITE, null)
    } finally { g.dispose() }
    return ByteArrayOutputStream().also { check(ImageIO.write(result, "jpeg", it)) }.toByteArray()
}

@Component
@ConditionalOnProperty(name = ["media.enabled"], havingValue = "true")
internal class AvatarObjects(
    private val jdbc: JdbcTemplate,
    @Value("\${media.namespace}") namespace: String,
    @Value("\${media.bucket}") private val bucket: String,
    @Value("\${OCI_ACCESS_KEY}") access: String,
    @Value("\${OCI_SECRET_KEY}") secret: String,
) : AutoCloseable {
    private val client = S3Client.builder()
        .region(Region.of("ap-seoul-1"))
        .endpointOverride(URI.create("https://$namespace.compat.objectstorage.ap-seoul-1.oraclecloud.com"))
        .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(access, secret)))
        .httpClientBuilder(UrlConnectionHttpClient.builder())
        .forcePathStyle(true)
        .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
        .serviceConfiguration { it.chunkedEncodingEnabled(false) }
        .overrideConfiguration { it.apiCallTimeout(Duration.ofSeconds(12)) }
        .build()

    private fun key(version: String, size: AvatarSize) = "profiles/$version/${size.side}.jpg"

    fun read(version: String, size: AvatarSize): ByteArray =
        client.getObjectAsBytes { it.bucket(bucket).key(key(version, size)) }.asByteArray()

    fun save(account: Long, image: BufferedImage, previous: String? = null) {
        val version = UUID.randomUUID().toString()
        jdbc.update("INSERT INTO avatar_objects VALUES (?,UTC_TIMESTAMP(6))", version)
        for (size in AvatarSize.entries) {
            val bytes = avatarJpeg(image, size)
            client.putObject({ it.bucket(bucket).key(key(version, size)).contentType("image/jpeg") },
                RequestBody.fromBytes(bytes))
            check(read(version, size).contentEquals(bytes))
        }
        val sql = "UPDATE accounts SET avatar_version=?, avatar_png=NULL WHERE id=? AND withdrawal_requested_at IS NULL"
        if (previous == null) check(jdbc.update(sql, version, account) == 1)
        else jdbc.update("$sql AND avatar_version=? AND avatar_png IS NOT NULL", version, account, previous)
    }

    @Scheduled(fixedDelay = 300000, initialDelay = 60000)
    fun cleanup() {
        val stale = jdbc.queryForList(
            """SELECT version FROM avatar_objects o WHERE created_at < UTC_TIMESTAMP() - INTERVAL 1 HOUR
               AND NOT EXISTS (SELECT 1 FROM accounts a WHERE a.avatar_version=o.version)
               ORDER BY created_at LIMIT 10""", String::class.java)
        for (version in stale.filterNotNull()) {
            for (size in AvatarSize.entries) client.deleteObject { it.bucket(bucket).key(key(version, size)) }
            jdbc.update("DELETE FROM avatar_objects WHERE version=?", version)
        }
    }

    override fun close() = client.close()
}
