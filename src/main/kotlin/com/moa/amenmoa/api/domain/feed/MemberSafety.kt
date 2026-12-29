package com.moa.amenmoa.api.domain.feed

import com.moa.amenmoa.api.domain.prayer.PrayerTopics
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.*

internal data class MemberReport(val reason: String)
internal enum class MemberReportReason { SPAM, HARASSMENT, IMPERSONATION, INAPPROPRIATE, OTHER }

@RestController
@RequestMapping(PRAYER_FEED_PATH)
internal class MemberSafety(
    private val accounts: PrayerFeedAccountResolver,
    private val jdbc: JdbcTemplate,
    private val topics: PrayerTopics,
) {
    @GetMapping("/safety")
    fun list(@AuthenticationPrincipal jwt: Jwt): Map<String, Any> {
        val viewer = accounts.resolve(jwt)
        return mapOf(
            "blocked" to jdbc.queryForList(
                """SELECT CAST(a.id AS CHAR) AS id, a.nickname AS label FROM member_blocks b
                   JOIN visible_accounts a ON a.id=b.blocked_id
                   WHERE b.blocker_id=? ORDER BY b.created_at DESC""", viewer,
            ),
            "hidden" to jdbc.queryForList(
                """SELECT CAST(t.id AS CHAR) AS id, IF(t.reported_at IS NULL,t.title,'신고 처리된 기도문입니다') AS label
                   FROM hidden_topics h JOIN prayer_feed_topics t ON t.id=h.topic_id
                   WHERE h.viewer_id=? AND (${PrayerTopics.accessFor("h.viewer_id")}) ORDER BY h.created_at DESC""", viewer,
            ),
        )
    }

    @PutMapping("/blocks/{id}")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun block(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) {
        val me = accounts.resolve(jwt)
        if (id == me || jdbc.queryForList(
                "SELECT id FROM visible_accounts WHERE id=? AND withdrawal_requested_at IS NULL", id,
            ).isEmpty()) throw FeedFailure(HttpStatus.NOT_FOUND, "회원을 찾을 수 없어요.")
        jdbc.update("INSERT IGNORE INTO member_blocks(blocker_id,blocked_id) VALUES (?,?)", me, id)
        for ((a,b) in listOf(me to id, id to me)) {
            jdbc.update("DELETE FROM prayer_follows WHERE follower_id=? AND followed_id=?", a,b)
            jdbc.update("DELETE FROM prayer_goal_recipients WHERE account_id=? AND recipient_id=?", a,b)
        }
    }

    @DeleteMapping("/blocks/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unblock(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) {
        jdbc.update("DELETE FROM member_blocks WHERE blocker_id=? AND blocked_id=?", accounts.resolve(jwt), id)
    }

    @DeleteMapping("/hidden/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun restore(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) {
        jdbc.update("DELETE FROM hidden_topics WHERE viewer_id=? AND topic_id=?", accounts.resolve(jwt), id)
    }

    @PutMapping("/hidden/{id}")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun hide(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) {
        val me = accounts.resolve(jwt)
        topics.requireReadable(me, id)
        jdbc.update("INSERT IGNORE INTO hidden_topics(viewer_id,topic_id) VALUES (?,?)", me,id)
    }

    @PutMapping("/members/{id}/report")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun reportMember(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long, @RequestBody request: MemberReport) {
        val me = accounts.resolve(jwt)
        if (MemberReportReason.entries.none { it.name == request.reason })
            throw FeedFailure(HttpStatus.BAD_REQUEST, "신고 사유를 선택해 주세요.")
        if (me == id || jdbc.queryForList(
                """SELECT id FROM visible_accounts WHERE id=? AND withdrawal_requested_at IS NULL
                   AND NOT EXISTS (SELECT 1 FROM blocked_pairs WHERE viewer_id=? AND other_id=?)""", id, me, id,
            ).isEmpty()) throw FeedFailure(HttpStatus.NOT_FOUND, "회원을 찾을 수 없어요.")
        // Retries leave the original reason and submission time intact until review.
        jdbc.update(
            """INSERT INTO member_reports(member_id, reporter_id, reason, created_at)
               VALUES (?, ?, ?, UTC_TIMESTAMP(6)) ON DUPLICATE KEY UPDATE id=id""", id, me, request.reason,
        )
    }

    @PutMapping("/reports/{id}")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun report(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) {
        val me = accounts.resolve(jwt)
        // Serialize reports per topic so concurrent submissions cannot miss the threshold.
        val target = jdbc.queryForList(
            "SELECT id FROM prayer_feed_topics WHERE id=? AND author_id<>? FOR UPDATE", id, me,
        )
        if (target.isEmpty()) PrayerTopics.inaccessible()
        topics.requireReadable(me, id)
        if (jdbc.update("INSERT IGNORE INTO topic_reports(topic_id,reporter_id) VALUES (?,?)", id, me) == 0) return
        jdbc.update("UPDATE prayer_feed_topics SET report_version=report_version+1 WHERE id=?", id)
        jdbc.update(
            """UPDATE prayer_feed_topics SET reported_at=UTC_TIMESTAMP(6), share_token=NULL, shared_until=NULL
               WHERE id=? AND reported_at IS NULL AND (SELECT COUNT(*) FROM topic_reports WHERE topic_id=? AND reviewed_at IS NULL) > 10""",
            id, id,
        )
    }
}
