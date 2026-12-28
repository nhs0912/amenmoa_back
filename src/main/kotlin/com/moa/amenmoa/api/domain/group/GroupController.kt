package com.moa.amenmoa.api.domain.group

import com.moa.amenmoa.api.domain.feed.GroupVisibility
import com.moa.amenmoa.api.domain.feed.InvitationDecision
import com.moa.amenmoa.api.domain.feed.NewAnnouncement
import com.moa.amenmoa.api.domain.feed.PRAYER_FEED_PATH
import com.moa.amenmoa.api.domain.feed.PrayerCommunity
import com.moa.amenmoa.api.domain.feed.PrayerFeed
import com.moa.amenmoa.api.domain.feed.PrayerFeedAccountResolver
import java.util.UUID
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
internal class GroupController(
    private val feed: PrayerFeed,
    private val requests: GroupRequests,
    private val community: PrayerCommunity,
    private val accounts: PrayerFeedAccountResolver,
) {
    @GetMapping("/group-requests")
    fun groupRequests(@AuthenticationPrincipal jwt: Jwt, @RequestParam(defaultValue = "false") received: Boolean) =
        requests.list(accounts.resolve(jwt), received)

    @PutMapping("/groups/{group}/requests/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun decide(@AuthenticationPrincipal jwt: Jwt, @PathVariable group: Long, @PathVariable id: Long,
               @RequestBody decision: GroupDecision) = requests.decide(accounts.resolve(jwt), group, id, decision.approve)

    @DeleteMapping("/groups/{group}/members/{member}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun remove(@AuthenticationPrincipal jwt: Jwt, @PathVariable group: Long, @PathVariable member: Long) =
        requests.remove(accounts.resolve(jwt), group, member)

    @DeleteMapping("/groups/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteGroup(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody request: DeleteGroup) =
        feed.deleteGroup(accounts.resolve(jwt), id, request.confirmation)

    @GetMapping("/groups")
    fun groups(@AuthenticationPrincipal jwt: Jwt) = feed.groups(accounts.resolve(jwt))

    @GetMapping("/groups/{id}/members")
    fun groupMembers(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.groupMembers(accounts.resolve(jwt), id)

    @PutMapping("/groups/{id}/owner/{memberId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun transferGroup(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @PathVariable memberId: Long) =
        feed.transferGroup(accounts.resolve(jwt), id, memberId)

    @GetMapping("/groups/{id}/topics")
    fun groupTopics(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam(required = false) before: Long?,
    ) = feed.groupTopics(accounts.resolve(jwt), id, before)

    @PostMapping("/groups")
    @ResponseStatus(HttpStatus.CREATED)
    fun createGroup(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: NewGroup) =
        feed.createGroup(accounts.resolve(jwt), request)

    @PostMapping("/groups/join")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun join(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: JoinRequest) =
        feed.join(accounts.resolve(jwt), request.inviteCode)

    @DeleteMapping("/groups/{id}/membership")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun leave(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.leave(accounts.resolve(jwt), id)

    @GetMapping("/groups/discover")
    fun discoverGroups(@AuthenticationPrincipal jwt: Jwt) = community.publicGroups(accounts.resolve(jwt))

    @PostMapping("/groups/{id}/membership")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun joinPublicGroup(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        community.joinPublicGroup(accounts.resolve(jwt), id)

    @PutMapping("/groups/{id}/visibility")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun setGroupVisibility(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestBody request: GroupVisibility,
    ) = community.setVisibility(accounts.resolve(jwt), id, request)

    @GetMapping("/group-invitations")
    fun invitations(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(required = false) group: Long?,
    ) = community.invitations(accounts.resolve(jwt), group)

    @PutMapping("/group-invitations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun decideInvitation(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestBody decision: InvitationDecision,
    ) = community.decideInvitation(accounts.resolve(jwt), id, decision)

    @GetMapping("/groups/{id}/announcements")
    fun announcements(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        community.announcements(accounts.resolve(jwt), id)

    @PostMapping("/groups/{id}/announcements")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun announce(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestBody request: NewAnnouncement,
    ) = community.announce(accounts.resolve(jwt), id, request)
}

internal data class JoinRequest(val inviteCode: String)
internal data class DeleteGroup(val confirmation: String)
internal data class NewGroup(
    val requestId: UUID,
    val name: String,
    val public: Boolean = false,
    val inviteeIds: List<Long> = emptyList(),
)
