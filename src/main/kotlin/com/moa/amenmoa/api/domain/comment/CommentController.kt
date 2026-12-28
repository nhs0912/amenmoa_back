package com.moa.amenmoa.api.domain.comment

import com.moa.amenmoa.api.domain.feed.PRAYER_FEED_PATH
import com.moa.amenmoa.api.domain.feed.PrayerFeedAccountResolver
import com.moa.amenmoa.api.domain.prayer.AnswerReaction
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
internal class CommentController(
    private val commentsService: CommentService,
    private val accounts: PrayerFeedAccountResolver,
) {
    @GetMapping("/{id}/comments")
    fun comments(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam(required = false) before: Long?,
        @RequestParam(required = false) answerId: Long?,
    ) = commentsService.comments(accounts.resolve(jwt), id, before, answerId)

    @PostMapping("/{id}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    fun comment(
        @AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody request: NewComment,
        @RequestParam(required = false) answerId: Long?,
    ) = commentsService.addComment(accounts.resolve(jwt), id, request, answerId)

    @PutMapping("/{id}/comments/{commentId}/reaction/{reaction}")
    fun reactToComment(
        @AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long,
        @PathVariable commentId: Long, @PathVariable reaction: AnswerReaction,
    ) = commentsService.reactToComment(accounts.resolve(jwt), id, commentId, reaction)

    @PutMapping("/{id}/comments/{commentId}/heart")
    fun heartComment(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @PathVariable commentId: Long,
    ) = commentsService.reactToComment(accounts.resolve(jwt), id, commentId, AnswerReaction.HEART)

    @DeleteMapping("/{id}/comments/{commentId}/heart", "/{id}/comments/{commentId}/reaction")
    fun unheartComment(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @PathVariable commentId: Long,
    ) = commentsService.reactToComment(accounts.resolve(jwt), id, commentId, null)

    @DeleteMapping("/{id}/comments/{commentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteComment(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @PathVariable commentId: Long,
    ) = commentsService.deleteComment(accounts.resolve(jwt), id, commentId)
}

internal data class NewComment(val requestId: UUID, val body: String, val parentId: Long? = null)
