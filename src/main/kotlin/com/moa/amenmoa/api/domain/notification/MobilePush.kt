package com.moa.amenmoa.api.domain.notification

import com.google.auth.oauth2.ServiceAccountCredentials
import com.moa.amenmoa.api.domain.feed.FeedFailure
import com.moa.amenmoa.api.domain.feed.PRAYER_FEED_PATH
import com.moa.amenmoa.api.domain.feed.PrayerCommunity
import com.moa.amenmoa.api.domain.feed.PrayerFeedAccountResolver
import com.moa.amenmoa.api.domain.feed.sessionKey
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.*
import tools.jackson.databind.json.JsonMapper

internal class DeviceToken(val deviceId: String, val token: String, val platform: String? = null) {
    fun validate() {
        if (!deviceId.matches(Regex("[A-Za-z0-9._:-]{1,128}")) || !token.matches(Regex("[!-~]{1,2048}"))) {
            throw FeedFailure(HttpStatus.BAD_REQUEST, "기기 정보를 확인해 주세요.")
        }
    }
}

@RestController
@RequestMapping("$PRAYER_FEED_PATH/notifications/device-token")
internal class MobilePushController(private val accounts: PrayerFeedAccountResolver, private val jdbc: JdbcTemplate) {
    @PutMapping
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun register(@AuthenticationPrincipal jwt: Jwt, @RequestBody device: DeviceToken) {
        device.validate()
        if (device.platform !in setOf("IOS", "ANDROID")) {
            throw FeedFailure(HttpStatus.BAD_REQUEST, "기기 정보를 확인해 주세요.")
        }
        val account = accounts.resolve(jwt)
        // Rotation/account changes cascade-delete pending deliveries for the previous binding.
        jdbc.update(
            """DELETE FROM mobile_push_tokens WHERE (account_id=? AND device_id=? AND token<>?)
               OR (token=? AND (account_id<>? OR device_id<>?))""",
            account, device.deviceId, device.token, device.token, account, device.deviceId,
        )
        jdbc.update(
            """INSERT INTO mobile_push_tokens (account_id, device_id, platform, token, session_id)
               VALUES (?, ?, ?, ?, ?) AS fresh
               ON DUPLICATE KEY UPDATE platform=fresh.platform, session_id=fresh.session_id, updated_at=UTC_TIMESTAMP(6)""",
            account, device.deviceId, device.platform, device.token, jwt.sessionKey(),
        )
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unregister(@AuthenticationPrincipal jwt: Jwt, @RequestBody device: DeviceToken) {
        device.validate()
        jdbc.update("DELETE FROM mobile_push_tokens WHERE account_id=? AND device_id=? AND token=?",
            accounts.resolve(jwt), device.deviceId, device.token)
    }
}

internal interface PushNotificationSender {
    fun sendNotifications()
}

@Service
internal class PushDispatch(private val channels: List<PushNotificationSender>) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelay = 15_000)
    fun dispatch() {
        for (channel in channels) {
            try {
                channel.sendNotifications()
            } catch (failure: Exception) {
                // Exception messages may contain a subscription URL or token.
                log.warn("Push channel {} failed ({})", channel.javaClass.simpleName, failure.javaClass.simpleName)
            }
        }
    }
}

@Service
internal class FcmNotificationSender(
    private val jdbc: JdbcTemplate,
    private val json: JsonMapper,
    @Value("\${FCM_PROJECT_ID:}") private val project: String,
    @Value("\${GOOGLE_APPLICATION_CREDENTIALS:}") private val credentialsFile: String,
) : PushNotificationSender {
    private val log = LoggerFactory.getLogger(javaClass)
    private val configured = project.matches(Regex("[a-z0-9-]{1,63}")) && credentialsFile.isNotBlank()
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build()
    private val credentials by lazy {
        Files.newInputStream(Path.of(credentialsFile)).use { ServiceAccountCredentials.fromStream(it) }
            .createScoped(listOf("https://www.googleapis.com/auth/firebase.messaging"))
    }

    init {
        if (!configured) log.info("FCM is disabled. No mobile push will be sent.")
    }

    override fun sendNotifications() {
        jdbc.update("DELETE FROM mobile_push_deliveries WHERE expires_at <= UTC_TIMESTAMP(6) LIMIT 500")
        if (!configured) return
        val rows = jdbc.query(
            """
            SELECT d.notification_id, s.id, s.token FROM mobile_push_deliveries d
            JOIN prayer_notifications n ON n.id=d.notification_id AND n.read_at IS NULL
            JOIN mobile_push_tokens s ON s.id=d.token_id AND s.account_id=n.account_id
            JOIN visible_accounts a ON a.id=s.account_id AND a.withdrawal_requested_at IS NULL
            LEFT JOIN prayer_notification_preferences p ON p.account_id=s.account_id
            ${PrayerNotifications.visibleTargets}
            WHERE d.retry_after <= UTC_TIMESTAMP(6) AND d.expires_at > UTC_TIMESTAMP(6)
              AND (${PrayerNotifications.pushEnabled}) AND (${PrayerNotifications.visible})
              AND (n.kind <> 'ROOM_INVITE' OR ${PrayerCommunity.roomOpen})
            ORDER BY d.retry_after, d.notification_id LIMIT 25
            """.trimIndent(),
            { row, _ -> Triple(row.getLong(1), row.getLong(2), row.getString(3)) },
        )
        if (rows.isEmpty()) return
        credentials.refreshIfExpired()
        for ((notification, id, token) in rows) {
            if (jdbc.update(
                    """UPDATE mobile_push_deliveries SET retry_after=UTC_TIMESTAMP(6) + INTERVAL 2 MINUTE
                       WHERE notification_id=? AND token_id=? AND retry_after<=UTC_TIMESTAMP(6)""",
                    notification, id,
                ) != 1) continue
            // FCM delivers iOS messages through APNs. Never include prayer content on lock screens.
            val body = json.writeValueAsString(mapOf("message" to mapOf(
                "token" to token,
                "notification" to mapOf("title" to "아멘모아", "body" to "새 알림이 도착했어요."),
                "data" to mapOf("notificationId" to notification.toString()),
            )))
            val request = HttpRequest.newBuilder(URI.create("https://fcm.googleapis.com/v1/projects/$project/messages:send"))
                .timeout(Duration.ofSeconds(6))
                .header("Authorization", "Bearer ${credentials.accessToken.tokenValue}")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() in 200..299) {
                jdbc.update("DELETE FROM mobile_push_deliveries WHERE notification_id=? AND token_id=?", notification, id)
            } else if (response.statusCode() == 404 &&
                json.readTree(response.body()).path("error").path("details").any { it.path("errorCode").asText() == "UNREGISTERED" }) {
                jdbc.update("DELETE FROM mobile_push_tokens WHERE id=? AND token=?", id, token)
            } else {
                log.warn("FCM returned HTTP {}", response.statusCode())
            }
        }
    }
}
