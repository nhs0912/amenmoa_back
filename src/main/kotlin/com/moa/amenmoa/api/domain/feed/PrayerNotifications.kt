package com.moa.amenmoa.api.domain.feed

import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDateTime
import java.time.ZoneOffset

internal enum class NotificationKind { GROUP_INVITE, COMMENT, REPLY, ROOM_START, MENTION, MENTION_DIGEST }

internal data class NotificationPreferences(
    val groupInvite: Boolean,
    val comments: Boolean,
    val roomStart: Boolean,
    val mentions: Boolean? = null,
    val mentionDigest: Boolean? = null,
)

internal data class PrayerNotification(
    val id: String,
    val kind: NotificationKind,
    val targetId: String,
    val title: String,
    val createdAt: String,
    val read: Boolean,
)

internal data class PrayerNotificationPage(val items: List<PrayerNotification>, val nextBefore: String?)
internal data class NotificationCount(val unreadCount: Int)

@Service
internal class PrayerNotifications(
    private val jdbc: JdbcTemplate,
    private val transactions: TransactionTemplate,
) {
    fun list(account: Long, before: Long?): PrayerNotificationPage {
        val rows = jdbc.query(
            """
            SELECT n.id, n.kind, COALESCE(n.group_id, n.topic_id, n.room_id, n.digest_id) AS destination,
                COALESCE(g.name, t.title, r.title, CAST(dg.prayer_day AS CHAR)) AS target_title, n.created_at, n.read_at IS NOT NULL AS is_read
            FROM prayer_notifications n
            $visibleTargets
            WHERE n.account_id = ? AND n.id < ? AND ($visible)
            ORDER BY n.id DESC LIMIT ?
            """.trimIndent(),
            { row, _ ->
                PrayerNotification(
                    row.getString("id"), NotificationKind.valueOf(row.getString("kind")),
                    row.getString("destination"), row.getString("target_title"),
                    row.getObject("created_at", LocalDateTime::class.java).toInstant(ZoneOffset.UTC).toString(),
                    row.getBoolean("is_read"),
                )
            }, account, before ?: Long.MAX_VALUE, pageSize + 1,
        )
        val page = rows.take(pageSize)
        return PrayerNotificationPage(page, if (rows.size > pageSize) page.last().id else null)
    }

    fun count(account: Long): NotificationCount = NotificationCount(jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM prayer_notifications n $visibleTargets
        WHERE n.account_id = ? AND n.read_at IS NULL AND ($visible)
        """.trimIndent(),
        Int::class.java, account,
    ) ?: 0)

    fun markRead(account: Long, id: Long) {
        if (jdbc.update(
                "UPDATE prayer_notifications SET read_at = COALESCE(read_at, UTC_TIMESTAMP(6)) WHERE id = ? AND account_id = ?",
                id, account,
            ) == 0 && jdbc.queryForObject(
                "SELECT COUNT(*) FROM prayer_notifications WHERE id = ? AND account_id = ?",
                Int::class.java, id, account,
            ) != 1
        ) throw FeedFailure(HttpStatus.NOT_FOUND, "알림을 찾을 수 없어요.")
    }

    fun markAllRead(account: Long) {
        jdbc.update(
            "UPDATE prayer_notifications SET read_at = UTC_TIMESTAMP(6) WHERE account_id = ? AND read_at IS NULL",
            account,
        )
    }

    fun markInvitationRead(account: Long, group: Long) {
        jdbc.update(
            """
            UPDATE prayer_notifications SET read_at = UTC_TIMESTAMP(6)
            WHERE account_id = ? AND kind = 'GROUP_INVITE' AND target_id = ? AND read_at IS NULL
            """.trimIndent(), account, group,
        )
    }

    fun preferences(account: Long): NotificationPreferences = jdbc.query(
        "SELECT group_invite, comments, room_start, mentions, mention_digest FROM prayer_notification_preferences WHERE account_id = ?",
        { row, _ -> NotificationPreferences(row.getBoolean(1), row.getBoolean(2), row.getBoolean(3), row.getBoolean(4), row.getBoolean(5)) }, account,
    ).firstOrNull() ?: NotificationPreferences(groupInvite = true, comments = false, roomStart = false, mentions = true, mentionDigest = true)

    fun savePreferences(account: Long, preferences: NotificationPreferences): NotificationPreferences {
        jdbc.update(
            """
            INSERT INTO prayer_notification_preferences (account_id, group_invite, comments, room_start, mentions, mention_digest)
            VALUES (?, ?, ?, ?, COALESCE(?, TRUE), COALESCE(?, TRUE)) AS incoming ON DUPLICATE KEY UPDATE
                group_invite = incoming.group_invite, comments = incoming.comments, room_start = incoming.room_start,
                mentions = COALESCE(?, prayer_notification_preferences.mentions),
                mention_digest = COALESCE(?, prayer_notification_preferences.mention_digest)
            """.trimIndent(), account, preferences.groupInvite, preferences.comments, preferences.roomStart,
            preferences.mentions, preferences.mentionDigest, preferences.mentions, preferences.mentionDigest,
        )
        return preferences(account)
    }

    fun mentionAdded(account: Long, topic: Long) {
        jdbc.update(
            """
            INSERT INTO prayer_notifications (account_id, kind, target_id, topic_id, created_at)
            VALUES (?, 'MENTION', ?, ?, UTC_TIMESTAMP(6))
            """.trimIndent(), account, topic, topic,
        )
        queueDelivery(account, NotificationKind.MENTION, topic)
    }

    fun mentionDigestAdded(account: Long, digest: Long) {
        jdbc.update(
            """
            INSERT INTO prayer_notifications (account_id, kind, target_id, digest_id, created_at)
            VALUES (?, 'MENTION_DIGEST', ?, ?, UTC_TIMESTAMP(6))
            """.trimIndent(), account, digest, digest,
        )
        queueDelivery(account, NotificationKind.MENTION_DIGEST, digest)
    }

    // The originating change, inbox item, and delivery requests commit together.
    fun groupInvited(group: Long, recipient: Long) {
        val inserted = jdbc.update(
            """
            INSERT IGNORE INTO prayer_notifications (account_id, kind, target_id, group_id, created_at)
            SELECT account_id, 'GROUP_INVITE', group_id, group_id, created_at
            FROM prayer_group_invitations WHERE group_id = ? AND account_id = ? AND decision IS NULL
            """.trimIndent(), group, recipient,
        )
        if (inserted != 0) queueDelivery(recipient, NotificationKind.GROUP_INVITE, group)
    }

    fun commentAdded(actor: Long, topic: Long, comment: Long, parent: Long?) {
        val owner = jdbc.queryForObject("SELECT author_id FROM prayer_feed_topics WHERE id = ?", Long::class.java, topic)!!
        val parentAuthor = parent?.let {
            jdbc.queryForObject("SELECT author_id FROM prayer_topic_comments WHERE id = ?", Long::class.java, it)
        }
        val recipients = mutableMapOf(owner to NotificationKind.COMMENT)
        if (parentAuthor != null) recipients[parentAuthor] = NotificationKind.REPLY
        recipients.remove(actor)
        for ((recipient, kind) in recipients) {
            val inserted = jdbc.update(
                """
                INSERT IGNORE INTO prayer_notifications (account_id, kind, target_id, topic_id, comment_id)
                SELECT a.id, ?, ?, t.id, ? FROM accounts a JOIN prayer_feed_topics t ON t.id = ?
                WHERE a.id = ? AND a.withdrawal_requested_at IS NULL AND (${PrayerTopics.accessFor("a.id")})
                """.trimIndent(), kind.name, comment, comment, topic, recipient,
            )
            if (inserted != 0) queueDelivery(recipient, kind, comment)
        }
    }

    @Scheduled(fixedDelay = 15_000)
    fun publishStartedRooms() {
        val due = jdbc.query(
            "SELECT id FROM prayer_rooms WHERE notification_due_at <= UTC_TIMESTAMP(6) ORDER BY notification_due_at LIMIT 30",
            { row, _ -> row.getLong(1) },
        )
        for (room in due) transactions.executeWithoutResult {
            val openRoom = jdbc.query(
                """
                SELECT owner_id, ends_at IS NULL OR ends_at > UTC_TIMESTAMP(6) AS is_open
                FROM prayer_rooms WHERE id = ? AND notification_due_at <= UTC_TIMESTAMP(6) FOR UPDATE
                """.trimIndent(), { row, _ -> row.getLong(1) to row.getBoolean(2) }, room,
            ).firstOrNull() ?: return@executeWithoutResult
            jdbc.update("UPDATE prayer_rooms SET notification_due_at = NULL, start_notified = TRUE WHERE id = ?", room)
            if (!openRoom.second) return@executeWithoutResult

            val recipients = jdbc.query(
                """
                SELECT a.id FROM accounts a JOIN (
                    SELECT account_id FROM prayer_room_guests WHERE room_id = ?
                    UNION
                    SELECT m.account_id FROM prayer_room_groups g
                    JOIN prayer_group_members m ON m.group_id = g.group_id WHERE g.room_id = ?
                ) audience ON audience.account_id = a.id
                WHERE a.id <> ? AND a.withdrawal_requested_at IS NULL
                """.trimIndent(), { row, _ -> row.getLong(1) }, room, room, openRoom.first,
            )
            for (recipient in recipients) {
                val inserted = jdbc.update(
                    """
                    INSERT IGNORE INTO prayer_notifications (account_id, kind, target_id, room_id)
                    VALUES (?, 'ROOM_START', ?, ?)
                    """.trimIndent(), recipient, room, room,
                )
                if (inserted != 0) queueDelivery(recipient, NotificationKind.ROOM_START, room)
            }
        }
    }

    private fun queueDelivery(account: Long, kind: NotificationKind, target: Long) {
        jdbc.update(
            """
            INSERT INTO prayer_notification_deliveries (notification_id, endpoint_hash, retry_after, expires_at)
            SELECT n.id, s.endpoint_hash, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6) + INTERVAL 1 HOUR
            FROM prayer_notifications n JOIN web_push_subscriptions s ON s.account_id = n.account_id
            LEFT JOIN prayer_notification_preferences p ON p.account_id = n.account_id
            WHERE n.account_id = ? AND n.kind = ? AND n.target_id = ? AND ($pushEnabled)
            """.trimIndent(), account, kind.name, target,
        )
    }

    companion object {
        private const val pageSize = 25
        const val pushEnabled = """
            CASE n.kind
                WHEN 'GROUP_INVITE' THEN COALESCE(p.group_invite, TRUE)
                WHEN 'ROOM_START' THEN COALESCE(p.room_start, FALSE)
                WHEN 'MENTION' THEN COALESCE(p.mentions, TRUE)
                WHEN 'MENTION_DIGEST' THEN COALESCE(p.mention_digest, TRUE)
                ELSE COALESCE(p.comments, FALSE)
            END
        """
        const val visibleTargets = """
            LEFT JOIN prayer_feed_topics t ON t.id = n.topic_id
            LEFT JOIN prayer_groups g ON g.id = n.group_id
            LEFT JOIN prayer_rooms r ON r.id = n.room_id
            LEFT JOIN prayer_mention_digests dg ON dg.id = n.digest_id
        """
        val visible = """
            (g.id IS NOT NULL)
            OR (t.id IS NOT NULL AND (${PrayerTopics.accessFor("n.account_id")}))
            OR (r.id IS NOT NULL AND (${PrayerCommunity.roomAccessFor("n.account_id")}))
            OR dg.id IS NOT NULL
        """.trimIndent()
    }
}
