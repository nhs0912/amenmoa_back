package com.moa.amenmoa.api.domain.feed

import com.moa.amenmoa.api.domain.notification.PrayerNotifications
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

internal data class ActivityGoal(val minutes: Int, val offsetMinutes: Int, val preserveMinutes: Boolean = false)
internal data class ActivitySharing(val recipients: List<String> = emptyList(), val shareCalendar: Boolean = true)
internal data class ActivitySharingUpdate(val recipients: List<String>, val shareCalendar: Boolean, val goal: ActivityGoal)
internal data class PrayerCalendarDay(val seconds: Long, val goalMinutes: Int?)
internal data class SharedPrayerCalendar(
    val days: List<String>,
    val currentStreak: Int,
    val longestStreak: Int,
    val today: String,
    val daily: Map<String, PrayerCalendarDay>,
    val goalHistory: Map<String, Int>,
)

@Service
internal class PrayerActivity(private val jdbc: JdbcTemplate, private val notifications: PrayerNotifications) {
    fun settings(account: Long): ActivitySharing = ActivitySharing(
        jdbc.query(
            """
            SELECT r.recipient_id FROM prayer_goal_recipients r
            JOIN prayer_follows f ON f.follower_id = r.recipient_id AND f.followed_id = r.account_id
            WHERE r.account_id = ? ORDER BY r.recipient_id
            """.trimIndent(), { row, _ -> row.getString(1) }, account,
        ),
        jdbc.query("SELECT share_calendar FROM prayer_activity_settings WHERE account_id = ?",
            { row, _ -> row.getBoolean(1) }, account).firstOrNull() ?: true,
    )

    @Transactional(readOnly = true)
    fun goal(account: Long): Map<String, Any> {
        val current = jdbc.query(
            "SELECT goal_minutes FROM prayer_activity_settings WHERE account_id = ?",
            { row, _ -> row.getInt(1) }, account,
        ).firstOrNull()
        val history = goalHistory(account)
        return mapOf(
            "minutes" to (current ?: history.values.lastOrNull() ?: 0),
            "history" to history.mapKeys { it.key.toString() },
        )
    }

    private fun goalHistory(account: Long) = jdbc.query(
        "SELECT effective_day, goal_minutes FROM prayer_daily_goals WHERE account_id = ? ORDER BY effective_day",
        { row, _ -> row.getObject(1, LocalDate::class.java) to row.getInt(2) }, account,
    ).toMap().toSortedMap()

    @Transactional
    fun saveSharing(account: Long, request: ActivitySharingUpdate): ActivitySharing {
        if (request.recipients.size > 2000) throw FeedFailure(HttpStatus.BAD_REQUEST, "알림 받을 팔로워를 확인해 주세요.")
        val recipients = request.recipients.map {
            it.toLongOrNull() ?: throw FeedFailure(HttpStatus.BAD_REQUEST, "알림 받을 팔로워를 확인해 주세요.")
        }.distinct()
        if (request.goal.preserveMinutes) {
            jdbc.update(
                """INSERT IGNORE INTO prayer_activity_settings (account_id, goal_minutes, utc_offset_minutes)
                   VALUES (?, COALESCE((SELECT goal_minutes FROM prayer_daily_goals WHERE account_id = ?
                       ORDER BY effective_day DESC LIMIT 1), 0), ?)""",
                account, account, request.goal.offsetMinutes.coerceIn(-720, 840),
            )
        } else {
            saveGoal(account, request.goal)
        }
        jdbc.update("UPDATE prayer_activity_settings SET share_calendar = ? WHERE account_id = ?", request.shareCalendar, account)
        jdbc.update("DELETE FROM prayer_goal_recipients WHERE account_id = ?", account)
        if (recipients.isNotEmpty()) jdbc.batchUpdate(
            """
            INSERT INTO prayer_goal_recipients (account_id, recipient_id)
            SELECT followed_id, follower_id FROM prayer_follows WHERE followed_id = ? AND follower_id = ?
            """.trimIndent(), recipients.map { arrayOf<Any>(account, it) },
        )
        return settings(account)
    }

