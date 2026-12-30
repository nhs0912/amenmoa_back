package com.moa.amenmoa.api.domain.prayer

import com.moa.amenmoa.api.domain.notification.PrayerMentions
import com.moa.amenmoa.api.domain.feed.FeedFailure
import com.moa.amenmoa.api.domain.notification.PrayerNotifications
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import com.moa.amenmoa.api.domain.feed.attachPhotos
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

internal data class NewPrayerAnswer(val requestId: UUID, val body: String, val photoIds: List<UUID>? = null)
internal data class EditPrayerAnswer(val body: String, val photoIds: List<UUID>? = null)
internal enum class AnswerReaction { HEART, PRAY, PRAISE }
internal data class PrayerAnswer(
    val id: String, val body: String, val createdAt: String,
    val commentCount: Long, val myReaction: String?, val reactionCounts: Map<String, Long>,
    val photoIds: List<String>,
)

@Service
internal class PrayerAnswers(
    private val jdbc: JdbcTemplate,
    private val topics: PrayerTopics,
    private val notifications: PrayerNotifications,
) {
    @Transactional
    fun list(account: Long, topic: Long, before: Long?, focus: Long?): List<PrayerAnswer> {
        topics.requireVisible(account, topic)
        return jdbc.query(
            """SELECT a.id, a.body, a.created_at,
                  (SELECT GROUP_CONCAT(p.photo_id ORDER BY p.position) FROM topic_photos p
                   WHERE p.answer_id=a.id AND p.ready) AS photos,
                  (SELECT COUNT(*) FROM prayer_topic_comments c WHERE c.answer_id = a.id AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=c.author_id)) AS comment_count,
                  (SELECT reaction FROM prayer_answer_reactions r WHERE r.answer_id = a.id AND r.account_id = ?) AS mine,
                  ${AnswerReaction.entries.joinToString { "(SELECT COUNT(*) FROM prayer_answer_reactions r WHERE r.answer_id = a.id AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=r.account_id) AND r.reaction = '${it.name}') AS count_${it.name}" }}
               FROM prayer_topic_answers a
               WHERE topic_id = ? AND id < ? AND (? IS NULL OR id = ?)
               ORDER BY id DESC LIMIT 20""",
            { row, _ ->
                PrayerAnswer(row.getString("id"), row.getString("body"),
                    row.getObject("created_at", LocalDateTime::class.java).toInstant(ZoneOffset.UTC).toString(),
                    row.getLong("comment_count"), row.getString("mine"),
                    AnswerReaction.entries.associate { it.name to row.getLong("count_${it.name}") },
                    row.getString("photos")?.split(",").orEmpty(),
                )
            }, account, topic, before ?: Long.MAX_VALUE, focus, focus,
        )
    }

    @Transactional
    fun update(account: Long, topic: Long, answer: Long, body: String, photoIds: List<UUID>? = null): PrayerAnswer {
        topics.requireVisible(account, topic)
        val text = body.trim()
        if (text.length !in 1..2000) throw FeedFailure(HttpStatus.BAD_REQUEST, "기도 응답은 1~2000자로 작성해 주세요.")
        PrayerMentions.allowedKeys(jdbc, account, sequenceOf(text))
        val updated = jdbc.update(
            "UPDATE prayer_topic_answers a JOIN prayer_feed_topics t ON t.id = a.topic_id SET a.body = ? WHERE t.id = ? AND a.id = ? AND t.author_id = ?",
            text, topic, answer, account,
        )
        if (updated == 0) topics.requireAnswer(topic, answer).also {
            throw FeedFailure(HttpStatus.NOT_FOUND, "기도 응답을 찾을 수 없어요.")
        }
        photoIds?.let { jdbc.attachPhotos(account, answer, it, answer = true) }
        return list(account, topic, null, answer).single()
    }

    @Transactional
    fun react(account: Long, topic: Long, answer: Long, reaction: AnswerReaction?): PrayerAnswer {
        topics.requireVisible(account, topic)
        topics.requireAnswer(topic, answer)
        if (reaction == null) {
            jdbc.update("DELETE FROM prayer_answer_reactions WHERE answer_id = ? AND account_id = ?", answer, account)
        } else {
            jdbc.update(
                """INSERT INTO prayer_answer_reactions (answer_id, account_id, reaction)
                   VALUES (?, ?, ?) ON DUPLICATE KEY UPDATE reaction = ?""",
                answer, account, reaction.name, reaction.name,
            )
        }
        return list(account, topic, null, answer).single()
    }

    @Transactional
    fun publish(account: Long, topic: Long, request: NewPrayerAnswer): PrayerAnswer {
        val body = request.body.trim()
        if (body.length !in 1..2000) throw FeedFailure(HttpStatus.BAD_REQUEST, "기도 응답은 1~2000자로 작성해 주세요.")
        val owner = jdbc.query(
            "SELECT author_id FROM prayer_feed_topics WHERE id = ? FOR UPDATE",
            { row, _ -> row.getLong(1) }, topic,
        ).firstOrNull()
        if (owner != account) throw FeedFailure(HttpStatus.NOT_FOUND, "기도제목을 찾을 수 없어요.")
        PrayerMentions.allowedKeys(jdbc, account, sequenceOf(body))
        val key = request.requestId.toString()
        val existing = jdbc.query(
            "SELECT id FROM prayer_topic_answers WHERE topic_id = ? AND request_id = ?",
            { row, _ -> row.getLong(1) }, topic, key,
        ).firstOrNull()
        val id = existing ?: run {
            jdbc.update(
                "INSERT INTO prayer_topic_answers (topic_id, request_id, body, created_at) VALUES (?, ?, ?, UTC_TIMESTAMP(6))",
                topic, key, body,
            )
            val created = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long::class.java)!!
            request.photoIds?.let { jdbc.attachPhotos(account, created, it, answer = true) }
            notifications.answerAdded(topic, created)
            created
        }
        val answer = list(account, topic, null, id).single()
        if (answer.body != body || answer.photoIds != request.photoIds.orEmpty().map { it.toString() }) throw FeedFailure(HttpStatus.CONFLICT, "이미 사용한 요청이에요.")
        return answer
    }
}
