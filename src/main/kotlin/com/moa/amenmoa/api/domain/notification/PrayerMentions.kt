package com.moa.amenmoa.api.domain.notification

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.service.normalizeNickname
import com.moa.amenmoa.api.domain.feed.FeedFailure
import com.moa.amenmoa.api.domain.prayer.PrayerTopics
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate

internal data class MentionDigestTopic(val topicId: String, val title: String, val participants: Long, val seconds: Long)
internal data class MentionDigest(val day: String, val topics: List<MentionDigestTopic>)

@Service
internal class PrayerMentions(
    private val jdbc: JdbcTemplate,
    private val namedJdbc: NamedParameterJdbcTemplate,
    private val notifications: PrayerNotifications,
    private val transactions: TransactionTemplate,
) {
    // Called within the post transaction, after audience and tags have been saved.
    fun sync(author: Long, topic: Long, title: String, body: String, tags: Collection<String>) {
        val keys = allowedKeys(jdbc, author, sequenceOf(title, body) + tags.asSequence())
        val recipients = if (keys.isEmpty()) emptySet() else namedJdbc.query(
            """
            SELECT a.id FROM visible_accounts a JOIN prayer_feed_topics t ON t.id = :topic
            WHERE a.nickname_key IN (:keys) AND a.id <> :author AND a.withdrawal_requested_at IS NULL
              AND (${PrayerTopics.accessFor("a.id")})
            """.trimIndent(),
            mapOf("topic" to topic, "author" to author, "keys" to keys),
            { row, _ -> row.getLong(1) },
        ).toSet()
        val previous = jdbc.query(
            "SELECT account_id FROM prayer_topic_mentions WHERE topic_id = ?",
            { row, _ -> row.getLong(1) }, topic,
        ).toSet()
        for (removed in previous - recipients) {
            jdbc.update("DELETE FROM prayer_topic_mentions WHERE topic_id = ? AND account_id = ?", topic, removed)
            jdbc.update(
                "DELETE FROM prayer_notifications WHERE kind IN ('MENTION', 'TAG_COMMENT', 'TAG_REACTION') AND topic_id = ? AND account_id = ?",
                topic, removed,
            )
        }
        for (recipient in recipients - previous) {
            jdbc.update(
                "INSERT INTO prayer_topic_mentions (topic_id, account_id, mentioned_at) VALUES (?, ?, UTC_TIMESTAMP(6))",
                topic, recipient,
            )
            notifications.mentionAdded(recipient, topic)
        }
    }

    @Scheduled(cron = "0 */5 6-23 * * *", zone = "Asia/Seoul")
    fun publishDailyDigests() = publishDigests(LocalDate.now(seoul).minusDays(1))

    fun publishDigests(day: LocalDate) {
        val from = day.atStartOfDay(seoul).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime()
        val until = day.plusDays(1).atStartOfDay(seoul).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime()
        val recipients = jdbc.query(
            """
            SELECT DISTINCT m.account_id FROM prayer_topic_mentions m
            JOIN visible_accounts a ON a.id = m.account_id AND a.withdrawal_requested_at IS NULL
            LEFT JOIN prayer_mention_digests d ON d.account_id = m.account_id AND d.prayer_day = ?
            WHERE m.mentioned_at >= ? AND m.mentioned_at < ? AND d.id IS NULL
            """.trimIndent(),
            { row, _ -> row.getLong(1) }, day, from, until,
        )
        for (recipient in recipients) transactions.executeWithoutResult {
            if (jdbc.update(
                    "INSERT IGNORE INTO prayer_mention_digests (account_id, prayer_day) VALUES (?, ?)",
                    recipient, day,
                ) != 1
            ) return@executeWithoutResult
            val digest = checkNotNull(jdbc.queryForObject(
                "SELECT id FROM prayer_mention_digests WHERE account_id = ? AND prayer_day = ?",
                Long::class.java, recipient, day,
            ))
            val topics = jdbc.update(
                """
                INSERT INTO prayer_mention_digest_topics (digest_id, topic_id, participants, prayer_seconds)
                SELECT ?, t.id, COUNT(DISTINCT r.account_id), COALESCE(SUM(r.seconds), 0)
                FROM prayer_topic_mentions m JOIN prayer_feed_topics t ON t.id = m.topic_id
                LEFT JOIN prayer_records r ON r.topic_id = t.id AND r.account_id <> m.account_id
                  AND r.seconds > 0 AND r.deleted_at IS NULL AND r.prayed_at >= ? AND r.prayed_at < ?
                WHERE m.account_id = ? AND m.mentioned_at >= ? AND m.mentioned_at < ?
                  AND (${PrayerTopics.accessFor("m.account_id")})
                GROUP BY t.id
                """.trimIndent(),
                digest, from, until, recipient, from, until,
            )
            if (topics > 0) notifications.mentionDigestAdded(recipient, digest)
        }
    }

    fun digest(account: Long, id: Long): MentionDigest {
        val day = jdbc.query(
            "SELECT prayer_day FROM prayer_mention_digests WHERE id = ? AND account_id = ?",
            { row, _ -> row.getObject(1, LocalDate::class.java) }, id, account,
        ).firstOrNull() ?: throw FeedFailure(HttpStatus.NOT_FOUND, "알림을 찾을 수 없어요.")
        return MentionDigest(day.toString(), jdbc.query(
            """
            SELECT t.id, t.title, i.participants, i.prayer_seconds
            FROM prayer_mention_digest_topics i
            JOIN prayer_mention_digests d ON d.id = i.digest_id
            JOIN prayer_feed_topics t ON t.id = i.topic_id
            JOIN prayer_topic_mentions m ON m.topic_id = t.id AND m.account_id = d.account_id
            WHERE t.reported_at IS NULL AND d.id = ? AND d.account_id = ? AND (${PrayerTopics.accessFor("d.account_id")})
            ORDER BY t.id DESC
            """.trimIndent(),
            { row, _ -> MentionDigestTopic(row.getString(1), row.getString(2), row.getLong(3), row.getLong(4)) },
            id, account,
        ))
    }

    companion object {
        fun allowedKeys(jdbc: JdbcTemplate, author: Long, texts: Sequence<String>): Set<String> {
            val keys = texts.flatMap { text ->
                mention.findAll(text).mapNotNull { match ->
                    try {
                        normalizeNickname(match.groupValues[1]).key
                    } catch (_: AccountException) {
                        null
                    }
                }
            }.toSet()
            if (keys.isNotEmpty() && NamedParameterJdbcTemplate(jdbc).queryForObject(
                    """SELECT COUNT(*) FROM blocked_pairs b JOIN accounts a ON a.id=b.other_id
                       WHERE b.viewer_id=:author AND a.nickname_key IN (:keys)""",
                    mapOf("author" to author, "keys" to keys), Long::class.java,
                ) != 0L) throw FeedFailure(HttpStatus.BAD_REQUEST, "태그할 수 없는 사용자가 있어요.")
            return keys
        }

        val seoul: ZoneId = ZoneId.of("Asia/Seoul")
        // Keep @ inside an email address from becoming a mention and exclude trailing sentence punctuation.
        val mention = Regex("""(?<![\p{L}\p{M}\p{N}_.@%+\-])@([\p{L}\p{M}\p{N}_-]+(?:\.[\p{L}\p{M}\p{N}_-]+)*)""")
    }
}
