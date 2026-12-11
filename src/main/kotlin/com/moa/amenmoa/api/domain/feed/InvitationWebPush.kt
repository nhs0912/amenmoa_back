package com.moa.amenmoa.api.domain.feed

import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import java.math.BigInteger
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.util.Base64
import java.util.HexFormat

internal data class PushRegistration(val endpoint: String)
internal data class PushKeyResponse(val publicKey: String)

@Service
internal class InvitationWebPush(private val jdbc: JdbcTemplate, private val json: JsonMapper) {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(4))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    fun publicKey(): String = keys.first

    fun subscribe(account: Long, endpoint: String) {
        requireEndpoint(endpoint)
        jdbc.update(
            """
            INSERT INTO web_push_subscriptions (endpoint_hash, endpoint, account_id, delivered_through, retry_after)
            VALUES (?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)) AS subscription
            ON DUPLICATE KEY UPDATE delivered_through = IF(account_id = subscription.account_id, delivered_through,
                subscription.delivered_through), account_id = subscription.account_id
            """.trimIndent(),
            digest(endpoint), endpoint, account,
        )
    }

    fun unsubscribe(account: Long, endpoint: String) {
        requireEndpoint(endpoint)
        jdbc.update("DELETE FROM web_push_subscriptions WHERE endpoint_hash = ? AND account_id = ?", digest(endpoint), account)
    }

    @Scheduled(fixedDelay = 30_000)
    fun sendInvitations() {
        val rows = jdbc.query(
            """
            SELECT s.endpoint_hash, s.endpoint, s.account_id, MAX(i.created_at) AS latest
            FROM web_push_subscriptions s
            JOIN accounts a ON a.id = s.account_id AND a.withdrawal_requested_at IS NULL
            JOIN prayer_group_invitations i ON i.account_id = s.account_id AND i.decision IS NULL
                 AND i.created_at > s.delivered_through
            WHERE s.retry_after <= UTC_TIMESTAMP(6)
            GROUP BY s.endpoint_hash, s.endpoint, s.account_id
            ORDER BY MIN(s.retry_after) LIMIT 25
            """.trimIndent(),
        ) { row, _ ->
            Pending(row.getString("endpoint_hash"), row.getString("endpoint"), row.getLong("account_id"),
                row.getObject("latest", LocalDateTime::class.java))
        }
        for (pending in rows) {
            // Reserve before making the network call so rolling replicas don't both deliver.
            if (jdbc.update(
                    """
                    UPDATE web_push_subscriptions SET retry_after = UTC_TIMESTAMP(6) + INTERVAL 5 MINUTE
                    WHERE endpoint_hash = ? AND account_id = ? AND retry_after <= UTC_TIMESTAMP(6) AND delivered_through < ?
                    """.trimIndent(), pending.hash, pending.account, pending.latest,
                ) != 1
            ) continue
            val status = runCatching { deliver(requireEndpoint(pending.endpoint)) }.getOrNull()
            when (status ?: 0) {
                404, 410 -> unsubscribe(pending.account, pending.endpoint)
                in 200..299 -> jdbc.update(
                    "UPDATE web_push_subscriptions SET delivered_through = ? WHERE endpoint_hash = ? AND account_id = ?",
                    pending.latest, pending.hash, pending.account,
                )
            }
        }
    }

    private fun deliver(url: URI): Int {
        val audience = "https://${url.host}"
        val (public, secret) = keys
        val header = encoder.encodeToString("""{"typ":"JWT","alg":"ES256"}""".toByteArray())
        val claims = encoder.encodeToString(json.writeValueAsBytes(mapOf(
            "aud" to audience,
            "exp" to Instant.now().plusSeconds(3600).epochSecond,
            "sub" to "https://www.amenmoa.com/",
        )))
        val signed = "$header.$claims"
        val signature = Signature.getInstance("SHA256withECDSAinP1363Format")
        signature.initSign(KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getUrlDecoder().decode(secret))))
        signature.update(signed.toByteArray(Charsets.US_ASCII))
        val token = "$signed.${encoder.encodeToString(signature.sign())}"
        val request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(5))
            .header("TTL", "3600")
            .header("Authorization", "vapid t=$token, k=$public")
            .POST(HttpRequest.BodyPublishers.noBody()).build()
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()
    }

    private val keys: Pair<String, String> by lazy {
        fun load() = jdbc.query("SELECT public_key, private_key FROM web_push_key WHERE id = 1") { row, _ ->
            row.getString(1) to row.getString(2)
        }.firstOrNull()
        load() ?: run {
            val generator = KeyPairGenerator.getInstance("EC")
            generator.initialize(ECGenParameterSpec("secp256r1"))
            val key = generator.generateKeyPair()
            val point = (key.public as ECPublicKey).w
            val public = encoder.encodeToString(byteArrayOf(4) + coordinate(point.affineX) + coordinate(point.affineY))
            jdbc.update("INSERT IGNORE INTO web_push_key (id, public_key, private_key) VALUES (1, ?, ?)",
                public, encoder.encodeToString(key.private.encoded))
            checkNotNull(load())
        }
    }

    private fun coordinate(value: BigInteger): ByteArray {
        val bytes = value.toByteArray()
        val size = minOf(bytes.size, 32)
        return ByteArray(32).also { bytes.copyInto(it, 32 - size, bytes.size - size) }
    }

    private fun digest(endpoint: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(endpoint.toByteArray()))

    private fun requireEndpoint(endpoint: String): URI {
        val url = runCatching { URI(endpoint) }.getOrNull()
        val host = url?.host?.lowercase()
        if (endpoint.length > 2048 || url == null || url.scheme != "https" || url.userInfo != null ||
            url.port !in setOf(-1, 443) || url.fragment != null || host == null ||
            !(host == "fcm.googleapis.com" || host == "updates.push.services.mozilla.com" ||
                host.endsWith(".push.apple.com") || host.endsWith(".notify.windows.com"))
        ) throw FeedFailure(HttpStatus.BAD_REQUEST, "이 브라우저의 알림 구독 주소는 지원하지 않아요.")
        return url
    }

    private data class Pending(val hash: String, val endpoint: String, val account: Long, val latest: LocalDateTime)
}
