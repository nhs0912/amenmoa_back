package com.moa.amenmoa.api.domain.notification

import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate

@Service
internal class PrayerAnswerReminders(
    private val db: JdbcTemplate,
    private val notifications: PrayerNotifications,
    private val transactions: TransactionTemplate,
    @Value("\${PRAYER_ANSWER_REMINDERS_ENABLED:false}") private val enabled: Boolean,
) {
    @Scheduled(cron = "0 0 11 * * *", zone = "Asia/Seoul")
    fun scheduled() {
        if (enabled) runBatch()
    }

    // One reminder per topic. The separate account clock also survives deleting the topic.
    fun runBatch() {
        val candidates = db.query(
            """SELECT t.author_id, MIN(t.id) FROM prayer_feed_topics t
               JOIN accounts a ON a.id=t.author_id
               LEFT JOIN prayer_reminder_schedule s ON s.account_id=t.author_id
               WHERE $eligible AND (s.last_sent_at IS NULL OR s.last_sent_at<=UTC_TIMESTAMP(6)-INTERVAL 7 DAY)
               GROUP BY t.author_id ORDER BY MIN(t.id) LIMIT 250""",
            { row, _ -> row.getLong(1) to row.getLong(2) },
        )
        for ((author, topic) in candidates) transactions.executeWithoutResult {
            db.update("INSERT IGNORE INTO prayer_reminder_schedule(account_id) VALUES (?)", author)
            // Serialize competing scheduler nodes before rechecking the answer and topic.
            val due = db.queryForObject(
                """SELECT last_sent_at IS NULL OR last_sent_at<=UTC_TIMESTAMP(6)-INTERVAL 7 DAY
                   FROM prayer_reminder_schedule WHERE account_id=? FOR UPDATE""", Boolean::class.java, author,
            )
            if (due != true) return@executeWithoutResult
            val current = db.query(
                """SELECT t.id FROM prayer_feed_topics t JOIN accounts a ON a.id=t.author_id
                   WHERE t.id=? AND t.author_id=? AND $eligible FOR UPDATE""",
                { row, _ -> row.getLong(1) }, topic, author,
            )
            if (current.isEmpty()) return@executeWithoutResult
            db.update(
                """INSERT INTO prayer_notifications(account_id,kind,target_id,topic_id,created_at)
                   VALUES (?, 'ANSWER_REMINDER', ?, ?, UTC_TIMESTAMP(6))""", author, topic, topic,
            )
            notifications.queueDelivery(author, NotificationKind.ANSWER_REMINDER, topic)
            db.update("UPDATE prayer_reminder_schedule SET last_sent_at=UTC_TIMESTAMP(6) WHERE account_id=?", author)
        }
    }

    private val eligible = """
        a.member_status='ACTIVE' AND a.withdrawal_requested_at IS NULL AND t.reported_at IS NULL
        AND t.created_at<=UTC_TIMESTAMP(6)-INTERVAL 14 DAY
        AND NOT EXISTS (SELECT 1 FROM prayer_topic_answers pa WHERE pa.topic_id=t.id)
        AND NOT EXISTS (SELECT 1 FROM hidden_topics h WHERE h.viewer_id=t.author_id AND h.topic_id=t.id)
        AND NOT EXISTS (SELECT 1 FROM prayer_notifications n
            WHERE n.account_id=t.author_id AND n.kind='ANSWER_REMINDER' AND n.target_id=t.id)
    """.trimIndent()
}
