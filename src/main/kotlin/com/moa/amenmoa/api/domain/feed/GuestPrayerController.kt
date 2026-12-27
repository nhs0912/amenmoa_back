package com.moa.amenmoa.api.domain.feed

import java.util.UUID
import org.springframework.core.io.ClassPathResource
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.*
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.util.HtmlUtils

internal data class GuestStart(val guest: UUID)
internal data class GuestFinish(val guest: UUID, val session: UUID, val seconds: Int)

@RestController
@RequestMapping("/api/v1/pray/{token}")
internal class GuestPrayerController(private val jdbc: JdbcTemplate) {
    private val template = ClassPathResource("guest-prayer.html").inputStream.bufferedReader().use { it.readText() }

    private fun topic(token: String, lock: Boolean = false): Map<String, Any?> {
        if (!token.matches(Regex("[A-F0-9]{32}"))) throw ResponseStatusException(HttpStatus.NOT_FOUND)
        val sql = """
            SELECT t.id, t.title, t.body FROM prayer_feed_topics t JOIN accounts a ON a.id = t.author_id
            WHERE t.share_token = ? AND t.visibility <> 'GROUP' AND (t.visibility = 'PUBLIC' OR t.shared_until > UTC_TIMESTAMP(6)) AND a.withdrawal_requested_at IS NULL
        """.trimIndent()
        return jdbc.queryForList(sql + if (lock) " FOR SHARE" else "", token).singleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
    }

    @GetMapping(produces = ["text/html;charset=UTF-8"])
    fun page(@PathVariable token: String): String {
        val data = topic(token)
        val description = data["body"].toString().replace(Regex("\\s+"), " ").take(150)
        val values = mapOf("title" to data["title"].toString(), "body" to data["body"].toString(), "description" to description, "token" to token)
        return Regex("@(title|body|description|token)@").replace(template) {
            HtmlUtils.htmlEscape(values.getValue(it.groupValues[1])).replace("\"", "&quot;").replace("'", "&#39;")
        }
    }

    @Transactional
    @PostMapping("/start")
    fun start(@PathVariable token: String, @RequestBody input: GuestStart): Map<String, String> {
        val id = topic(token, true)["id"]
        val session = UUID.randomUUID().toString()
        jdbc.update(
            """
            INSERT INTO guest_prayers (topic_id, guest, session_id, started_at)
            VALUES (?, ?, ?, UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE session_id = ?, started_at = UTC_TIMESTAMP(6), last_seconds = NULL
            """.trimIndent(),
            id, input.guest.toString(), session, session,
        )
        return mapOf("session" to session)
    }

    @Transactional
    @PostMapping("/finish")
    fun finish(@PathVariable token: String, @RequestBody input: GuestFinish): Map<String, Int> {
        val id = topic(token, true)["id"]
        if (input.seconds !in 1..14400) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val keys = arrayOf(id, input.guest.toString(), input.session.toString())
        // A retry after a lost response must return the original duration.
        val recorded = jdbc.update(
            """
            UPDATE guest_prayers SET total_seconds = total_seconds + ?, last_seconds = ?
            WHERE topic_id = ? AND guest = ? AND session_id = ? AND last_seconds IS NULL
              AND TIMESTAMPDIFF(SECOND, started_at, UTC_TIMESTAMP(6)) >= ?
            """.trimIndent(),
            input.seconds, input.seconds, *keys, input.seconds,
        )
        if (recorded == 1) {
            jdbc.update("""INSERT INTO guest_prayer_events(topic_id,guest,seconds,finished_at)
                VALUES (?,?,?,UTC_TIMESTAMP(6))""", id, input.guest.toString(), input.seconds)
        }
        val seconds = jdbc.queryForList(
            "SELECT last_seconds FROM guest_prayers WHERE topic_id = ? AND guest = ? AND session_id = ?",
            *keys,
        ).singleOrNull()?.get("last_seconds") as? Number ?: throw ResponseStatusException(HttpStatus.CONFLICT)
        return mapOf("seconds" to seconds.toInt())
    }
}
