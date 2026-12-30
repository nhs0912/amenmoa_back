package com.moa.amenmoa.api.domain.feed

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
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping(PRAYER_FEED_PATH)
internal class PrayerFeedCommunityController(
    private val community: PrayerCommunity,
    private val accounts: PrayerFeedAccountResolver,
) {
    @GetMapping("/rooms")
    fun rooms(@AuthenticationPrincipal jwt: Jwt) = community.rooms(accounts.resolve(jwt))

    @GetMapping("/rooms/{id}")
    fun roomDetails(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        community.roomDetails(accounts.resolve(jwt), id)

    @GetMapping("/rooms/{id}/participants")
    fun liveParticipants(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        community.liveParticipants(accounts.resolve(jwt), id)

    @PostMapping("/rooms/{id}/live-invites")
    fun inviteToLiveRoom(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestBody request: LiveRoomInviteRequest,
    ) = community.inviteToLiveRoom(accounts.resolve(jwt), id, request)

    @PostMapping("/rooms")
    @ResponseStatus(HttpStatus.CREATED)
    fun createRoom(@AuthenticationPrincipal jwt: Jwt, @RequestBody room: NewPrayerRoom) =
        community.createRoom(accounts.resolve(jwt), room)

    @GetMapping("/rooms/{id}/audience")
    fun roomAudience(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        community.roomAudience(accounts.resolve(jwt), id)

    @PutMapping("/rooms/{id}")
    fun editRoom(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody room: NewPrayerRoom) =
        community.editRoom(accounts.resolve(jwt), id, room)

    @DeleteMapping("/rooms/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteRoom(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        community.deleteRoom(accounts.resolve(jwt), id)

    @PutMapping("/rooms/{id}/waiting/{session}")
    fun waitInRoom(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @PathVariable session: UUID,
                   @RequestBody update: WaitingUpdate) =
        community.waitInRoom(accounts.resolve(jwt), id, session, update)

    @DeleteMapping("/rooms/{id}/waiting/{session}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun leaveWaiting(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @PathVariable session: UUID) =
        community.leaveWaiting(accounts.resolve(jwt), id, session)

    @PutMapping("/rooms/{id}/presence/{session}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun updatePresence(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @PathVariable session: UUID) =
        community.updatePresence(accounts.resolve(jwt), id, session)

    @DeleteMapping("/rooms/{id}/presence/{session}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun leaveRoom(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @PathVariable session: UUID) =
        community.leaveRoom(accounts.resolve(jwt), id, session)
}
