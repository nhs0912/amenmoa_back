package com.moa.amenmoa.api.domain.admin.repository

import java.time.LocalDate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

@Repository
internal class AdminRepository(
    private val jdbc: JdbcTemplate,
    private val json: tools.jackson.databind.json.JsonMapper,
    private val auth: com.moa.amenmoa.api.global.security.AuthModeProperties,
) {

    private fun count(sql: String, vararg args: Any) =
        jdbc.queryForObject(sql, Long::class.java, *args) ?: 0L

    fun adminCount(id: Long) = count("SELECT COUNT(*) FROM accounts WHERE id=? AND role='ADMIN' AND withdrawal_requested_at IS NULL", id)

    fun changeStatus(id: Long, previous: String, next: String) = jdbc.update(
        """UPDATE accounts SET member_status=? WHERE id=? AND role='USER'
           AND withdrawal_requested_at IS NULL AND member_status=?""", next, id, previous,
    ) == 1

    fun memberSubject(id: Long) = jdbc.queryForObject(
        "SELECT COALESCE(supabase_user_id, CAST(id AS CHAR)) FROM accounts WHERE id=?", String::class.java, id,
    )!!

    fun active() = count("SELECT COUNT(*) FROM device_sessions WHERE revoked IS NULL AND last_seen>?", System.currentTimeMillis()-900_000)

    fun devices() =
        jdbc.queryForList(
                """SELECT CAST(d.id AS CHAR) AS id, a.nickname, d.device, d.last_seen AS lastSeen,
                    d.revoked FROM device_sessions d JOIN accounts a ON d.subject_id=a.supabase_user_id
                    ORDER BY d.last_seen DESC LIMIT 100""")

    fun subject(id: Long) =
        jdbc.query("SELECT subject_id FROM device_sessions WHERE id=? AND revoked IS NULL",
            { row, _ -> row.getString(1) }, id).firstOrNull()

    fun audit(actor: Long, section: String, id: Long) =
        jdbc.update("INSERT INTO admin_actions(actor_id, resource, target_id, created_at) VALUES (?, ?, ?, UTC_TIMESTAMP())", actor, section, id)

    fun reviewMemberReport(reportId: Long) = jdbc.update(
        "UPDATE member_reports SET reviewed_at=UTC_TIMESTAMP(6) WHERE id=? AND reviewed_at IS NULL", reportId,
    ) == 1

    fun reports(page: Int, filter: String): List<Map<String, Any?>> {
        if (filter == "members") return jdbc.queryForList(
            """SELECT CAST(r.id AS CHAR) AS reportId, CAST(a.id AS CHAR) AS id,
                      a.nickname AS label, a.role AS detail, a.member_status AS status, r.reason,
                      COALESCE(r.pending,0) AS pending,
                      DATE_FORMAT(r.created_at+INTERVAL 9 HOUR,'%Y.%m.%d %H:%i') AS reportedAt,
                      (SELECT COUNT(*) FROM member_reports m WHERE m.member_id=r.member_id AND m.pending=1) AS openCount
               FROM member_reports r JOIN accounts a ON a.id=r.member_id
               WHERE a.withdrawal_requested_at IS NULL
               ORDER BY r.pending DESC, r.id DESC LIMIT 21 OFFSET ?""", page * 20,
        )
        if (filter == "reporters") return jdbc.queryForList(
            """SELECT CAST(a.id AS CHAR) AS id, a.nickname AS nickname, a.role, a.member_status AS status,
                      COUNT(*) AS total, SUM(r.reviewed_at IS NOT NULL) AS cleared,
                      DATE_FORMAT(MAX(r.created_at)+INTERVAL 9 HOUR,'%Y.%m.%d %H:%i') AS lastReport
               FROM topic_reports r JOIN accounts a ON a.id=r.reporter_id
               WHERE a.withdrawal_requested_at IS NULL GROUP BY a.id
               ORDER BY total DESC, a.id DESC LIMIT 21 OFFSET ?""", page * 20,
        )
        val condition = when (filter) {
            "pending" -> "t.reported_at IS NULL AND counts.pending>0"
            "hidden" -> "t.reported_at IS NOT NULL"
            "resolved" -> "t.reported_at IS NULL AND counts.pending=0"
            else -> "TRUE"
        }
        return jdbc.queryForList(
            """SELECT CAST(t.id AS CHAR) AS id, t.visibility, t.report_version AS version,
                      IF(t.visibility='PUBLIC',t.title,NULL) AS title,
                      IF(t.visibility='PUBLIC',t.body,NULL) AS body,
                      COALESCE(counts.total,0) AS total, COALESCE(counts.pending,0) AS pending,
                      IF(t.reported_at IS NULL,IF(counts.pending>0,'pending','resolved'),'hidden') AS state,
                      DATE_FORMAT(COALESCE(counts.latest,t.reported_at)+INTERVAL 9 HOUR,'%Y.%m.%d %H:%i') AS lastReport
               FROM prayer_feed_topics t LEFT JOIN (
                    SELECT topic_id, COUNT(*) AS total, SUM(reviewed_at IS NULL) AS pending, MAX(created_at) AS latest
                    FROM topic_reports GROUP BY topic_id
               ) counts ON counts.topic_id=t.id
               WHERE (counts.total IS NOT NULL OR t.reported_at IS NOT NULL) AND ($condition)
               ORDER BY COALESCE(counts.latest,t.reported_at) DESC,t.id DESC LIMIT 21 OFFSET ?""", page * 20,
        )
    }

    fun review(id: Long, version: Long, hide: Boolean): Boolean {
        val change = if (hide) "reported_at=UTC_TIMESTAMP(6),share_token=NULL,shared_until=NULL"
                     else "reported_at=NULL"
        val updated = jdbc.update(
            """UPDATE prayer_feed_topics SET $change, report_version=report_version+1
               WHERE id=? AND report_version=? AND report_version>0""", id, version,
        )
        if (updated == 0) return false
        if (!hide) jdbc.update(
            "UPDATE topic_reports SET reviewed_at=UTC_TIMESTAMP(6) WHERE topic_id=? AND reviewed_at IS NULL", id,
        )
        return true
    }

    fun lockPublicTitle(id: Long) =
        jdbc.queryForList("SELECT title FROM prayer_feed_topics WHERE id=? AND visibility='PUBLIC' FOR UPDATE", String::class.java, id).singleOrNull()

    fun identities(subjects: List<String>): Map<String, String> {
        val column = if (auth.mode == com.moa.amenmoa.api.global.security.AuthMode.SUPABASE) "supabase_user_id" else "CAST(id AS CHAR)"
        return jdbc.query(
            "SELECT $column AS subject, id, nickname FROM accounts WHERE withdrawal_requested_at IS NULL AND $column IN (" +
                subjects.joinToString(",") { "?" } + ")",
            { row, _ -> row.getString("subject") to ("@" + row.getString("nickname") + " #" + row.getLong("id")) },
            *subjects.toTypedArray(),
        ).toMap()
    }

    fun rankings(metric: String, start: LocalDate, today: LocalDate): List<Map<String, Any?>> {
        val aggregate = when (metric) {
            "time" -> """SELECT account_id, SUM(seconds) AS score FROM prayer_records
                         WHERE deleted_at IS NULL AND seconds > 0 AND prayed_at >= ? AND prayed_at < ? GROUP BY account_id"""
            "posts" -> """SELECT author_id AS account_id, COUNT(*) AS score FROM prayer_feed_topics
                          WHERE visibility='PUBLIC' AND created_at >= ? AND created_at < ? GROUP BY author_id"""
            else -> error("Unsupported ranking metric")
        }
        return jdbc.queryForList(
            """SELECT a.nickname AS nickname, r.score, RANK() OVER (ORDER BY r.score DESC) AS placement
               FROM ($aggregate) r JOIN accounts a ON a.id=r.account_id
               WHERE a.withdrawal_requested_at IS NULL ORDER BY r.score DESC, a.id LIMIT 100""",
            start.atStartOfDay().minusHours(9), today.plusDays(1).atStartOfDay().minusHours(9),
        )
    }

    fun firstDay(): LocalDate = jdbc.queryForObject(
        """SELECT MIN(d) FROM (
             SELECT DATE(MIN(created_at)+INTERVAL 9 HOUR) d FROM accounts
             UNION ALL SELECT DATE(MIN(created_at)+INTERVAL 9 HOUR) FROM prayer_feed_topics
             UNION ALL SELECT DATE(MIN(prayed_at)+INTERVAL 9 HOUR) FROM prayer_records WHERE deleted_at IS NULL
             UNION ALL SELECT DATE(MIN(finished_at)+INTERVAL 9 HOUR) FROM guest_prayer_events
             UNION ALL SELECT MIN(day_key) FROM growth_counts
             UNION ALL SELECT MIN(day_key) FROM growth_visits
             UNION ALL SELECT DATE(MIN(first_seen)+INTERVAL 9 HOUR) FROM growth_guest
           ) dates""", java.sql.Date::class.java,
    )!!.toLocalDate()

    fun periodStats(start: LocalDate, end: LocalDate): Map<String, Any> {
        val since = start.atStartOfDay().minusHours(9)
        val until = end.plusDays(1).atStartOfDay().minusHours(9)
        val members = "FROM accounts WHERE withdrawal_requested_at IS NULL AND created_at>=? AND created_at<?"
        return mapOf(
            "periodJoined" to count("SELECT COUNT(*) $members", since, until),
            "periodTopics" to count(
                "SELECT COUNT(*) FROM prayer_feed_topics WHERE visibility='PUBLIC' AND created_at>=? AND created_at<?",
                since, until,
            ),
            "recentMembers" to jdbc.queryForList(
                """SELECT CAST(id AS CHAR) AS id, nickname AS label, role AS detail,
                          DATE_FORMAT(created_at+INTERVAL 9 HOUR,'%Y.%m.%d %H:%i') AS dateText
                   $members ORDER BY created_at DESC, accounts.id DESC LIMIT 5""", since, until,
            ),
        )
    }

    fun dailyTotals(start: LocalDate, today: LocalDate): Map<String, Long> {
        return jdbc.queryForList(
            """SELECT DATE(DATE_ADD(prayed_at, INTERVAL 9 HOUR)) AS day_key, SUM(seconds) AS total
               FROM prayer_records WHERE deleted_at IS NULL AND prayed_at >= ? AND prayed_at < ?
               GROUP BY day_key""",
            start.atStartOfDay().minusHours(9), today.plusDays(1).atStartOfDay().minusHours(9),
        ).associate { it["day_key"].toString() to (it["total"] as Number).toLong() }
    }

    fun rooms() =
        count("SELECT COUNT(DISTINCT room_id) FROM prayer_room_presence WHERE expires_at > UTC_TIMESTAMP()")

    fun topics() =
        count("SELECT COUNT(*) FROM prayer_feed_topics WHERE visibility='PUBLIC'")

    fun list(section: String, identities: Boolean, page: Int, q: String): List<Map<String, Any?>> {
        if (section == "users" && identities) return members(q.trim(), page)
        val source = when (section) {
            "users" -> "SELECT id, nickname AS label, role AS detail, created_at AS stamp FROM accounts WHERE withdrawal_requested_at IS NULL"
            "groups" -> """SELECT id, name AS label, (SELECT COUNT(*) FROM prayer_group_members WHERE group_id=g.id) AS detail,
                           NULL AS stamp FROM prayer_groups g"""
            "prayers" -> """SELECT t.id, t.title AS label, a.nickname AS detail, t.created_at AS stamp
                            FROM prayer_feed_topics t JOIN accounts a ON a.id=t.author_id WHERE visibility='PUBLIC'"""
            else -> """SELECT id, CONCAT(resource,' #',target_id) AS label, actor_id AS detail, created_at AS stamp FROM admin_actions"""
        }
        return jdbc.queryForList(
            """SELECT CAST(id AS CHAR) AS id, label, detail, DATE_FORMAT(DATE_ADD(stamp, INTERVAL 9 HOUR),'%Y.%m.%d %H:%i') AS dateText
               FROM ($source) records WHERE LOCATE(?, label)>0 ORDER BY id+0 DESC LIMIT 21 OFFSET ?""",
            q.trim(), page * 20,
        )
    }

    private fun members(query: String, page: Int): List<Map<String, Any?>> =
        jdbc.query(
            """SELECT id, nickname, name, admin_shared_region, role, member_status, contact_email, COALESCE(NULLIF(supabase_email, ''), email) AS account_email,
                      supabase_providers, (email IS NOT NULL AND password_hash IS NOT NULL) AS local_login,
                      DATE_FORMAT(DATE_ADD(created_at, INTERVAL 9 HOUR),'%Y.%m.%d %H:%i') AS joined
               FROM accounts WHERE withdrawal_requested_at IS NULL AND (LOCATE(?, nickname)>0 OR LOCATE(?, name)>0)
               ORDER BY id DESC LIMIT 21 OFFSET ?""",
            { row, _ ->
                val providers = linkedSetOf<String>()
                if (row.getBoolean("local_login")) providers.add("email")
                row.getString("supabase_providers")?.let { raw ->
                    json.readTree(raw).filter { it.isString }.forEach { providers.add(it.stringValue()) }
                }
                mapOf(
                    "id" to row.getString("id"), "label" to row.getString("nickname"),
                    "detail" to row.getString("role"), "dateText" to row.getString("joined"),
                    "email" to row.getString("account_email"), "contactEmail" to row.getString("contact_email"),
                    "providers" to providers, "name" to row.getString("name"),
                    "region" to row.getString("admin_shared_region"), "status" to row.getString("member_status"),
                )
            }, query, query, page * 20,
        )
}
