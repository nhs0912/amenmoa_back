package com.moa.amenmoa.api.domain.feed

import java.time.LocalDate
import java.time.ZoneOffset
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.*
import org.springframework.web.server.ResponseStatusException

@RestController
@RequestMapping("/api/v1/admin")
internal class AdminController(
    private val jdbc: JdbcTemplate,
    private val accounts: PrayerFeedAccountResolver,
    private val feed: PrayerFeed,
    private val auth: com.moa.amenmoa.api.global.security.AuthModeProperties,
    private val sessions: DeviceSessions,
    private val diagnostics: ApiDiagnostics,
    private val json: tools.jackson.databind.json.JsonMapper,
) {
    private fun admin(jwt: Jwt): Long {
        val id = accounts.resolve(jwt)
        if (count("SELECT COUNT(*) FROM accounts WHERE id=? AND role='ADMIN' AND withdrawal_requested_at IS NULL", id) != 1L)
            throw ResponseStatusException(HttpStatus.FORBIDDEN)
        return id
    }

    private fun count(sql: String, vararg args: Any) =
        jdbc.queryForObject(sql, Long::class.java, *args) ?: 0L

    @GetMapping("/security")
    fun security(@AuthenticationPrincipal jwt: Jwt): Map<String, Any> {
        admin(jwt)
        val activity = diagnostics.summary()
        return mapOf(
            "since" to diagnostics.since,
            "success" to activity.sumOf { it.successes },
            "failed" to activity.sumOf { it.attempts - it.successes },
            "active" to count("SELECT COUNT(*) FROM device_sessions WHERE revoked IS NULL AND last_seen>?", System.currentTimeMillis()-900000),
            "devices" to jdbc.queryForList(
                """SELECT CAST(d.id AS CHAR) AS id, a.nickname, d.device, d.last_seen AS lastSeen,
                    d.revoked FROM device_sessions d JOIN accounts a ON d.subject_id=a.supabase_user_id
                    ORDER BY d.last_seen DESC LIMIT 100"""),
        )
    }

    @PostMapping("/security/{id}/revoke")
    fun revoke(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) {
        val actor = admin(jwt)
        val sub = jdbc.query("SELECT subject_id FROM device_sessions WHERE id=? AND revoked IS NULL",
            { row, _ -> row.getString(1) }, id).firstOrNull() ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        if (sub == jwt.subject) throw ResponseStatusException(HttpStatus.FORBIDDEN)
        jdbc.update("INSERT INTO admin_actions(actor_id,resource,target_id,created_at) VALUES (?, 'session', ?, UTC_TIMESTAMP())", actor, id)
        sessions.revoke(sub, id)
    }

    @GetMapping("/country-activity")
    fun activity(@AuthenticationPrincipal jwt: Jwt): Map<String, Any> {
        admin(jwt)
        return mapOf("since" to diagnostics.since, "enabled" to diagnostics.trustCountry, "rows" to diagnostics.summary())
    }

    @GetMapping("/errors")
    fun errors(@AuthenticationPrincipal jwt: Jwt, @RequestParam(defaultValue = "5") category: Int): List<ApiIncident> {
        admin(jwt)
        if (category !in 4..5) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val events = diagnostics.recent(category)
        val subjects = events.mapNotNull { it.second }.distinct()
        if (subjects.isEmpty()) return events.map { it.first }
        val column = if (auth.mode == com.moa.amenmoa.api.global.security.AuthMode.SUPABASE) "supabase_user_id" else "CAST(id AS CHAR)"
        val members = jdbc.query(
            "SELECT $column AS subject, id, nickname FROM accounts WHERE withdrawal_requested_at IS NULL AND $column IN (" +
                subjects.joinToString(",") { "?" } + ")",
            { row, _ -> row.getString("subject") to ("@" + row.getString("nickname") + " #" + row.getLong("id")) },
            *subjects.toTypedArray(),
        ).toMap()
        return events.map { (event, subject) -> event.copy(member = subject?.let { members[it] }) }
    }

    @GetMapping("/rankings")
    fun rankings(@AuthenticationPrincipal jwt: Jwt, @RequestParam metric: String,
                 @RequestParam days: Int): List<Map<String, Any?>> {
        admin(jwt)
        if (days !in listOf(1, 7, 30, 0)) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val today = LocalDate.now(ZoneOffset.ofHours(9))
        val start = if (days == 0) LocalDate.of(1970, 1, 1) else today.minusDays(days - 1L)
        val aggregate = when (metric) {
            "time" -> """SELECT account_id, SUM(seconds) AS score FROM prayer_records
                         WHERE deleted_at IS NULL AND seconds > 0 AND prayed_at >= ? AND prayed_at < ? GROUP BY account_id"""
            "posts" -> """SELECT author_id AS account_id, COUNT(*) AS score FROM prayer_feed_topics
                          WHERE visibility='PUBLIC' AND created_at >= ? AND created_at < ? GROUP BY author_id"""
            else -> throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        }
        return jdbc.queryForList(
            """SELECT a.nickname AS nickname, r.score, RANK() OVER (ORDER BY r.score DESC) AS placement
               FROM ($aggregate) r JOIN accounts a ON a.id=r.account_id
               WHERE a.withdrawal_requested_at IS NULL ORDER BY r.score DESC, a.id LIMIT 100""",
            start.atStartOfDay().minusHours(9), today.plusDays(1).atStartOfDay().minusHours(9),
        )
    }

    @GetMapping("/dashboard")
    fun dashboard(@AuthenticationPrincipal jwt: Jwt, @RequestParam(defaultValue = "7") days: Int): Map<String, Any> {
        admin(jwt)
        if (days !in listOf(7, 30)) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val today = LocalDate.now(ZoneOffset.ofHours(9))
        val start = today.minusDays(days - 1L)
        val totals = jdbc.queryForList(
            """SELECT DATE(DATE_ADD(prayed_at, INTERVAL 9 HOUR)) AS day_key, SUM(seconds) AS total
               FROM prayer_records WHERE deleted_at IS NULL AND prayed_at >= ? AND prayed_at < ?
               GROUP BY day_key""",
            start.atStartOfDay().minusHours(9), today.plusDays(1).atStartOfDay().minusHours(9),
        ).associate { it["day_key"].toString() to (it["total"] as Number).toLong() }
        return mapOf(
            "users" to count("SELECT COUNT(*) FROM accounts WHERE withdrawal_requested_at IS NULL"),
            "joined" to count("SELECT COUNT(*) FROM accounts WHERE withdrawal_requested_at IS NULL AND created_at >= ?", today.atStartOfDay().minusHours(9)),
            "rooms" to count("SELECT COUNT(DISTINCT room_id) FROM prayer_room_presence WHERE expires_at > UTC_TIMESTAMP()"),
            "topics" to count("SELECT COUNT(*) FROM prayer_feed_topics WHERE visibility='PUBLIC'"),
            "daily" to List(days) { i ->
                val date = start.plusDays(i.toLong()).toString()
                mapOf("date" to date, "seconds" to (totals[date] ?: 0L))
            },
        )
    }

    @GetMapping("/{section:users|groups|prayers|logs}")
    fun list(@AuthenticationPrincipal jwt: Jwt, @PathVariable section: String,
             @RequestParam(defaultValue = "false") identities: Boolean,
             @RequestParam(defaultValue = "0") page: Int, @RequestParam(defaultValue = "") q: String): List<Map<String, Any?>> {
        admin(jwt)
        if (page !in 0..1000000 || q.length > 120) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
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
            """SELECT id, nickname, name, admin_shared_region, role, contact_email, COALESCE(NULLIF(supabase_email, ''), email) AS account_email,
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
                    "region" to row.getString("admin_shared_region"),
                )
            }, query, query, page * 20,
        )

    @PostMapping("/{section:groups|prayers}/{id}/delete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    fun remove(@AuthenticationPrincipal jwt: Jwt, @PathVariable section: String,
               @PathVariable id: Long, @RequestBody request: DeleteGroup) {
        val actor = admin(jwt)
        if (section == "groups") {
            feed.deleteGroup(actor, id, request.confirmation)
        } else {
            val title = jdbc.queryForList("SELECT title FROM prayer_feed_topics WHERE id=? AND visibility='PUBLIC' FOR UPDATE", String::class.java, id).singleOrNull()
            if (title != request.confirmation) throw ResponseStatusException(HttpStatus.CONFLICT)
            feed.delete(actor, id)
        }
        jdbc.update("INSERT INTO admin_actions(actor_id, resource, target_id, created_at) VALUES (?, ?, ?, UTC_TIMESTAMP())", actor, section, id)
    }
}
