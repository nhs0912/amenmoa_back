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
    fun convert(key: String, account: Long) = db.update(
        """UPDATE IGNORE growth_visits
           SET converted=UNHEX(SHA2(CONCAT('account:',?),256))
           WHERE visitor=UNHEX(SHA2(?,256)) AND converted IS NULL
             AND first_seen >= UTC_TIMESTAMP(6) - INTERVAL 7 DAY
             AND first_seen <= (SELECT created_at FROM accounts WHERE id=? AND withdrawal_requested_at IS NULL)
           ORDER BY first_seen DESC LIMIT 1""", account, key, account,
    )

    fun summary(start: LocalDate): Map<String, Long> {
        val since = start.atStartOfDay().minusHours(9)
        fun count(sql: String) = db.queryForObject(sql, Long::class.java, since) ?: 0L
        val result = db.query(
            "SELECT event_name,SUM(hits) FROM growth_counts WHERE day_key>=? GROUP BY event_name",
            { row, _ -> row.getString(1) to row.getLong(2) }, start,
        ).toMap().toMutableMap()
        result["visitors"] = count("SELECT COUNT(DISTINCT visitor) FROM growth_visits WHERE first_seen>=?")
        result["conversions"] = count("SELECT COUNT(converted) FROM growth_visits WHERE first_seen>=?")
        result["convertedBrowsers"] = count("SELECT COUNT(DISTINCT visitor) FROM growth_visits WHERE first_seen>=? AND converted IS NOT NULL")
        result["guestPeople"] = count("SELECT COUNT(DISTINCT guest) FROM guest_prayer_events WHERE finished_at>=?")
        result["guestCompleted"] = count("SELECT COUNT(*) FROM guest_prayer_events WHERE finished_at>=?")
        result["memberCompleted"] = count("SELECT COUNT(*) FROM prayer_records WHERE seconds>0 AND deleted_at IS NULL AND prayed_at>=?")
        return result
    }

    @Scheduled(fixedDelay = 86400000)
    fun purge() {
        db.update("DELETE FROM growth_visits WHERE first_seen<UTC_TIMESTAMP()-INTERVAL 37 DAY")
    }
}
