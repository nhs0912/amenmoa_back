package com.moa.amenmoa.api.domain.invite

import com.moa.amenmoa.api.domain.feed.PRAYER_FEED_PATH
import com.moa.amenmoa.api.domain.feed.PrayerFeedAccountResolver
import java.util.Locale
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.*
import org.springframework.web.util.HtmlUtils

internal data class AcceptLink(val token: String)

@RestController
internal class RoomLinkController(
    private val accounts: PrayerFeedAccountResolver,
    private val links: RoomLinkService,
) {
    @PostMapping("$PRAYER_FEED_PATH/rooms/{room}/link")
    fun issue(@AuthenticationPrincipal jwt: Jwt, @PathVariable room: Long) =
        mapOf("url" to links.issue(room, accounts.resolve(jwt)))

    @DeleteMapping("$PRAYER_FEED_PATH/rooms/{room}/link")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun revoke(@AuthenticationPrincipal jwt: Jwt, @PathVariable room: Long) =
        links.revoke(room, accounts.resolve(jwt))

    @PostMapping("$PRAYER_FEED_PATH/accept-link")
    fun accept(@AuthenticationPrincipal jwt: Jwt, @RequestBody input: AcceptLink) =
        mapOf("roomId" to links.accept(input.token, accounts.resolve(jwt)).toString())

    @GetMapping("/api/v1/invite/{token}", produces = ["text/html;charset=UTF-8"])
    fun preview(@PathVariable token: String, locale: Locale): ResponseEntity<String> =
        ResponseEntity.ok()
            .header("Cache-Control", "private, no-store")
            .header("Referrer-Policy", "no-referrer")
            .header("X-Robots-Tag", "noindex, nofollow")
            .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; img-src https://www.amenmoa.com; frame-ancestors 'none'")
            .body(invitePage(token, links.preview(token), locale))
}

internal fun invitePage(token: String, room: RoomPreview, locale: Locale): String {
    val name = HtmlUtils.htmlEscape(room.title, "UTF-8")
    val lang = locale.language.takeIf { it == "ko" || it == "ja" } ?: "en"
    val (heading, summary, join) = when (lang) {
        "ko" -> Triple("기도방 초대", "지금 ${room.active}명이 기도 중이에요. 함께 기도해요.", "기도방 참여하기")
        "ja" -> Triple("祈りの部屋への招待", "現在${room.active}人が祈っています。一緒に祈りましょう。", "参加する")
        else -> Triple("Prayer room invitation", "Praying now: ${room.active}. Join us in prayer.", "Join prayer room")
    }
    return """
        <!doctype html><html lang="$lang"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>$name · AmenMoa</title><meta name="description" content="$summary">
        <meta property="og:type" content="website"><meta property="og:site_name" content="AmenMoa">
        <meta property="og:title" content="$name · $heading"><meta property="og:description" content="$summary">
        <meta property="og:image" content="https://www.amenmoa.com/forest.jpg">
        <meta property="og:url" content="https://www.amenmoa.com/invite/$token">
        <style>
        *{box-sizing:border-box}body{margin:0;background:#f9f7ef;color:#143e34;font:16px/1.6 system-ui,sans-serif}
        main{width:min(440px,92%);margin:8vh auto;background:white;border-radius:26px;overflow:hidden;box-shadow:0 12px 45px #153a3014}
        header{background:linear-gradient(#103d3060,#103d30ba),url(https://www.amenmoa.com/forest.jpg) center/cover;color:white;padding:64px 24px 20px;font-weight:700}
        section{padding:24px}h1{font-size:1.6rem;overflow-wrap:anywhere;margin:0}p{color:#48635b}
        a{display:block;text-align:center;background:#124c3d;color:white;padding:14px;border-radius:16px;text-decoration:none;font-weight:700}
        </style></head><body><main><header>AmenMoa · $heading</header>
        <section><h1>$name</h1><p>$summary</p>
        <a href="https://app.amenmoa.com/#invite=$token">$join</a></section></main></body></html>
    """.trimIndent()
}
