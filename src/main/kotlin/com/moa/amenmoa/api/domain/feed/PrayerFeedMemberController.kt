package com.moa.amenmoa.api.domain.feed

import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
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
internal class PrayerFeedMemberController(
    private val feed: PrayerFeed,
    private val avatars: PrayerAvatars,
    private val activity: PrayerActivity,
    private val accounts: PrayerFeedAccountResolver,
) {
    @GetMapping("/activity/sharing")
    fun activitySharing(@AuthenticationPrincipal jwt: Jwt) = activity.settings(accounts.resolve(jwt))

    @PutMapping("/activity/sharing")
    fun saveActivitySharing(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: ActivitySharingUpdate) =
        activity.saveSharing(accounts.resolve(jwt), request)

    @GetMapping("/activity/goal")
    fun activityGoal(@AuthenticationPrincipal jwt: Jwt) = activity.goal(accounts.resolve(jwt))

    @PutMapping("/activity/goal")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun saveActivityGoal(@AuthenticationPrincipal jwt: Jwt, @RequestBody goal: ActivityGoal) =
        activity.saveGoal(accounts.resolve(jwt), goal)

    @PutMapping("/activity/goal-history")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun importGoalHistory(@AuthenticationPrincipal jwt: Jwt, @RequestBody history: Map<String, Int>) =
        activity.importGoalHistory(accounts.resolve(jwt), history)

    @GetMapping("/members/{id}/prayer-calendar")
    fun prayerCalendar(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        activity.calendar(accounts.resolve(jwt), id)

    @GetMapping("/members/recommended")
    fun recommendedMembers(@AuthenticationPrincipal jwt: Jwt) =
        feed.recommendedMembers(accounts.resolve(jwt))

    @GetMapping("/members/search")
    fun searchMembers(@AuthenticationPrincipal jwt: Jwt, @RequestParam query: String) =
        feed.searchMembers(accounts.resolve(jwt), query)

    @GetMapping("/members/me")
    fun myMember(@AuthenticationPrincipal jwt: Jwt) =
        accounts.resolve(jwt).let { feed.member(it, it) }

    @PutMapping("/members/me/privacy")
    fun updateProfilePrivacy(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: ProfilePrivacyUpdate) =
        feed.setProfilePrivacy(accounts.resolve(jwt), request.privateProfile)

    @GetMapping("/members/{id}")
    fun member(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.profile(accounts.resolve(jwt), id)

    @GetMapping("/members/{id}/topics")
    fun memberTopics(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam(required = false) before: Long?,
    ) = feed.memberTopics(accounts.resolve(jwt), id, before)

    @GetMapping("/members/{id}/avatar")
    fun avatar(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam version: String,
        @RequestParam(defaultValue = "SMALL") size: AvatarSize,
    ): ResponseEntity<ByteArray> {
        feed.member(accounts.resolve(jwt), id)
        val bytes = avatars.read(id, version, size)
        return ResponseEntity.ok()
            .contentType(if (bytes.firstOrNull() == 0x89.toByte()) MediaType.IMAGE_PNG else MediaType.IMAGE_JPEG)
            .cacheControl(CacheControl.noStore())
            .body(bytes)
    }

    @PutMapping("/members/me/avatar/photo", consumes = [MediaType.IMAGE_PNG_VALUE])
    fun uploadPhoto(@AuthenticationPrincipal jwt: Jwt, input: java.io.InputStream) =
        accounts.resolve(jwt).let {
            avatars.upload(it, input)
            feed.member(it, it)
        }

    @PutMapping("/members/me/avatar")
    fun updateAvatar(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: AvatarUpload) =
        accounts.resolve(jwt).let {
            avatars.update(it, request)
            feed.member(it, it)
        }

    @DeleteMapping("/members/me/avatar")
    fun removeAvatar(@AuthenticationPrincipal jwt: Jwt) =
        accounts.resolve(jwt).let {
            avatars.remove(it)
            feed.member(it, it)
        }

    @GetMapping("/members/{id}/connections")
    fun connections(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam list: ConnectionList,
        @RequestParam(required = false) before: Long?,
    ) = feed.connections(accounts.resolve(jwt), id, list, before)

    @PutMapping("/members/{id}/follow")
    fun followMember(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.setFollowing(accounts.resolve(jwt), id, enabled = true)

    @DeleteMapping("/members/{id}/follow")
    fun unfollowMember(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.setFollowing(accounts.resolve(jwt), id, enabled = false)

    @GetMapping("/following")
    fun following(@AuthenticationPrincipal jwt: Jwt) = feed.following(accounts.resolve(jwt))

    @PostMapping("/following")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun follow(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: FollowRequest) =
        feed.follow(accounts.resolve(jwt), request.nickname)

    @DeleteMapping("/following/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unfollow(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.unfollow(accounts.resolve(jwt), id)
}

internal data class FollowRequest(val nickname: String)
internal data class ProfilePrivacyUpdate(val privateProfile: Boolean)
