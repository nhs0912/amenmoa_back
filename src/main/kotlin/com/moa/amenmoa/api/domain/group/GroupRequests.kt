package com.moa.amenmoa.api.domain.group

import com.moa.amenmoa.api.domain.feed.FeedFailure
import com.moa.amenmoa.api.domain.notification.NotificationKind
import com.moa.amenmoa.api.domain.notification.PrayerNotifications
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

internal data class GroupRequestItem(
    val id: String, val groupId: String, val groupName: String,
    val nickname: String?, val status: String, val updatedAt: String,
)

internal data class GroupDecision(val approve: Boolean)

@Service
internal class GroupRequests(
    private val jdbc: JdbcTemplate,
    private val notifications: PrayerNotifications,
) {
    fun list(viewer: Long, received: Boolean): List<GroupRequestItem> {
        val scope = if (received) "g.owner_id = ? AND r.account_id <> g.owner_id" else "r.account_id = ?"
        return jdbc.query(
            """
            SELECT r.id, r.group_id, g.name, a.nickname, r.status, r.updated_at
            FROM prayer_group_requests r JOIN prayer_groups g ON g.id = r.group_id
            JOIN visible_accounts a ON a.id = r.account_id AND a.withdrawal_requested_at IS NULL
            WHERE NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=g.owner_id AND bp.other_id=r.account_id) AND $scope
            ORDER BY (r.status = 'PENDING') DESC, r.updated_at DESC, r.id DESC
            """.trimIndent(),
            { row, _ ->
                GroupRequestItem(row.getString("id"), row.getString("group_id"), row.getString("name"),
                    row.getString("nickname"), row.getString("status"),
                    row.getObject("updated_at", LocalDateTime::class.java).toInstant(ZoneOffset.UTC).toString())
            }, viewer,
        )
    }

    // Membership changes and ownership transfers lock the group before its requests.
    fun lock(group: Long): Long = jdbc.query(
        "SELECT owner_id FROM prayer_groups WHERE id = ? FOR UPDATE",
        { row, _ -> row.getLong(1) }, group,
    ).firstOrNull() ?: missing()

    private fun missing(): Nothing = throw FeedFailure(HttpStatus.NOT_FOUND, "모임 또는 가입 요청을 찾을 수 없어요.")

    @Transactional
    fun submit(account: Long, group: Long) {
        val owner = lock(group)
        if (jdbc.queryForList("SELECT 1 FROM blocked_pairs WHERE viewer_id=? AND other_id=?", account, owner).isNotEmpty()) missing()
        if (owner == account || jdbc.query(
                "SELECT account_id FROM prayer_group_members WHERE group_id = ? AND account_id = ? FOR SHARE",
                { _, _ -> true }, group, account,
            ).isNotEmpty()
        ) return
        val pending = jdbc.query(
            "SELECT id FROM prayer_group_requests WHERE group_id = ? AND account_id = ? AND pending = 1 FOR UPDATE",
            { row, _ -> row.getLong(1) }, group, account,
        )
        if (pending.isEmpty()) {
            jdbc.update("INSERT INTO prayer_group_requests (group_id, account_id, status) VALUES (?, ?, 'PENDING')", group, account)
            notifications.groupActivity(owner, group, lastId(), NotificationKind.GROUP_REQUEST)
        }
        jdbc.update(
            "UPDATE prayer_group_invitations SET decision = 'ACCEPTED' WHERE group_id = ? AND account_id = ? AND decision IS NULL",
            group, account,
        )
        notifications.markInvitationRead(account, group)
    }

    private fun lastId() = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long::class.java)!!

    @Transactional
    fun decide(owner: Long, group: Long, id: Long, approve: Boolean) {
        if (lock(group) != owner) missing()
        val applicant = jdbc.query(
            """
            SELECT r.account_id FROM prayer_group_requests r JOIN visible_accounts a ON a.id = r.account_id
            WHERE r.id = ? AND r.group_id = ? AND r.status = 'PENDING' AND a.withdrawal_requested_at IS NULL
            FOR UPDATE
            """.trimIndent(), { row, _ -> row.getLong(1) }, id, group,
        ).firstOrNull() ?: throw FeedFailure(HttpStatus.CONFLICT, "이미 처리된 가입 요청이에요.")
        val status = if (approve) "APPROVED" else "REJECTED"
        jdbc.update("UPDATE prayer_group_requests SET status = ?, updated_at = UTC_TIMESTAMP(6) WHERE id = ?", status, id)
        if (approve) {
            jdbc.update("INSERT INTO prayer_group_members (group_id, account_id) VALUES (?, ?)", group, applicant)
        }
        jdbc.update("UPDATE prayer_notifications SET read_at = UTC_TIMESTAMP(6) WHERE kind = 'GROUP_REQUEST' AND target_id = ? AND read_at IS NULL", id)
        notifications.groupActivity(applicant, group, id,
            if (approve) NotificationKind.GROUP_APPROVED else NotificationKind.GROUP_REJECTED)
    }

    @Transactional
    fun remove(owner: Long, group: Long, member: Long) {
        if (lock(group) != owner || member == owner) missing()
        if (jdbc.update("DELETE FROM prayer_group_members WHERE group_id = ? AND account_id = ?", group, member) == 0) missing()
        val previous = jdbc.query(
            "SELECT id FROM prayer_group_requests WHERE group_id = ? AND account_id = ? AND status = 'APPROVED' ORDER BY id DESC LIMIT 1 FOR UPDATE",
            { row, _ -> row.getLong(1) }, group, member,
        ).firstOrNull()
        val request = if (previous == null) {
            // Existing members from before approval was introduced have no request.
            jdbc.update("INSERT INTO prayer_group_requests (group_id, account_id, status) VALUES (?, ?, 'REMOVED')", group, member)
            lastId()
        } else {
            jdbc.update("UPDATE prayer_group_requests SET status = 'REMOVED', updated_at = UTC_TIMESTAMP(6) WHERE id = ?", previous)
            previous
        }
        notifications.groupActivity(member, group, request, NotificationKind.GROUP_REMOVED)
    }
}
