package com.moa.amenmoa.api.domain.guest.repository

import java.util.UUID
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

internal data class GuestTopic(val id: Long, val title: String, val body: String)

@Repository
internal class GuestPrayerRepository(private val jdbc: JdbcTemplate) {

    fun topic(token: String, lock: Boolean): GuestTopic? {
        val sql = """
            SELECT t.id, t.title, t.body FROM prayer_feed_topics t JOIN visible_accounts a ON a.id = t.author_id
            WHERE t.reported_at IS NULL AND t.share_token = ? AND t.visibility <> 'GROUP' AND t.shared_until > UTC_TIMESTAMP(6) AND a.withdrawal_requested_at IS NULL
        """.trimIndent()
        return jdbc.query(sql + if (lock) " FOR SHARE" else "", { row, _ ->
            GuestTopic(row.getLong("id"), row.getString("title"), row.getString("body").toString())
        }, token).singleOrNull()
    }

    fun start(id: Long, guest: UUID, session: String) {
        jdbc.update(
            """
            INSERT INTO guest_prayers (topic_id, guest, session_id, started_at)
            VALUES (?, ?, ?, UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE session_id = ?, started_at = UTC_TIMESTAMP(6), last_seconds = NULL
            """.trimIndent(),
            id, guest.toString(), session, session,
        )
    }

    fun finish(id: Long, guest: UUID, session: UUID, seconds: Int, visitor: UUID? = null): Number? {
        val keys = arrayOf<Any>(id, guest.toString(), session.toString())
        // A retry after a lost response must return the original duration.
        val recorded = jdbc.update(
            """
            UPDATE guest_prayers SET total_seconds = total_seconds + ?, last_seconds = ?
            WHERE topic_id = ? AND guest = ? AND session_id = ? AND last_seconds IS NULL
              AND TIMESTAMPDIFF(SECOND, started_at, UTC_TIMESTAMP(6)) >= ?
            """.trimIndent(),
            seconds, seconds, *keys, seconds,
        )
        if (recorded == 1) {
            jdbc.update("""INSERT INTO guest_prayer_events(topic_id,guest,seconds,finished_at)
                VALUES (?,?,?,UTC_TIMESTAMP(6))""", id, guest.toString(), seconds)
            if (visitor != null) jdbc.update(
                """INSERT INTO growth_guest(visitor,day_key,first_seen)
                   VALUES (UNHEX(SHA2(?,256)),DATE(UTC_TIMESTAMP()+INTERVAL 9 HOUR),UTC_TIMESTAMP(6))
                   ON DUPLICATE KEY UPDATE first_seen=first_seen""", visitor.toString(),
            )
        }
        return jdbc.queryForList(
            "SELECT last_seconds FROM guest_prayers WHERE topic_id = ? AND guest = ? AND session_id = ?",
            *keys,
        ).singleOrNull()?.get("last_seconds") as? Number
    }
}