    @Transactional
    fun saveGoal(account: Long, goal: ActivityGoal) {
        if (goal.minutes !in 0..1440 || goal.offsetMinutes !in -720..840) {
            throw FeedFailure(HttpStatus.BAD_REQUEST, "하루 기도 목표를 확인해 주세요.")
        }
        if (goal.preserveMinutes) {
            jdbc.update("UPDATE prayer_activity_settings SET utc_offset_minutes = ? WHERE account_id = ?",
                goal.offsetMinutes, account)
            return
        }
        jdbc.update(
            """
            INSERT INTO prayer_activity_settings (account_id, goal_minutes, utc_offset_minutes)
            VALUES (?, ?, ?) AS incoming ON DUPLICATE KEY UPDATE
                goal_minutes = incoming.goal_minutes, utc_offset_minutes = incoming.utc_offset_minutes
            """.trimIndent(), account, goal.minutes, goal.offsetMinutes,
        )
        jdbc.update(
            """
            INSERT INTO prayer_daily_goals (account_id, effective_day, goal_minutes)
            VALUES (?, ?, ?) AS incoming ON DUPLICATE KEY UPDATE goal_minutes = incoming.goal_minutes
            """.trimIndent(), account, LocalDate.now(ZoneOffset.ofTotalSeconds(goal.offsetMinutes * 60)), goal.minutes,
        )
    }

    fun importGoalHistory(account: Long, history: Map<String, Int>) {
        if (history.size > 5000) invalidHistory()
        val latest = LocalDate.now(ZoneOffset.ofHours(14))
        val entries = history.map { (key, minutes) ->
            val day = runCatching { LocalDate.parse(key) }.getOrElse { invalidHistory() }
            if (day.year < 2000 || day > latest || minutes !in 0..1440) invalidHistory()
            arrayOf<Any>(account, day, minutes)
        }
        if (entries.isNotEmpty()) jdbc.batchUpdate(
            "INSERT IGNORE INTO prayer_daily_goals (account_id, effective_day, goal_minutes) VALUES (?, ?, ?)",
            entries,
        )
    }

    private fun invalidHistory(): Nothing =
        throw FeedFailure(HttpStatus.BAD_REQUEST, "하루 기도 목표를 확인해 주세요.")

    fun lockGoal(account: Long): ActivityGoal? = jdbc.query(
        "SELECT goal_minutes, utc_offset_minutes FROM prayer_activity_settings WHERE account_id = ? AND goal_minutes > 0 FOR UPDATE",
        { row, _ -> ActivityGoal(row.getInt(1), row.getInt(2)) }, account,
    ).firstOrNull()

    fun recordSaved(account: Long, entry: String, goal: ActivityGoal) {
        val offset = ZoneOffset.ofTotalSeconds(goal.offsetMinutes * 60)
        val today = LocalDate.now(offset)
        fun midnight(day: LocalDate) = LocalDateTime.ofInstant(day.atStartOfDay().toInstant(offset), ZoneOffset.UTC)
        val (seconds, newSeconds) = jdbc.queryForObject(
            """
            SELECT COALESCE(SUM(seconds), 0), COALESCE(MAX(CASE WHEN entry_id = ? THEN seconds END), 0)
            FROM prayer_records WHERE account_id = ? AND deleted_at IS NULL AND prayed_at >= ? AND prayed_at < ?
            """.trimIndent(), { row, _ -> row.getLong(1) to row.getLong(2) },
            entry, account, midnight(today), midnight(today.plusDays(1)),
        )
        val target = goal.minutes * 60L
        if (seconds < target || seconds - newSeconds >= target) return
        val inserted = jdbc.update(
            """
            INSERT IGNORE INTO prayer_goal_events (account_id, goal_day, goal_minutes)
            SELECT ?, ?, ? WHERE EXISTS (
                SELECT 1 FROM prayer_goal_recipients r JOIN prayer_follows f
                ON f.followed_id = r.account_id AND f.follower_id = r.recipient_id WHERE r.account_id = ?
            )
            """.trimIndent(), account, today, goal.minutes, account,
        )
        if (inserted == 0) return
        val event = jdbc.queryForObject("SELECT id FROM prayer_goal_events WHERE account_id = ? AND goal_day = ?",
            Long::class.java, account, today)
        notifications.goalAchieved(account, checkNotNull(event))
    }

