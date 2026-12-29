package com.moa.amenmoa.api.domain.growth

import java.time.LocalDate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Repository

@Repository
internal class GrowthRepository(private val db: JdbcTemplate) {
    fun hit(event: String) = db.update(
        """INSERT INTO growth_counts(day_key,event_name) VALUES (DATE(UTC_TIMESTAMP()+INTERVAL 9 HOUR),?)
           ON DUPLICATE KEY UPDATE hits=hits+1""", event,
    )

    fun visit(key: String) = db.update(
        """INSERT INTO growth_visits(visitor,day_key,first_seen)
           VALUES (UNHEX(SHA2(?,256)),DATE(UTC_TIMESTAMP()+INTERVAL 9 HOUR),UTC_TIMESTAMP(6))
           ON DUPLICATE KEY UPDATE first_seen=first_seen""", key,
    )

    // Attribute only to a logged-out visit preceding this account's creation.
    @org.springframework.transaction.annotation.Transactional
    fun convert(key: String, account: Long) {
        for (table in listOf("growth_visits", "growth_guest")) db.update(
        """UPDATE IGNORE $table
           SET converted=UNHEX(SHA2(CONCAT('account:',?),256))
           WHERE visitor=UNHEX(SHA2(?,256)) AND converted IS NULL
             AND first_seen >= UTC_TIMESTAMP(6) - INTERVAL 7 DAY
             AND first_seen <= (SELECT created_at FROM accounts WHERE id=? AND withdrawal_requested_at IS NULL)
           ORDER BY first_seen DESC LIMIT 1""", account, key, account,
        )
    }

    fun summary(
        start: LocalDate,
        end: LocalDate = LocalDate.now(java.time.ZoneOffset.ofHours(9)),
        rolling: Boolean = true,
    ): Map<String, Long> {
        val since = start.atStartOfDay().minusHours(9)
        val until = end.plusDays(1).atStartOfDay().minusHours(9)
        val today = LocalDate.now(java.time.ZoneOffset.ofHours(9))
        val browserSince = maxOf(since, today.minusDays(36).atStartOfDay().minusHours(9))
        fun count(sql: String, from: java.time.LocalDateTime = since) = db.queryForObject(sql, Long::class.java, from, until) ?: 0L
        val result = db.query(
            "SELECT event_name,SUM(hits) FROM growth_counts WHERE day_key>=? AND day_key<=? GROUP BY event_name",
            { row, _ -> row.getString(1) to row.getLong(2) }, start, end,
        ).toMap().toMutableMap()
        result["visitors"] = count("SELECT COUNT(DISTINCT visitor) FROM growth_visits WHERE first_seen>=? AND first_seen<?", browserSince)
        result["conversions"] = count("SELECT COUNT(converted) FROM growth_visits WHERE first_seen>=? AND first_seen<?", browserSince)
        result["convertedBrowsers"] = count("SELECT COUNT(DISTINCT visitor) FROM growth_visits WHERE first_seen>=? AND first_seen<? AND converted IS NOT NULL", browserSince)
        result["guestPeople"] = count("SELECT COUNT(DISTINCT guest) FROM guest_prayer_events WHERE finished_at>=? AND finished_at<?")
        result["guestCompleted"] = count("SELECT COUNT(*) FROM guest_prayer_events WHERE finished_at>=? AND finished_at<?")
        result["memberCompleted"] = count("SELECT COUNT(*) FROM prayer_records WHERE seconds>0 AND deleted_at IS NULL AND prayed_at>=? AND prayed_at<?")
        result["guestBrowsers"] = count("SELECT COUNT(DISTINCT visitor) FROM growth_guest WHERE first_seen>=? AND first_seen<?", browserSince)
        result["guestConverted"] = count("SELECT COUNT(DISTINCT visitor) FROM growth_guest WHERE first_seen>=? AND first_seen<? AND converted IS NOT NULL", browserSince)
        // Complete KST signup days only. Observe local days 1 through 7 inclusive.
        val cohortEnd = minOf(until, today.minusDays(7).atStartOfDay().minusHours(9))
        db.query(
            """SELECT COUNT(*), COALESCE(SUM(
                 EXISTS (SELECT 1 FROM auth_login_history h WHERE h.account_id=a.id AND h.outcome='SUCCESS'
                         AND h.occurred_at>=a.next_day AND h.occurred_at<a.next_day+INTERVAL 7 DAY)
                 OR EXISTS (SELECT 1 FROM prayer_records p WHERE p.account_id=a.id AND p.deleted_at IS NULL
                         AND p.seconds>0 AND p.prayed_at>=a.next_day AND p.prayed_at<a.next_day+INTERVAL 7 DAY)
               ),0)
               FROM (SELECT id, DATE(created_at+INTERVAL 9 HOUR)+INTERVAL 15 HOUR AS next_day
                     FROM accounts WHERE created_at>=? AND created_at<? AND withdrawal_requested_at IS NULL) a""",
            { row, _ ->
                result["eligible"] = row.getLong(1)
                result["returned"] = row.getLong(2)
            }, if (rolling) since.minusDays(7) else since, cohortEnd,
        )
        return result
    }

    @Scheduled(fixedDelay = 86400000)
    fun purge() {
        db.update("DELETE FROM growth_guest WHERE first_seen<UTC_TIMESTAMP()-INTERVAL 37 DAY")
        db.update("DELETE FROM growth_visits WHERE first_seen<UTC_TIMESTAMP()-INTERVAL 37 DAY")
    }
}
