package com.moa.amenmoa.api.domain.notification

import com.moa.amenmoa.api.domain.feed.FeedFailure
import com.moa.amenmoa.api.domain.feed.PrayerCommunity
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
import java.util.Base64
import java.util.HexFormat
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper

internal data class PushRegistration(val endpoint: String, val p256dh: String? = null, val auth: String? = null)
internal data class PushKeyResponse(val publicKey: String)
internal data class PushSubscriptionStatus(val registered: Boolean, val previewReady: Boolean)

@Service
internal class NotificationWebPush(private val jdbc: JdbcTemplate, private val json: JsonMapper) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(4))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    fun publicKey(): String = keys.first

    fun subscribe(account: Long, registration: PushRegistration, session: String? = null) {
        requireEndpoint(registration.endpoint)
        validateKeys(registration)
        jdbc.update(
            """
            INSERT INTO web_push_subscriptions
                (endpoint_hash, endpoint, account_id, delivered_through, retry_after, p256dh, auth_secret, session_id)
            VALUES (?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), ?, ?, ?) AS subscription
            ON DUPLICATE KEY UPDATE
                p256dh = IF(web_push_subscriptions.account_id = subscription.account_id,
                    COALESCE(subscription.p256dh, web_push_subscriptions.p256dh), subscription.p256dh),
                auth_secret = IF(web_push_subscriptions.account_id = subscription.account_id,
                    COALESCE(subscription.auth_secret, web_push_subscriptions.auth_secret), subscription.auth_secret),
                account_id = subscription.account_id, session_id = subscription.session_id
            """.trimIndent(),
            digest(registration.endpoint), registration.endpoint, account, registration.p256dh, registration.auth, session,
        )
    }

    fun updateKeys(account: Long, registration: PushRegistration, session: String? = null) {
        requireEndpoint(registration.endpoint)
        validateKeys(registration)
        if (registration.p256dh == null) return
        jdbc.update(
            "UPDATE web_push_subscriptions SET p256dh = ?, auth_secret = ?, session_id = ? WHERE endpoint_hash = ? AND account_id = ?",
            registration.p256dh, registration.auth, session, digest(registration.endpoint), account,
        )
    }

    private fun validateKeys(registration: PushRegistration) {
        val (p256dh, auth) = registration.p256dh to registration.auth
        if (p256dh == null && auth == null) return
        if (p256dh == null || auth == null || p256dh.length > 88 || auth.length > 24 ||
            runCatching { WebPushEncryption.validate(p256dh, auth) }.isFailure
        ) throw FeedFailure(HttpStatus.BAD_REQUEST, "알림 암호화 키를 확인할 수 없어요.")
    }

    fun subscriptionStatus(account: Long, endpoint: String): PushSubscriptionStatus {
        requireEndpoint(endpoint)
        return jdbc.query(
            """
            SELECT p256dh IS NOT NULL AND auth_secret IS NOT NULL AS preview_ready
            FROM web_push_subscriptions WHERE endpoint_hash = ? AND account_id = ?
            """.trimIndent(),
            { row, _ -> PushSubscriptionStatus(true, row.getBoolean("preview_ready")) },
            digest(endpoint), account,
        ).firstOrNull() ?: PushSubscriptionStatus(false, false)
    }

    fun unsubscribe(account: Long, endpoint: String) {
        requireEndpoint(endpoint)
        jdbc.update("DELETE FROM web_push_subscriptions WHERE endpoint_hash = ? AND account_id = ?", digest(endpoint), account)
    }

    @Scheduled(fixedDelay = 15_000)
    fun sendNotifications() {
        jdbc.update("DELETE FROM prayer_notification_deliveries WHERE expires_at <= UTC_TIMESTAMP(6) LIMIT 500")
        val rows = jdbc.query(
            """
            SELECT d.notification_id, s.endpoint_hash, s.endpoint, s.account_id
            FROM prayer_notification_deliveries d
            JOIN prayer_notifications n ON n.id = d.notification_id AND n.read_at IS NULL
            JOIN web_push_subscriptions s ON s.endpoint_hash = d.endpoint_hash AND s.account_id = n.account_id
            JOIN visible_accounts a ON a.id = s.account_id AND a.withdrawal_requested_at IS NULL
            LEFT JOIN prayer_notification_preferences p ON p.account_id = s.account_id
            ${PrayerNotifications.visibleTargets}
            WHERE d.retry_after <= UTC_TIMESTAMP(6) AND d.expires_at > UTC_TIMESTAMP(6)
              AND (${PrayerNotifications.pushEnabled}) AND (${PrayerNotifications.visible})
          AND (n.kind <> 'ROOM_INVITE' OR ${PrayerCommunity.roomOpen})
            ORDER BY d.retry_after, d.notification_id LIMIT 25
            """.trimIndent(),
            { row, _ ->
                Pending(row.getLong("notification_id"), row.getString("endpoint_hash"),
                    row.getString("endpoint"), row.getLong("account_id"))
            },
        )
        for (pending in rows) {
            // Reserve the job before making the network call. The lease also backs off retries.
            if (jdbc.update(
                    """
                    UPDATE prayer_notification_deliveries SET retry_after = UTC_TIMESTAMP(6) + INTERVAL 5 MINUTE
                    WHERE notification_id = ? AND endpoint_hash = ? AND retry_after <= UTC_TIMESTAMP(6)
                    """.trimIndent(), pending.notification, pending.hash,
                ) != 1
            ) continue
            val status = try {
                val content = deliveryContent(pending)
                if (content == null) {
                    // A read, muted or withdrawn notification can be invalidated after claiming it.
                    discard(pending)
                    continue
                }
                deliver(requireEndpoint(pending.endpoint), content.encrypted)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            } catch (error: Exception) {
                logger.warn("Web Push transport failed: {}", error.javaClass.simpleName)
                continue
            }
            when (status) {
                404, 410 -> unsubscribe(pending.account, pending.endpoint)
                in 200..299 -> discard(pending)
                else -> logger.warn("Web Push provider returned HTTP {}", status)
            }
        }
    }

    private fun discard(pending: Pending) {
        jdbc.update(
            "DELETE FROM prayer_notification_deliveries WHERE notification_id = ? AND endpoint_hash = ?",
            pending.notification, pending.hash,
        )
    }

    internal data class DeliveryContent(val encrypted: ByteArray?)

    internal fun deliveryContent(pending: Pending): DeliveryContent? = jdbc.query(
        """
        SELECT n.id, n.kind, ${PrayerNotifications.previewMode} AS preview_mode, s.p256dh, s.auth_secret,
            COALESCE(CAST(goal_event.goal_minutes AS CHAR), CAST(finish_event.seconds AS CHAR), LEFT(c.body, 180)) AS snippet,
            COALESCE(${PrayerNotifications.actorLabel("timer_actor")}, ${PrayerNotifications.actorLabel("finish_actor")}, follower.nickname, heart_actor.nickname, room_inviter.nickname) AS actor,
            LEFT(COALESCE(g.name, t.title, r.title, CAST(dg.prayer_day AS CHAR), follower.nickname, goal_actor.nickname), 120) AS subject
        FROM prayer_notifications n
        JOIN web_push_subscriptions s ON s.endpoint_hash = ? AND s.account_id = n.account_id
        JOIN visible_accounts a ON a.id = n.account_id AND a.withdrawal_requested_at IS NULL
        LEFT JOIN prayer_notification_preferences p ON p.account_id = n.account_id
        LEFT JOIN prayer_topic_comments c ON c.id = n.comment_id AND (c.author_id IS NULL OR EXISTS (SELECT 1 FROM visible_accounts commenter WHERE commenter.id=c.author_id AND commenter.withdrawal_requested_at IS NULL))
        ${PrayerNotifications.visibleTargets}
        WHERE n.id = ? AND n.account_id = ? AND n.read_at IS NULL
          AND (${PrayerNotifications.pushEnabled}) AND (${PrayerNotifications.visible})
        """.trimIndent(),
        { row, _ ->
            val p256dh = row.getString("p256dh")
            val auth = row.getString("auth_secret")
            if (p256dh == null || auth == null) return@query DeliveryContent(null)
            val mode = PushPreviewMode.valueOf(row.getString("preview_mode"))
            val payload = mutableMapOf<String, String?>("id" to row.getString("id"), "mode" to mode.name)
            if (mode != PushPreviewMode.HIDDEN) payload["kind"] = row.getString("kind")
            if (mode == PushPreviewMode.FULL) {
                payload["subject"] = row.getString("subject")
                payload["snippet"] = row.getString("snippet")
                payload["actor"] = row.getString("actor")
            }
            DeliveryContent(WebPushEncryption.encrypt(json.writeValueAsBytes(payload), p256dh, auth))
        }, pending.hash, pending.notification, pending.account,
    ).firstOrNull()

    fun loginAlert(endpoint: String, key: String, secret: String, id: Long, mode: String, label: String) {
        val payload = mutableMapOf("kind" to "NEW_LOGIN", "deviceId" to id.toString(), "mode" to mode)
        if (mode == "FULL") payload["subject"] = label
        val status = deliver(requireEndpoint(endpoint), WebPushEncryption.encrypt(json.writeValueAsBytes(payload), key, secret))
        check(status in 200..299 || status == 404 || status == 410)
    }

    private fun deliver(url: URI, encrypted: ByteArray?): Int {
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
        if (encrypted != null) {
            request.header("Content-Encoding", "aes128gcm")
                .header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(encrypted))
        } else {
            request.POST(HttpRequest.BodyPublishers.noBody())
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode()
    }

    private val keys: Pair<String, String> by lazy {
        fun load() = jdbc.query("SELECT public_key, private_key FROM web_push_key WHERE id = 1") { row, _ ->
            row.getString(1) to row.getString(2)
        }.firstOrNull()
        load() ?: run {
            val generator = KeyPairGenerator.getInstance("EC")
            generator.initialize(ECGenParameterSpec("secp256r1"))
            val key = generator.generateKeyPair()
            val public = encoder.encodeToString(WebPushEncryption.pointBytes(key.public as ECPublicKey))
            jdbc.update("INSERT IGNORE INTO web_push_key (id, public_key, private_key) VALUES (1, ?, ?)",
                public, encoder.encodeToString(key.private.encoded))
            checkNotNull(load())
        }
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

    internal data class Pending(val notification: Long, val hash: String, val endpoint: String, val account: Long)
}
