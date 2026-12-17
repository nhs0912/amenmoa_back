package com.moa.amenmoa.api.domain.feed

import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime
import java.time.ZoneOffset

internal data class FeedComment(
    val id: String,
    val author: String,
    val authorId: String,
    val authorName: String?,
    val authorAvatarVersion: String?,
    val heartCount: Long,
    val hearted: Boolean,
    val mine: Boolean,
    val body: String,
    val createdAt: String,
    val parentId: String?,
    val parentAuthor: String?,
)

internal data class FeedCommentPage(val items: List<FeedComment>, val nextBefore: String?)

@Service
internal class PrayerTopicInteractions(
    private val jdbc: JdbcTemplate,
    private val topics: PrayerTopics,
    private val notifications: PrayerNotifications,
) {
    @Transactional
    fun react(account: Long, id: Long, code: String?): FeedTopic {
        topics.requireVisible(account, id)
        if (code == null) {
            jdbc.update("DELETE FROM prayer_topic_reactions WHERE topic_id = ? AND account_id = ?", id, account)
        } else {
            val enabled = jdbc.query(
                "SELECT code FROM prayer_reaction_types WHERE code = ? AND enabled = TRUE FOR SHARE",
                { _, _ -> true }, code,
            ).isNotEmpty()
            if (!enabled) throw FeedFailure(HttpStatus.BAD_REQUEST, "사용할 수 없는 반응이에요.")
            val inserted = jdbc.update(
                "INSERT IGNORE INTO prayer_topic_reactions (topic_id, account_id, reaction_code) VALUES (?, ?, ?)",
                id, account, code,
            )
            val changed = inserted != 0 || jdbc.update(
                "UPDATE prayer_topic_reactions SET reaction_code = ? WHERE topic_id = ? AND account_id = ? AND reaction_code <> ?",
                code, id, account, code,
            ) != 0
            if (changed && code == "HEART") notifications.topicHeartAdded(account, id)
        }
        return topics.byId(account, id)
    }

    @Transactional
    fun repost(account: Long, id: Long, enabled: Boolean): FeedTopic {
        val visibility = topics.requireVisible(account, id)
        if (enabled && (visibility == TopicVisibility.PRIVATE || visibility == TopicVisibility.FRIENDS)) {
            throw FeedFailure(HttpStatus.FORBIDDEN, "비공개 또는 지정한 친구만 보는 기도제목은 리포스트할 수 없어요.")
        }
        updateTopicLink(TopicLink.REPOST, account, id, enabled)
        return topics.byId(account, id)
    }

    @Transactional
    fun bookmark(account: Long, id: Long, enabled: Boolean): FeedTopic {
        topics.requireVisible(account, id)
        updateTopicLink(TopicLink.BOOKMARK, account, id, enabled)
        return topics.byId(account, id)
    }

    @Transactional(readOnly = true)
    fun comments(account: Long, id: Long, before: Long?): FeedCommentPage {
        topics.requireReadable(account, id)
        val rows = jdbc.query(
            """
            $commentSelect
            WHERE c.topic_id = ? AND c.id < ? ORDER BY c.id DESC LIMIT ?
            """.trimIndent(),
            commentMapper(account), account, id, before ?: Long.MAX_VALUE, pageSize + 1,
        )
        val page = rows.take(pageSize)
        return FeedCommentPage(page, if (rows.size > pageSize) page.last().id else null)
    }

    @Transactional
    fun addComment(account: Long, id: Long, request: NewComment): FeedComment {
        topics.requireVisible(account, id, commenting = true)
        val body = request.body.trim()
        if (body.codePointCount(0, body.length) !in 1..1000) {
            throw FeedFailure(HttpStatus.BAD_REQUEST, "댓글은 1~1000자로 입력해 주세요.")
        }
        val key = request.requestId.toString()
        val existing = jdbc.query(
            "$commentSelect WHERE c.topic_id = ? AND c.author_id = ? AND c.request_id = ?",
            commentMapper(account), account, id, account, key,
        ).firstOrNull()
        if (existing != null) return existing
        request.parentId?.let { parent ->
            val valid = jdbc.query(
                "SELECT id FROM prayer_topic_comments WHERE id = ? AND topic_id = ? AND parent_id IS NULL FOR SHARE",
                { _, _ -> true }, parent, id,
            ).isNotEmpty()
            if (!valid) throw FeedFailure(HttpStatus.NOT_FOUND, "답글을 달 댓글을 찾을 수 없어요.")
        }
        jdbc.update(
            """
            INSERT INTO prayer_topic_comments (topic_id, author_id, request_id, body, parent_id, created_at)
            VALUES (?, ?, ?, ?, ?, UTC_TIMESTAMP(6)) ON DUPLICATE KEY UPDATE id = id
            """.trimIndent(),
            id, account, key, body, request.parentId,
        )
        val saved = jdbc.query(
            "$commentSelect WHERE c.topic_id = ? AND c.author_id = ? AND c.request_id = ?",
            commentMapper(account), account, id, account, key,
        ).single()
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
    fun setCommentHeart(account: Long, topic: Long, comment: Long, enabled: Boolean): FeedComment {
        topics.requireVisible(account, topic)
        val exists = jdbc.query(
            "SELECT id FROM prayer_topic_comments WHERE id = ? AND topic_id = ? FOR SHARE",
            { _, _ -> true }, comment, topic,
        ).isNotEmpty()
        if (!exists) throw FeedFailure(HttpStatus.NOT_FOUND, "댓글을 찾을 수 없어요.")
        if (enabled) {
            jdbc.update(
                """
                INSERT INTO prayer_topic_comment_hearts (comment_id, account_id) VALUES (?, ?)
                ON DUPLICATE KEY UPDATE account_id = account_id
                """.trimIndent(),
                comment, account,
            )
        } else {
            jdbc.update("DELETE FROM prayer_topic_comment_hearts WHERE comment_id = ? AND account_id = ?", comment, account)
        }
        return jdbc.query(
            "$commentSelect WHERE c.id = ?", commentMapper(account), account, comment,
        ).single()
    }

    private fun updateTopicLink(link: TopicLink, account: Long, id: Long, enabled: Boolean) {
        val table = link.table
        if (enabled) {
            jdbc.update(
                "INSERT INTO $table (topic_id, account_id) VALUES (?, ?) ON DUPLICATE KEY UPDATE account_id = account_id",
                id, account,
            )
        } else {
            jdbc.update("DELETE FROM $table WHERE topic_id = ? AND account_id = ?", id, account)
        }
    }

    private enum class TopicLink(val table: String) {
        REPOST("prayer_topic_reposts"),
        BOOKMARK("prayer_topic_bookmarks"),
    }

    private companion object {
        const val pageSize = 20
        const val commentSelect = """
            SELECT c.id, c.author_id, c.body, c.created_at, a.nickname, a.name, a.avatar_version,
                c.parent_id, pa.nickname AS parent_author,
                (SELECT COUNT(*) FROM prayer_topic_comment_hearts h WHERE h.comment_id = c.id) AS heart_count,
                EXISTS (SELECT 1 FROM prayer_topic_comment_hearts h WHERE h.comment_id = c.id AND h.account_id = ?) AS hearted
            FROM prayer_topic_comments c JOIN accounts a ON a.id = c.author_id
            LEFT JOIN prayer_topic_comments pc ON pc.id = c.parent_id
            LEFT JOIN accounts pa ON pa.id = pc.author_id
        """

        fun commentMapper(account: Long) = RowMapper { row, _ ->
            FeedComment(
                id = row.getString("id"),
                author = row.getString("nickname"),
                authorId = row.getString("author_id"),
                authorName = row.getString("name"),
                authorAvatarVersion = row.getString("avatar_version"),
                heartCount = row.getLong("heart_count"),
                hearted = row.getBoolean("hearted"),
                mine = row.getLong("author_id") == account,
                body = row.getString("body"),
                parentId = row.getString("parent_id"),
                parentAuthor = row.getString("parent_author"),
                createdAt = row.getObject("created_at", LocalDateTime::class.java).toInstant(ZoneOffset.UTC).toString(),
            )
        }
    }
}
