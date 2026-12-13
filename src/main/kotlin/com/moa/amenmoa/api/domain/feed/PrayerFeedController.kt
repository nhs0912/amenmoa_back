package com.moa.amenmoa.api.domain.feed

import com.moa.amenmoa.api.domain.auth.service.SupabaseAccountService
import com.moa.amenmoa.api.global.security.AuthMode
import com.moa.amenmoa.api.global.security.AuthModeProperties
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpStatus
import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID
import java.time.Duration

internal const val PRAYER_FEED_PATH = "/api/v1/prayer-feed"

@RestController
@RequestMapping(PRAYER_FEED_PATH)
internal class PrayerFeedController(
    private val feed: PrayerFeed,
    private val community: PrayerCommunity,
    private val interactions: PrayerTopicInteractions,
    private val avatars: PrayerAvatars,
    private val webPush: NotificationWebPush,
    private val notifications: PrayerNotifications,
    private val mentions: PrayerMentions,
    private val activity: PrayerActivity,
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

    @GetMapping("/notifications")
    fun notifications(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(required = false) before: Long?,
    ) = notifications.list(account(jwt), before)

    @GetMapping("/notifications/mention-digests/{id}")
    fun mentionDigest(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        mentions.digest(account(jwt), id)

    @GetMapping("/notifications/unread")
    fun unreadNotifications(@AuthenticationPrincipal jwt: Jwt) = notifications.count(account(jwt))

    @GetMapping("/notifications/{id}")
    fun notification(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        notifications.notification(account(jwt), id)

    @PutMapping("/notifications/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun readNotification(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        notifications.markRead(account(jwt), id)

    @PutMapping("/notifications/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun readAllNotifications(@AuthenticationPrincipal jwt: Jwt) = notifications.markAllRead(account(jwt))

    @GetMapping("/notifications/preferences")
    fun notificationPreferences(@AuthenticationPrincipal jwt: Jwt) = notifications.preferences(account(jwt))

    @PutMapping("/notifications/preferences")
    fun updateNotificationPreferences(
        @AuthenticationPrincipal jwt: Jwt, @RequestBody preferences: NotificationPreferences,
    ) = notifications.savePreferences(account(jwt), preferences)

    @GetMapping("/notifications/push-key")
    fun pushKey(@AuthenticationPrincipal jwt: Jwt): PushKeyResponse {
        account(jwt)
        return PushKeyResponse(webPush.publicKey())
    }

    @PostMapping("/notifications/subscription/status")
    fun pushSubscriptionStatus(@AuthenticationPrincipal jwt: Jwt, @RequestBody registration: PushRegistration) =
        webPush.subscriptionStatus(account(jwt), registration.endpoint)

    @PutMapping("/notifications/subscription")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun subscribePush(@AuthenticationPrincipal jwt: Jwt, @RequestBody registration: PushRegistration) =
        webPush.subscribe(account(jwt), registration)

    @PutMapping("/notifications/subscription/keys")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun updatePushKeys(@AuthenticationPrincipal jwt: Jwt, @RequestBody registration: PushRegistration) =
        webPush.updateKeys(account(jwt), registration)

    @DeleteMapping("/notifications/subscription")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unsubscribePush(@AuthenticationPrincipal jwt: Jwt, @RequestBody registration: PushRegistration) =
        webPush.unsubscribe(account(jwt), registration.endpoint)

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

    @GetMapping("/{id}")
    fun topic(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.topic(account(jwt), id)

    @PutMapping("/{id}")
    fun edit(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody request: TopicEdit) =
        feed.edit(account(jwt), id, request)

    @PutMapping("/{id}/settings")
    fun updateSettings(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody request: TopicSettings) =
        feed.updateSettings(account(jwt), id, request)

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.delete(account(jwt), id)

    @PutMapping("/{id}/timer-starts/{session}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun startTopicTimer(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @PathVariable session: UUID) =
        feed.startTopicTimer(account(jwt), id, session)

    @GetMapping("/{id}/prayer-participants")
    fun prayerParticipants(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam(required = false) before: Long?,
    ) = feed.prayerParticipants(account(jwt), id, before)

    @GetMapping("/{id}/hearts")
    fun heartMembers(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam(required = false) comment: Long?,
        @RequestParam(required = false) before: Long?,
        @RequestParam(required = false) q: String?,
    ) = feed.heartMembers(account(jwt), id, comment, before, q)

    @PutMapping("/{id}/reaction")
    fun react(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody request: NewReaction) =
        interactions.react(account(jwt), id, request.type)

    @DeleteMapping("/{id}/reaction")
    fun removeReaction(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        interactions.react(account(jwt), id, null)

    @PutMapping("/{id}/repost")
    fun repost(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        interactions.repost(account(jwt), id, enabled = true)

    @DeleteMapping("/{id}/repost")
    fun removeRepost(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        interactions.repost(account(jwt), id, enabled = false)

    @PutMapping("/{id}/bookmark")
    fun bookmark(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        interactions.bookmark(account(jwt), id, enabled = true)

    @DeleteMapping("/{id}/bookmark")
    fun removeBookmark(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        interactions.bookmark(account(jwt), id, enabled = false)

    @GetMapping("/activity/sharing")
    fun activitySharing(@AuthenticationPrincipal jwt: Jwt) = activity.settings(account(jwt))

    @PutMapping("/activity/sharing")
    fun saveActivitySharing(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: ActivitySharingUpdate) =
        activity.saveSharing(account(jwt), request)

    @PutMapping("/activity/goal")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun saveActivityGoal(@AuthenticationPrincipal jwt: Jwt, @RequestBody goal: ActivityGoal) =
        activity.saveGoal(account(jwt), goal)

    @PutMapping("/activity/goal-history")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun importGoalHistory(@AuthenticationPrincipal jwt: Jwt, @RequestBody history: Map<String, Int>) =
        activity.importGoalHistory(account(jwt), history)

    @GetMapping("/members/{id}/prayer-calendar")
    fun prayerCalendar(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) = activity.calendar(account(jwt), id)

    @GetMapping("/members/recommended")
    fun recommendedMembers(@AuthenticationPrincipal jwt: Jwt) =
        feed.recommendedMembers(account(jwt))

    @GetMapping("/members/search")
    fun searchMembers(@AuthenticationPrincipal jwt: Jwt, @RequestParam query: String) =
        feed.searchMembers(account(jwt), query)

    @GetMapping("/members/me")
    fun myMember(@AuthenticationPrincipal jwt: Jwt) =
        account(jwt).let { feed.member(it, it) }

    @PutMapping("/members/me/privacy")
    fun updateProfilePrivacy(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: ProfilePrivacyUpdate) =
        feed.setProfilePrivacy(account(jwt), request.privateProfile)

    @GetMapping("/members/{id}")
    fun member(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.member(account(jwt), id)

    @GetMapping("/members/{id}/topics")
    fun memberTopics(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam(required = false) before: Long?,
    ) = feed.memberTopics(account(jwt), id, before)

    @GetMapping("/members/{id}/avatar", produces = [MediaType.IMAGE_PNG_VALUE])
    fun avatar(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam version: String,
    ): ResponseEntity<ByteArray> {
        account(jwt)
        return ResponseEntity.ok()
            .contentType(MediaType.IMAGE_PNG)
            .cacheControl(CacheControl.maxAge(Duration.ofMinutes(15)).cachePrivate())
            .body(avatars.read(id, version))
    }

    @PutMapping("/members/me/avatar")
    fun updateAvatar(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: AvatarUpload) =
        account(jwt).let {
            avatars.update(it, request)
            feed.member(it, it)
        }

    @DeleteMapping("/members/me/avatar")
    fun removeAvatar(@AuthenticationPrincipal jwt: Jwt) =
        account(jwt).let {
            avatars.remove(it)
            feed.member(it, it)
        }

    @GetMapping("/members/{id}/connections")
    fun connections(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam list: ConnectionList,
        @RequestParam(required = false) before: Long?,
    ) = feed.connections(account(jwt), id, list, before)

    @PutMapping("/members/{id}/follow")
    fun followMember(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.setFollowing(account(jwt), id, enabled = true)

    @DeleteMapping("/members/{id}/follow")
    fun unfollowMember(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.setFollowing(account(jwt), id, enabled = false)

    @GetMapping("/{id}/comments")
    fun comments(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam(required = false) before: Long?,
    ) = interactions.comments(account(jwt), id, before)

    @PostMapping("/{id}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    fun comment(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody request: NewComment) =
        interactions.addComment(account(jwt), id, request)

    @PutMapping("/{id}/comments/{commentId}/heart")
    fun heartComment(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @PathVariable commentId: Long,
    ) = interactions.setCommentHeart(account(jwt), id, commentId, enabled = true)

    @DeleteMapping("/{id}/comments/{commentId}/heart")
    fun unheartComment(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @PathVariable commentId: Long,
    ) = interactions.setCommentHeart(account(jwt), id, commentId, enabled = false)

    @DeleteMapping("/{id}/comments/{commentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteComment(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @PathVariable commentId: Long,
    ) = interactions.deleteComment(account(jwt), id, commentId)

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

    @GetMapping("/groups/{id}/members")
    fun groupMembers(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.groupMembers(account(jwt), id)

    @PutMapping("/groups/{id}/owner/{memberId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun transferGroup(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @PathVariable memberId: Long) =
        feed.transferGroup(account(jwt), id, memberId)

    @GetMapping("/groups/{id}/topics")
    fun groupTopics(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam(required = false) before: Long?,
    ) = feed.groupTopics(account(jwt), id, before)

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

    @GetMapping("/groups/discover")
    fun discoverGroups(@AuthenticationPrincipal jwt: Jwt) = community.publicGroups(account(jwt))

    @PostMapping("/groups/{id}/membership")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun joinPublicGroup(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        community.joinPublicGroup(account(jwt), id)

    @PutMapping("/groups/{id}/visibility")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun setGroupVisibility(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestBody request: GroupVisibility,
    ) = community.setVisibility(account(jwt), id, request)

    @GetMapping("/group-invitations")
    fun invitations(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(required = false) group: Long?,
    ) = community.invitations(account(jwt), group)

    @PutMapping("/group-invitations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun decideInvitation(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestBody decision: InvitationDecision,
    ) = community.decideInvitation(account(jwt), id, decision)

    @GetMapping("/groups/{id}/announcements")
    fun announcements(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        community.announcements(account(jwt), id)

    @PostMapping("/groups/{id}/announcements")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun announce(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestBody request: NewAnnouncement,
    ) = community.announce(account(jwt), id, request)

    @GetMapping("/rooms")
    fun rooms(@AuthenticationPrincipal jwt: Jwt) = community.rooms(account(jwt))

    @GetMapping("/rooms/{id}")
    fun roomDetails(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        community.roomDetails(account(jwt), id)

    @GetMapping("/rooms/{id}/participants")
    fun liveParticipants(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        community.liveParticipants(account(jwt), id)

    @PostMapping("/rooms/{id}/live-invites")
    fun inviteToLiveRoom(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody request: LiveRoomInviteRequest) =
        community.inviteToLiveRoom(account(jwt), id, request)

    @PostMapping("/rooms")
    @ResponseStatus(HttpStatus.CREATED)
    fun createRoom(@AuthenticationPrincipal jwt: Jwt, @RequestBody room: NewPrayerRoom) =
        community.createRoom(account(jwt), room)

    @GetMapping("/rooms/{id}/audience")
    fun roomAudience(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        community.roomAudience(account(jwt), id)

    @PutMapping("/rooms/{id}")
    fun editRoom(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody room: NewPrayerRoom) =
        community.editRoom(account(jwt), id, room)

    @DeleteMapping("/rooms/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteRoom(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        community.deleteRoom(account(jwt), id)

    @PutMapping("/rooms/{id}/presence/{session}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun updatePresence(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @PathVariable session: UUID) =
        community.updatePresence(account(jwt), id, session)

    @DeleteMapping("/rooms/{id}/presence/{session}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun leaveRoom(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @PathVariable session: UUID) =
        community.leaveRoom(account(jwt), id, session)

    @ExceptionHandler(FeedFailure::class)
    fun failure(error: FeedFailure) =
        ResponseEntity.status(error.status).body(mapOf("message" to error.message))
}

internal class FeedFailure(val status: HttpStatus, override val message: String) : RuntimeException(message)

internal enum class FeedSource { ALL, FOLLOWING, GROUPS, MINE, SAVED, REPOSTED, LIKED }
internal enum class TopicVisibility { PRIVATE, FOLLOWERS, GROUP, PUBLIC }
internal data class FollowRequest(val nickname: String)
internal data class JoinRequest(val inviteCode: String)
internal data class NewGroup(
    val requestId: UUID,
    val name: String,
    val public: Boolean = false,
    val inviteeIds: List<Long> = emptyList(),
)
internal data class NewReaction(val type: String)
internal data class NewComment(val requestId: UUID, val body: String, val parentId: Long? = null)
internal data class NewTopic(
    val requestId: UUID,
    val title: String,
    val body: String = "",
    val visibility: TopicVisibility,
    val groupId: Long? = null,
    val tags: List<String> = emptyList(),
)

internal data class TopicEdit(
    val title: String,
    val body: String = "",
    val tags: List<String> = emptyList(),
    val visibility: TopicVisibility? = null,
    val groupId: Long? = null,
)
internal data class TopicSettings(
    val visibility: TopicVisibility? = null,
    val groupId: Long? = null,
    val hideLikeCount: Boolean? = null,
    val hideShareCount: Boolean? = null,
    val commentsEnabled: Boolean? = null,
)

internal data class ProfilePrivacyUpdate(val privateProfile: Boolean)
