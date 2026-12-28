package com.moa.amenmoa.api.domain.notification

import com.moa.amenmoa.api.domain.feed.sessionKey
import com.moa.amenmoa.api.domain.feed.PRAYER_FEED_PATH
import com.moa.amenmoa.api.domain.feed.PrayerFeedAccountResolver
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping(PRAYER_FEED_PATH)
internal class PrayerFeedNotificationController(
    private val notifications: PrayerNotifications,
    private val mentions: PrayerMentions,
    private val webPush: NotificationWebPush,
    private val accounts: PrayerFeedAccountResolver,
) {
    @GetMapping("/notifications")
    fun notifications(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(required = false) before: Long?,
    ) = notifications.list(accounts.resolve(jwt), before)

    @GetMapping("/notifications/mention-digests/{id}")
    fun mentionDigest(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        mentions.digest(accounts.resolve(jwt), id)

    @GetMapping("/notifications/unread")
    fun unreadNotifications(@AuthenticationPrincipal jwt: Jwt) = notifications.count(accounts.resolve(jwt))

    @GetMapping("/notifications/{id}")
    fun notification(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        notifications.notification(accounts.resolve(jwt), id)

    @PutMapping("/notifications/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun readNotification(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        notifications.markRead(accounts.resolve(jwt), id)

    @PutMapping("/notifications/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun readAllNotifications(@AuthenticationPrincipal jwt: Jwt) = notifications.markAllRead(accounts.resolve(jwt))

    @GetMapping("/notifications/preferences")
    fun notificationPreferences(@AuthenticationPrincipal jwt: Jwt) = notifications.preferences(accounts.resolve(jwt))

    @PutMapping("/notifications/preferences")
    fun updateNotificationPreferences(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestBody preferences: NotificationPreferences,
    ) = notifications.savePreferences(accounts.resolve(jwt), preferences)

    @GetMapping("/notifications/push-key")
    fun pushKey(@AuthenticationPrincipal jwt: Jwt): PushKeyResponse {
        accounts.resolve(jwt)
        return PushKeyResponse(webPush.publicKey())
    }

    @PostMapping("/notifications/subscription/status")
    fun pushSubscriptionStatus(@AuthenticationPrincipal jwt: Jwt, @RequestBody registration: PushRegistration) =
        webPush.subscriptionStatus(accounts.resolve(jwt), registration.endpoint)

    @PutMapping("/notifications/subscription")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun subscribePush(@AuthenticationPrincipal jwt: Jwt, @RequestBody registration: PushRegistration) =
        webPush.subscribe(accounts.resolve(jwt), registration, jwt.sessionKey())

    @PutMapping("/notifications/subscription/keys")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun updatePushKeys(@AuthenticationPrincipal jwt: Jwt, @RequestBody registration: PushRegistration) =
        webPush.updateKeys(accounts.resolve(jwt), registration, jwt.sessionKey())

    @DeleteMapping("/notifications/subscription")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unsubscribePush(@AuthenticationPrincipal jwt: Jwt, @RequestBody registration: PushRegistration) =
        webPush.unsubscribe(accounts.resolve(jwt), registration.endpoint)
}
