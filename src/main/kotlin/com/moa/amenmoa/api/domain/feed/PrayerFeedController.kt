package com.moa.amenmoa.api.domain.feed

import com.moa.amenmoa.api.domain.auth.service.SupabaseAccountService
import com.moa.amenmoa.api.global.security.AuthMode
import com.moa.amenmoa.api.global.security.AuthModeProperties
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

internal const val PRAYER_FEED_PATH = "/api/v1/prayer-feed"

@RestController
@RequestMapping(PRAYER_FEED_PATH)
internal class PrayerFeedController(
    private val feed: PrayerFeed,
    private val auth: AuthModeProperties,
    private val supabaseAccounts: ObjectProvider<SupabaseAccountService>,
) {
    private fun account(jwt: Jwt): Long = when (auth.mode) {
        AuthMode.SUPABASE -> supabaseAccounts.getObject().resolve(jwt).let {
            if (!it.nicknameRegistered) throw FeedFailure(HttpStatus.FORBIDDEN, "먼저 닉네임을 설정해 주세요.")
            it.id
        }
        AuthMode.SPRING -> jwt.subject?.toLongOrNull()
            ?: throw FeedFailure(HttpStatus.UNAUTHORIZED, "다시 로그인해 주세요.")
    }

    @GetMapping
    fun timeline(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(defaultValue = "ALL") source: FeedSource,
        @RequestParam(required = false) before: Long?,
    ) = feed.timeline(account(jwt), source, before)

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun publish(@AuthenticationPrincipal jwt: Jwt, @RequestBody post: NewTopic) =
        feed.publish(account(jwt), post)

    @GetMapping("/following")
    fun following(@AuthenticationPrincipal jwt: Jwt) = feed.following(account(jwt))

    @PostMapping("/following")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun follow(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: FollowRequest) =
        feed.follow(account(jwt), request.nickname)

    @DeleteMapping("/following/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unfollow(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.unfollow(account(jwt), id)

    @GetMapping("/groups")
    fun groups(@AuthenticationPrincipal jwt: Jwt) = feed.groups(account(jwt))

    @PostMapping("/groups")
    @ResponseStatus(HttpStatus.CREATED)
    fun createGroup(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: NewGroup) =
        feed.createGroup(account(jwt), request)

    @PostMapping("/groups/join")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun join(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: JoinRequest) =
        feed.join(account(jwt), request.inviteCode)

    @DeleteMapping("/groups/{id}/membership")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun leave(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.leave(account(jwt), id)

    @ExceptionHandler(FeedFailure::class)
    fun failure(error: FeedFailure) =
        ResponseEntity.status(error.status).body(mapOf("message" to error.message))
}

internal class FeedFailure(val status: HttpStatus, override val message: String) : RuntimeException(message)

internal enum class FeedSource { ALL, FOLLOWING, GROUPS, MINE }
internal enum class TopicVisibility { PRIVATE, FOLLOWERS, GROUP }
internal data class FollowRequest(val nickname: String)
internal data class JoinRequest(val inviteCode: String)
internal data class NewGroup(val requestId: UUID, val name: String)
internal data class NewTopic(
    val requestId: UUID,
    val title: String,
    val body: String = "",
    val visibility: TopicVisibility,
    val groupId: Long? = null,
)
