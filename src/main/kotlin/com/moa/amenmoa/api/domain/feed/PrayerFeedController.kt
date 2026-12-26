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
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping(PRAYER_FEED_PATH)
internal class PrayerFeedController(
    private val feed: PrayerFeed,
    private val answers: PrayerAnswers,
    private val interactions: PrayerTopicInteractions,
    private val topics: PrayerTopics,
    private val accounts: PrayerFeedAccountResolver,
) {
    @GetMapping
    fun timeline(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(defaultValue = "ALL") source: FeedSource,
        @RequestParam(required = false) before: Long?,
    ) = feed.timeline(accounts.resolve(jwt), source, before)

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun publish(@AuthenticationPrincipal jwt: Jwt, @RequestBody post: NewTopic) =
        feed.publish(accounts.resolve(jwt), post)

    @PutMapping("/{id}/external-share")
    fun enableShare(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.externalShare(accounts.resolve(jwt), id, true)

    @DeleteMapping("/{id}/external-share")
    fun disableShare(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.externalShare(accounts.resolve(jwt), id, false)

    @GetMapping("/{id}/answers")
    fun answers(
        @AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long,
        @RequestParam(required = false) before: Long?,
        @RequestParam(required = false) focus: Long?,
    ) = answers.list(accounts.resolve(jwt), id, before, focus)

    @PostMapping("/{id}/answers")
    @ResponseStatus(HttpStatus.CREATED)
    fun answer(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody request: NewPrayerAnswer) =
        answers.publish(accounts.resolve(jwt), id, request)

    @PutMapping("/{id}/answers/{answer}")
    fun updateAnswer(
        @AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long,
        @PathVariable answer: Long, @RequestBody request: EditPrayerAnswer,
    ) = answers.update(accounts.resolve(jwt), id, answer, request.body)

    @PutMapping("/{id}/answers/{answer}/reaction/{reaction}")
    fun reactToAnswer(
        @AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long,
        @PathVariable answer: Long, @PathVariable reaction: AnswerReaction,
    ) = answers.react(accounts.resolve(jwt), id, answer, reaction)

    @DeleteMapping("/{id}/answers/{answer}/reaction")
    fun clearAnswerReaction(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @PathVariable answer: Long) =
        answers.react(accounts.resolve(jwt), id, answer, null)

    @PutMapping("/{id}/open")
    fun openTopic(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.openTopic(accounts.resolve(jwt), id)

    @PutMapping("/{id}/read")
    fun markRead(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.markRead(accounts.resolve(jwt), id)

    @GetMapping("/{id}")
    fun topic(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.topic(accounts.resolve(jwt), id)

    @PutMapping("/{id}")
    fun edit(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody request: TopicEdit) =
        feed.edit(accounts.resolve(jwt), id, request)

    @PutMapping("/{id}/settings")
    fun updateSettings(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody request: TopicSettings) =
        feed.updateSettings(accounts.resolve(jwt), id, request)

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        feed.delete(accounts.resolve(jwt), id)

    @PutMapping("/{id}/timer-starts/{session}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun startTopicTimer(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @PathVariable session: UUID) =
        feed.startTopicTimer(accounts.resolve(jwt), id, session)

    @GetMapping("/{id}/prayer-participants")
    fun prayerParticipants(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam(required = false) before: Long?,
    ) = feed.prayerParticipants(accounts.resolve(jwt), id, before)

    @GetMapping("/{id}/reposts")
    fun reposts(
        @AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long,
        @RequestParam(required = false) before: Long?, @RequestParam(required = false) q: String?,
    ) = topics.repostMembers(accounts.resolve(jwt), id, before, q)

    @GetMapping("/{id}/hearts")
    fun heartMembers(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam(required = false) comment: Long?,
        @RequestParam(required = false) before: Long?,
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) answer: Long?,
        @RequestParam(defaultValue = "HEART") reaction: AnswerReaction,
    ) = feed.heartMembers(accounts.resolve(jwt), id, comment, before, q, answer, reaction)

    @PutMapping("/{id}/reaction")
    fun react(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody request: NewReaction) =
        interactions.react(accounts.resolve(jwt), id, request.type)

    @DeleteMapping("/{id}/reaction")
    fun removeReaction(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        interactions.react(accounts.resolve(jwt), id, null)

    @PutMapping("/{id}/repost")
    fun repost(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        interactions.repost(accounts.resolve(jwt), id, enabled = true)

    @DeleteMapping("/{id}/repost")
    fun removeRepost(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        interactions.repost(accounts.resolve(jwt), id, enabled = false)

    @PutMapping("/{id}/bookmark")
    fun bookmark(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        interactions.bookmark(accounts.resolve(jwt), id, enabled = true)

    @DeleteMapping("/{id}/bookmark")
    fun removeBookmark(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) =
        interactions.bookmark(accounts.resolve(jwt), id, enabled = false)

    @GetMapping("/{id}/comments")
    fun comments(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @RequestParam(required = false) before: Long?,
        @RequestParam(required = false) answerId: Long?,
    ) = interactions.comments(accounts.resolve(jwt), id, before, answerId)

    @PostMapping("/{id}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    fun comment(
        @AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody request: NewComment,
        @RequestParam(required = false) answerId: Long?,
    ) = interactions.addComment(accounts.resolve(jwt), id, request, answerId)

    @PutMapping("/{id}/comments/{commentId}/reaction/{reaction}")
    fun reactToComment(
        @AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long,
        @PathVariable commentId: Long, @PathVariable reaction: AnswerReaction,
    ) = interactions.reactToComment(accounts.resolve(jwt), id, commentId, reaction)

    @PutMapping("/{id}/comments/{commentId}/heart")
    fun heartComment(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @PathVariable commentId: Long,
    ) = interactions.reactToComment(accounts.resolve(jwt), id, commentId, AnswerReaction.HEART)

    @DeleteMapping("/{id}/comments/{commentId}/heart", "/{id}/comments/{commentId}/reaction")
    fun unheartComment(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @PathVariable commentId: Long,
    ) = interactions.reactToComment(accounts.resolve(jwt), id, commentId, null)

    @DeleteMapping("/{id}/comments/{commentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteComment(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: Long,
        @PathVariable commentId: Long,
    ) = interactions.deleteComment(accounts.resolve(jwt), id, commentId)
}

internal enum class FeedSource { ALL, FOLLOWING, GROUPS, MINE, SAVED, REPOSTED, LIKED }
internal enum class TopicVisibility { PRIVATE, FOLLOWERS, FRIENDS, GROUP, PUBLIC }
internal data class NewReaction(val type: String)
internal data class NewComment(val requestId: UUID, val body: String, val parentId: Long? = null)
internal data class NewTopic(
    val requestId: UUID,
    val title: String,
    val body: String = "",
    val visibility: TopicVisibility,
    val groupId: Long? = null,
    val recipientIds: List<Long> = emptyList(),
    val tags: List<String> = emptyList(),
)

internal data class TopicEdit(
    val title: String,
    val body: String = "",
    val tags: List<String> = emptyList(),
    val visibility: TopicVisibility? = null,
    val groupId: Long? = null,
    val recipientIds: List<Long>? = null,
)

internal data class TopicSettings(
    val visibility: TopicVisibility? = null,
    val groupId: Long? = null,
    val recipientIds: List<Long>? = null,
    val hideLikeCount: Boolean? = null,
    val hideShareCount: Boolean? = null,
    val commentsEnabled: Boolean? = null,
)