    @Transactional(readOnly = true)
    fun calendar(viewer: Long, member: Long): SharedPrayerCalendar {
        val (minutes, currentGoal) = jdbc.query(
            """
            SELECT COALESCE(s.utc_offset_minutes, 540), COALESCE(s.goal_minutes, 0)
            FROM visible_accounts a
            LEFT JOIN prayer_activity_settings s ON s.account_id = a.id
            JOIN prayer_follows outgoing ON outgoing.followed_id = a.id AND outgoing.follower_id = ?
            JOIN prayer_follows incoming ON incoming.follower_id = a.id AND incoming.followed_id = outgoing.follower_id
            WHERE NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$viewer AND bp.other_id=a.id) AND a.id = ? AND a.withdrawal_requested_at IS NULL AND COALESCE(s.share_calendar, TRUE)
            """.trimIndent(), { row, _ -> row.getInt(1) to row.getInt(2) }, viewer, member,
        ).firstOrNull() ?: throw FeedFailure(HttpStatus.NOT_FOUND, "공유된 기도 캘린더가 없어요.")
        val today = LocalDate.now(ZoneOffset.ofTotalSeconds(minutes * 60))
        val totals = jdbc.query(
            """
            SELECT DATE(TIMESTAMPADD(MINUTE, ?, prayed_at)) AS prayer_day, SUM(seconds) AS prayer_seconds
            FROM prayer_records WHERE account_id = ? AND seconds > 0 AND deleted_at IS NULL AND prayed_at < ?
            GROUP BY prayer_day ORDER BY prayer_day
            """.trimIndent(),
            { row, _ -> row.getObject(1, LocalDate::class.java) to row.getLong(2) },
            minutes, member, LocalDateTime.ofInstant(Instant.now(), ZoneOffset.UTC),
        ).toMap()
        val goals = goalHistory(member)
        // The previous schema stored only the current goal and days with a sent alert.
        if (goals.isEmpty() && currentGoal > 0) goals[today] = currentGoal
        val milestones = jdbc.query(
            "SELECT goal_day, goal_minutes FROM prayer_goal_events WHERE account_id = ?",
            { row, _ -> row.getObject(1, LocalDate::class.java) to row.getInt(2) }, member,
        ).toMap()
        val goalEntries = goals.entries.iterator()
        var next = if (goalEntries.hasNext()) goalEntries.next() else null
        var goal: Int? = null
        val daily = totals.map { (day, seconds) ->
            while (true) {
                val update = next ?: break
                if (update.key > day) break
                goal = update.value
                next = if (goalEntries.hasNext()) goalEntries.next() else null
            }
            day.toString() to PrayerCalendarDay(seconds, goal ?: milestones[day])
        }.toMap()
        val days = totals.keys
        var previous: LocalDate? = null
        var streak = 0
        var best = 0
        for (day in days) {
            streak = if (previous?.plusDays(1) == day) streak + 1 else 1
            best = maxOf(best, streak)
            previous = day
        }
        return SharedPrayerCalendar(days.map(LocalDate::toString),
            if (previous == today || previous == today.minusDays(1)) streak else 0, best,
            today.toString(), daily, goals.mapKeys { it.key.toString() },
        )
    }
}
