package com.moa.amenmoa.api.domain.comment

import com.moa.amenmoa.api.domain.notification.PrayerMentions
import com.moa.amenmoa.api.domain.feed.FeedFailure
import com.moa.amenmoa.api.domain.notification.PrayerNotifications
import com.moa.amenmoa.api.domain.prayer.AnswerReaction
import com.moa.amenmoa.api.domain.prayer.PrayerTopics
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

internal data class FeedComment(
    val id: String,
    val author: String,
    val authorId: String?,
    val authorName: String?,
    val authorAvatarVersion: String?,
    val heartCount: Long,
    val hearted: Boolean,
    val myReaction: String?,
    val reactionCounts: Map<String, Long>,
    val mine: Boolean,
    val body: String,
    val createdAt: String,
    val parentId: String?,
    val parentAuthor: String?,
    val answerId: String?,
)

internal data class FeedCommentPage(val items: List<FeedComment>, val nextBefore: String?)

@Service
internal class CommentService(
    private val jdbc: JdbcTemplate,
    private val topics: PrayerTopics,
    private val notifications: PrayerNotifications,
) {
    @Transactional(readOnly = true)
    fun comments(account: Long, id: Long, before: Long?, answerId: Long?): FeedCommentPage {
        topics.requireReadable(account, id)
        answerId?.let { topics.requireAnswer(id, it) }
        val rows = jdbc.query(
            """
            ${commentSelect(account)}
            WHERE NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=c.author_id) AND c.topic_id = ? AND c.answer_id <=> ? AND c.id < ? AND (c.author_id IS NULL OR c.author_id IN (SELECT id FROM visible_accounts)) ORDER BY c.id DESC LIMIT ?
            """.trimIndent(),
            commentMapper(account), account, id, answerId, before ?: Long.MAX_VALUE, pageSize + 1,
        )
        val page = rows.take(pageSize)
        return FeedCommentPage(page, if (rows.size > pageSize) page.last().id else null)
    }

    @Transactional
    fun addComment(account: Long, id: Long, request: NewComment, answerId: Long?): FeedComment {
        topics.requireVisible(account, id, commenting = true)
        answerId?.let { topics.requireAnswer(id, it) }
        val body = request.body.trim()
        if (body.codePointCount(0, body.length) !in 1..1000) {
            throw FeedFailure(HttpStatus.BAD_REQUEST, "댓글은 1~1000자로 입력해 주세요.")
        }
        PrayerMentions.allowedKeys(jdbc, account, sequenceOf(body))
        val key = request.requestId.toString()
        val existing = jdbc.query(
            "${commentSelect(account)} WHERE c.topic_id = ? AND c.author_id = ? AND c.request_id = ?",
            commentMapper(account), account, id, account, key,
        ).firstOrNull()
        if (existing != null) {
            if (existing.answerId != answerId?.toString()) throw FeedFailure(HttpStatus.CONFLICT, "이미 사용한 요청이에요.")
            return existing
        }
        request.parentId?.let { parent ->
            val valid = jdbc.query(
                "SELECT id FROM prayer_topic_comments WHERE id = ? AND topic_id = ? AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=prayer_topic_comments.author_id) AND author_id IN (SELECT id FROM visible_accounts) AND answer_id <=> ? AND parent_id IS NULL FOR SHARE",
                { _, _ -> true }, parent, id, answerId,
            ).isNotEmpty()
            if (!valid) throw FeedFailure(HttpStatus.NOT_FOUND, "답글을 달 댓글을 찾을 수 없어요.")
        }
        jdbc.update(
            """
            INSERT INTO prayer_topic_comments (topic_id, author_id, request_id, body, parent_id, answer_id, created_at)
            VALUES (?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6)) ON DUPLICATE KEY UPDATE id = id
            """.trimIndent(),
            id, account, key, body, request.parentId, answerId,
        )
        val saved = jdbc.query(
            "${commentSelect(account)} WHERE c.topic_id = ? AND c.author_id = ? AND c.request_id = ?",
            commentMapper(account), account, id, account, key,
        ).single()
        if (saved.answerId != answerId?.toString()) throw FeedFailure(HttpStatus.CONFLICT, "이미 사용한 요청이에요.")
        notifications.commentAdded(account, id, saved.id.toLong(), saved.parentId?.toLong())
        return saved
    }

    @Transactional
    fun deleteComment(account: Long, id: Long, commentId: Long) {
        topics.requireVisible(account, id)
        val removed = jdbc.update(
            "DELETE FROM prayer_topic_comments WHERE topic_id = ? AND id = ? AND author_id = ?",
            id, commentId, account,
        )
        if (removed == 0) throw FeedFailure(HttpStatus.NOT_FOUND, "댓글을 찾을 수 없어요.")
    }

    @Transactional
    fun reactToComment(account: Long, topic: Long, comment: Long, reaction: AnswerReaction?): FeedComment {
        topics.requireVisible(account, topic)
        val exists = jdbc.query(
            "SELECT id FROM prayer_topic_comments WHERE id = ? AND topic_id = ? AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=prayer_topic_comments.author_id) AND author_id IN (SELECT id FROM visible_accounts) FOR SHARE",
            { _, _ -> true }, comment, topic,
        ).isNotEmpty()
        if (!exists) throw FeedFailure(HttpStatus.NOT_FOUND, "댓글을 찾을 수 없어요.")
        if (reaction != null) {
            jdbc.update(
                """
                INSERT INTO prayer_topic_comment_hearts (comment_id, account_id, reaction_code) VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE reaction_code = ?
                """.trimIndent(),
                comment, account, reaction.name, reaction.name,
            )
        } else {
            jdbc.update("DELETE FROM prayer_topic_comment_hearts WHERE comment_id = ? AND account_id = ?", comment, account)
        }
        return jdbc.query(
            "${commentSelect(account)} WHERE c.id = ?", commentMapper(account), account, comment,
        ).single()
    }

    private companion object {
        const val pageSize = 20
        fun commentSelect(account: Long) = """
            SELECT c.id, a.id AS author_id, IF(a.id IS NULL,'탈퇴한 회원입니다',c.body) AS body,
                c.created_at, COALESCE(a.nickname,'탈퇴한 회원') AS nickname, a.name, a.avatar_version,
                c.answer_id, pc.id AS parent_id, pa.nickname AS parent_author,
                ${AnswerReaction.entries.joinToString { "(SELECT COUNT(*) FROM prayer_topic_comment_hearts h WHERE h.comment_id = c.id AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=h.account_id) AND h.reaction_code = '${it.name}') AS count_${it.name}" }},
                (SELECT reaction_code FROM prayer_topic_comment_hearts h WHERE h.comment_id = c.id AND h.account_id = ?) AS my_reaction
            FROM prayer_topic_comments c LEFT JOIN visible_accounts a ON a.id = c.author_id AND a.withdrawal_requested_at IS NULL
            LEFT JOIN prayer_topic_comments pc ON pc.id = c.parent_id AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=pc.author_id)
            LEFT JOIN visible_accounts pa ON pa.id = pc.author_id AND pa.withdrawal_requested_at IS NULL
        """

        fun commentMapper(account: Long) = RowMapper { row, _ ->
            FeedComment(
                id = row.getString("id"),
                author = row.getString("nickname"),
                authorId = row.getString("author_id"),
                authorName = row.getString("name"),
                authorAvatarVersion = row.getString("avatar_version"),
                heartCount = row.getLong("count_HEART"),
                hearted = row.getString("my_reaction") == "HEART",
                myReaction = row.getString("my_reaction"),
                reactionCounts = AnswerReaction.entries.associate { it.name to row.getLong("count_${it.name}") },
                mine = row.getLong("author_id") == account,
                body = row.getString("body"),
                parentId = row.getString("parent_id"),
                answerId = row.getString("answer_id"),
                parentAuthor = row.getString("parent_author"),
                createdAt = row.getObject("created_at", LocalDateTime::class.java).toInstant(ZoneOffset.UTC).toString(),
            )
        }
    }
}
