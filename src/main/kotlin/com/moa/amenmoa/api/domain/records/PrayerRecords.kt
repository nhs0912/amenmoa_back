package com.moa.amenmoa.api.domain.records

import com.moa.amenmoa.api.domain.feed.FeedFailure
import com.moa.amenmoa.api.domain.feed.PrayerTopics
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

internal data class PrayerRecord(
    val id: String,
    val title: String,
    val seconds: Int?,
    val date: String,
    val note: String,
    val kind: String,
    val topicId: Long? = null,
)

@Service
internal class PrayerRecords(private val jdbc: JdbcTemplate, private val topics: PrayerTopics) {
    fun list(account: Long): List<PrayerRecord> = jdbc.query(
        """
        SELECT entry_id, title, seconds, prayed_at, note, kind
        FROM prayer_records
        WHERE account_id = ? AND deleted_at IS NULL
        ORDER BY prayed_at DESC, entry_id DESC
        """.trimIndent(),
        { row, _ ->
            PrayerRecord(
                id = row.getString("entry_id"),
                title = row.getString("title"),
                seconds = row.getInt("seconds"),
                date = row.getObject("prayed_at", LocalDateTime::class.java).toInstant(ZoneOffset.UTC).toString(),
                note = row.getString("note"),
                kind = row.getString("kind"),
            )
        },
        account,
    )

    @Transactional
    fun add(account: Long, record: PrayerRecord) {
        val topicId = record.topicId
        val values = parameters(account, record, topicId)
        if (topicId != null) {
            try {
                topics.requireVisible(account, topicId)
            } catch (error: FeedFailure) {
                throw ResponseStatusException(error.status, error.message)
            }
        }
        jdbc.update(insertRecord, *values)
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
                title = NULL, seconds = NULL, prayed_at = NULL, note = NULL, kind = NULL, topic_id = NULL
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
        return arrayOf(
            account, record.id, record.title, seconds,
            LocalDateTime.ofInstant(date, ZoneOffset.UTC), record.note, record.kind, topicId,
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
            INSERT INTO prayer_records (account_id, entry_id, title, seconds, prayed_at, note, kind, topic_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE entry_id = prayer_records.entry_id
        """
    }
}
