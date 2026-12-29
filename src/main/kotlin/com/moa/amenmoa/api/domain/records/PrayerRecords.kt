package com.moa.amenmoa.api.domain.records

import com.moa.amenmoa.api.domain.feed.FeedFailure
import com.moa.amenmoa.api.domain.feed.PrayerActivity
import com.moa.amenmoa.api.domain.notification.PrayerNotifications
import com.moa.amenmoa.api.domain.prayer.PrayerTopics
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException

internal data class PrayerRecord(
    val id: String,
    val title: String,
    val seconds: Int?,
    val date: String,
    val note: String,
    val kind: String,
    val topicId: Long? = null,
    val topicAuthor: String? = null,
    val startedAt: String? = null,
)

@Service
internal class PrayerRecords(
    private val jdbc: JdbcTemplate,
    private val topics: PrayerTopics,
    private val activity: PrayerActivity,
    private val notifications: PrayerNotifications,
) {
    fun list(account: Long): List<PrayerRecord> = jdbc.query(
        """
        SELECT r.entry_id, CASE WHEN r.topic_id IS NOT NULL AND t.id IS NULL THEN '기도'
            WHEN t.reported_at IS NOT NULL THEN '신고 처리된 기도문입니다' ELSE r.title END AS title, r.seconds, r.prayed_at, r.note, r.kind, r.started_at,
            t.id AS topic_id, a.nickname AS topic_author
        FROM prayer_records r
        LEFT JOIN prayer_feed_topics t ON t.id = r.topic_id AND (${PrayerTopics.accessFor("r.account_id")})
        LEFT JOIN visible_accounts a ON a.id = t.author_id
        WHERE r.account_id = ? AND r.deleted_at IS NULL
        ORDER BY r.prayed_at DESC, r.entry_id DESC
        """.trimIndent(),
        { row, _ ->
            PrayerRecord(
                id = row.getString("entry_id"),
                title = row.getString("title"),
                seconds = row.getInt("seconds"),
                date = row.getObject("prayed_at", LocalDateTime::class.java).toInstant(ZoneOffset.UTC).toString(),
                note = row.getString("note"),
                kind = row.getString("kind"),
                topicId = row.getObject("topic_id", java.lang.Long::class.java)?.toLong(),
                topicAuthor = row.getString("topic_author"),
                startedAt = row.getObject("started_at", LocalDateTime::class.java)?.toInstant(ZoneOffset.UTC)?.toString(),
            )
        },
        account,
    )

    @Transactional
    fun add(account: Long, record: PrayerRecord) {
        val topicId = record.topicId
        val values = parameters(account, record, topicId)
        val goal = activity.lockGoal(account)
        if (topicId != null) {
            try {
                topics.requireVisible(account, topicId)
            } catch (error: FeedFailure) {
                throw ResponseStatusException(error.status, error.message)
            }
        }
        val exists = (goal != null || topicId != null) && jdbc.query(
            "SELECT 1 FROM prayer_records WHERE account_id = ? AND entry_id = ?",
            { _, _ -> true }, account, record.id,
        ).isNotEmpty()
        jdbc.update(insertRecord, *values)
        if (!exists) {
            if (goal != null) activity.recordSaved(account, record.id, goal)
            if (topicId != null && (record.seconds ?: 0) > 0) {
                notifications.topicTimerFinished(account, topicId, record.id, record.seconds!!)
            }
        }
    }

    @Transactional
    fun importLegacy(account: Long, records: List<PrayerRecord?>) {
        if (records.size > 100) invalid("한 번에 기도 기록을 100개까지 가져올 수 있어요.")
        // Consistent key order avoids opposing lock acquisition during imports from different devices.
        val rows = records.map { it ?: invalid("가져올 기도 기록을 확인해 주세요.") }
            .sortedBy { it.id }
            .map { parameters(account, it) }
        jdbc.batchUpdate(insertRecord, rows)
    }

    fun delete(account: Long, id: String) {
        validateId(id)
        // Preserve the ID only so retries and imports from an older device cannot restore deleted content.
        jdbc.update(
            """
            INSERT INTO prayer_records (account_id, entry_id, deleted_at)
            VALUES (?, ?, UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE
                deleted_at = COALESCE(deleted_at, UTC_TIMESTAMP(6)),
                title = NULL, seconds = NULL, prayed_at = NULL, note = NULL, kind = NULL, topic_id = NULL, started_at = NULL
            """.trimIndent(),
            account, id,
        )
    }

    private fun parameters(account: Long, record: PrayerRecord, topicId: Long? = null): Array<Any?> {
        validateId(record.id)
        if (record.title.isBlank() || record.title.length > 10_000) invalid("기도 제목을 확인해 주세요.")
        val seconds = record.seconds?.takeIf { it >= 0 } ?: invalid("기도 시간을 확인해 주세요.")
        if (record.note.length > 50_000) invalid("기도 메모를 확인해 주세요.")
        if (record.kind.isBlank() || record.kind.length > 64) invalid("기도 종류를 확인해 주세요.")
        val date = try {
            Instant.parse(record.date)
        } catch (_: DateTimeException) {
            invalid("기도 날짜를 확인해 주세요.")
        }
        if (date < earliestDate || date >= endOfDateRange) invalid("기도 날짜를 확인해 주세요.")
        val startedAt = record.startedAt?.let {
            val instant = try {
                Instant.parse(it)
            } catch (_: DateTimeException) {
                invalid("기도 시작 시간을 확인해 주세요.")
            }
            if (instant < earliestDate || instant > date) invalid("기도 시작 시간을 확인해 주세요.")
            LocalDateTime.ofInstant(instant, ZoneOffset.UTC)
        }
        return arrayOf(
            account, record.id, record.title, seconds,
            LocalDateTime.ofInstant(date, ZoneOffset.UTC), record.note, record.kind, topicId, startedAt,
        )
    }

    private fun validateId(id: String) {
        if (!recordId.matches(id)) invalid("기도 기록 ID를 확인해 주세요.")
    }

    private fun invalid(message: String): Nothing = throw ResponseStatusException(HttpStatus.BAD_REQUEST, message)

    private companion object {
        val recordId = Regex("[A-Za-z0-9_-]{1,64}")
        val earliestDate: Instant = Instant.parse("1000-01-01T00:00:00Z")
        val endOfDateRange: Instant = Instant.parse("+10000-01-01T00:00:00Z")
        const val insertRecord = """
            INSERT INTO prayer_records (account_id, entry_id, title, seconds, prayed_at, note, kind, topic_id, started_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE entry_id = prayer_records.entry_id
        """
    }
}
