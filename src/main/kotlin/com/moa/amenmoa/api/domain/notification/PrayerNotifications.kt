package com.moa.amenmoa.api.domain.notification

import com.moa.amenmoa.api.domain.feed.FeedFailure
import com.moa.amenmoa.api.domain.feed.PrayerCommunity
import com.moa.amenmoa.api.domain.prayer.PrayerTopics
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate

internal enum class NotificationKind { GROUP_REQUEST, GROUP_APPROVED, GROUP_REJECTED, GROUP_REMOVED, GROUP_INVITE, COMMENT, TAG_COMMENT, TAG_REACTION, REPLY, ROOM_START, ROOM_INVITE, MENTION, MENTION_DIGEST, FOLLOW, TOPIC_TIMER_START, TOPIC_TIMER_FINISH, TOPIC_HEART, PRAYER_GOAL, PRAYER_ANSWER, ANSWER_REMINDER }

internal enum class PushPreviewMode { FULL, TITLE, HIDDEN }

internal data class NotificationPreferences(
    val groupInvite: Boolean,
    val comments: Boolean,
    val roomStart: Boolean,
    val mentions: Boolean? = null,
    val mentionDigest: Boolean? = null,
    val followAlerts: Boolean? = null,
    val sharePrayerStart: Boolean? = null,
    val notificationPreviews: Boolean? = null,
    val pushPreviews: Boolean? = null,
    val pushPreviewMode: PushPreviewMode? = null,
    val heartAlerts: Boolean? = null,
    val timerStartAlerts: Boolean? = null,
    val roomInvite: Boolean? = null,
)

internal data class PrayerNotification(
    val id: String,
    val kind: NotificationKind,
    val targetId: String,
    val title: String,
    val createdAt: String,
    val read: Boolean,
    val previewEnabled: Boolean,
    val preview: String?,
    val commentId: String?,
    val durationSeconds: Int? = null,
    val answerId: String? = null,
)

internal data class PrayerNotificationPage(val items: List<PrayerNotification>, val nextBefore: String?)
internal data class NotificationCount(val unreadCount: Int)

@Service
internal class PrayerNotifications(
    private val jdbc: JdbcTemplate,
    private val transactions: TransactionTemplate,
) {
    fun list(account: Long, before: Long?, id: Long? = null): PrayerNotificationPage {
        val rows = jdbc.query(
            """
            SELECT n.id, n.kind, n.target_id, c.answer_id, COALESCE(n.group_id, n.topic_id, n.room_id, n.digest_id, n.follower_id, goal_event.account_id) AS destination,
                COALESCE(g.name, t.title, r.title, CAST(dg.prayer_day AS CHAR), follower.nickname, goal_actor.nickname) AS target_title,
                n.created_at, n.read_at IS NOT NULL AS is_read, n.comment_id,
                COALESCE(pref.notification_previews, TRUE) AS preview_enabled,
                CASE WHEN COALESCE(pref.notification_previews, TRUE) THEN COALESCE(
                    CAST(goal_event.goal_minutes AS CHAR),
                    ${actorLabel("timer_actor")},
                    ${actorLabel("finish_actor")},
                    CONCAT('@', COALESCE(heart_actor.nickname, room_inviter.nickname)),
                    LEFT(c.body, 180)
                ) END AS preview_text,
                CASE WHEN COALESCE(pref.notification_previews, TRUE) THEN finish_event.seconds END AS duration_seconds
            FROM prayer_notifications n
            $visibleTargets
            LEFT JOIN prayer_topic_comments c ON c.id = n.comment_id AND (c.author_id IS NULL OR EXISTS (SELECT 1 FROM visible_accounts commenter WHERE commenter.id=c.author_id AND commenter.withdrawal_requested_at IS NULL))
            LEFT JOIN prayer_notification_preferences pref ON pref.account_id = n.account_id
            WHERE n.account_id = ? AND n.id < ? AND (? IS NULL OR n.id = ?) AND ($visible)
            ORDER BY n.id DESC LIMIT ?
            """.trimIndent(),
            { row, _ ->
                PrayerNotification(
                    row.getString("id"), NotificationKind.valueOf(row.getString("kind")),
                    row.getString("destination"), row.getString("target_title"),
                    row.getObject("created_at", LocalDateTime::class.java).toInstant(ZoneOffset.UTC).toString(),
                    row.getBoolean("is_read"), row.getBoolean("preview_enabled"),
                    row.getString("preview_text"), row.getString("comment_id"),
                    row.getObject("duration_seconds", Int::class.javaObjectType),
                    row.getString("target_id").takeIf { row.getString("kind") == "PRAYER_ANSWER" } ?: row.getString("answer_id"),
                )
            }, account, before ?: Long.MAX_VALUE, id, id, pageSize + 1,
        )
        val page = rows.take(pageSize)
        return PrayerNotificationPage(page, if (rows.size > pageSize) page.last().id else null)
    }

    fun notification(account: Long, id: Long): PrayerNotification =
        list(account, null, id).items.firstOrNull()
            ?: throw FeedFailure(HttpStatus.NOT_FOUND, "알림을 찾을 수 없어요.")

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
        """
        SELECT group_invite, comments, room_start, room_invite, mentions, mention_digest, follow_alerts, share_prayer_start, notification_previews, push_previews, heart_alerts, timer_start_alerts, $previewMode AS effective_preview_mode
        FROM prayer_notification_preferences p WHERE account_id = ?
        """.trimIndent(),
        { row, _ -> NotificationPreferences(
            groupInvite = row.getBoolean("group_invite"),
            comments = row.getBoolean("comments"),
            roomStart = row.getBoolean("room_start"),
            roomInvite = row.getBoolean("room_invite"),
            mentions = row.getBoolean("mentions"),
            mentionDigest = row.getBoolean("mention_digest"),
            followAlerts = row.getBoolean("follow_alerts"),
            sharePrayerStart = row.getBoolean("share_prayer_start"),
            notificationPreviews = row.getBoolean("notification_previews"),
            pushPreviews = row.getBoolean("push_previews"),
            pushPreviewMode = PushPreviewMode.valueOf(row.getString("effective_preview_mode")),
            heartAlerts = row.getBoolean("heart_alerts"),
            timerStartAlerts = row.getBoolean("timer_start_alerts"),
        ) }, account,
    ).firstOrNull() ?: NotificationPreferences(
        groupInvite = true, comments = true, roomStart = true, roomInvite = true,
        mentions = true, mentionDigest = true, followAlerts = true, sharePrayerStart = true, notificationPreviews = true, pushPreviews = true, pushPreviewMode = PushPreviewMode.FULL, heartAlerts = true, timerStartAlerts = true,
    )

    fun savePreferences(account: Long, preferences: NotificationPreferences): NotificationPreferences {
        val enabled = preferences.pushPreviewMode?.let { it != PushPreviewMode.HIDDEN } ?: preferences.pushPreviews
        val mode = preferences.pushPreviewMode?.name
        jdbc.update(
            """
            INSERT INTO prayer_notification_preferences
                (account_id, group_invite, comments, room_start, mentions, mention_digest, follow_alerts, share_prayer_start, notification_previews, push_previews, heart_alerts, timer_start_alerts, push_preview_mode, room_invite)
            VALUES (?, ?, ?, ?, COALESCE(?, TRUE), COALESCE(?, TRUE), COALESCE(?, TRUE), COALESCE(?, TRUE), COALESCE(?, TRUE), COALESCE(?, TRUE), COALESCE(?, TRUE), COALESCE(?, TRUE), ?, COALESCE(?, TRUE))
            AS incoming ON DUPLICATE KEY UPDATE
                group_invite = incoming.group_invite, comments = incoming.comments, room_start = incoming.room_start,
                mentions = COALESCE(?, prayer_notification_preferences.mentions),
                mention_digest = COALESCE(?, prayer_notification_preferences.mention_digest),
                follow_alerts = COALESCE(?, prayer_notification_preferences.follow_alerts),
                share_prayer_start = COALESCE(?, prayer_notification_preferences.share_prayer_start),
                notification_previews = COALESCE(?, prayer_notification_preferences.notification_previews),
                push_previews = COALESCE(?, prayer_notification_preferences.push_previews),
                heart_alerts = COALESCE(?, prayer_notification_preferences.heart_alerts),
                timer_start_alerts = COALESCE(?, prayer_notification_preferences.timer_start_alerts),
                push_preview_mode = COALESCE(?, prayer_notification_preferences.push_preview_mode),
                room_invite = COALESCE(?, prayer_notification_preferences.room_invite)
            """.trimIndent(), account, preferences.groupInvite, preferences.comments, preferences.roomStart,
            preferences.mentions, preferences.mentionDigest, preferences.followAlerts, preferences.sharePrayerStart,
            preferences.notificationPreviews, enabled, preferences.heartAlerts, preferences.timerStartAlerts, mode, preferences.roomInvite,
            preferences.mentions, preferences.mentionDigest, preferences.followAlerts, preferences.sharePrayerStart,
            preferences.notificationPreviews, enabled, preferences.heartAlerts, preferences.timerStartAlerts, mode, preferences.roomInvite,
        )
        return preferences(account)
    }

    fun answerAdded(topic: Long, answer: Long) {
        jdbc.update(
            """
            INSERT INTO prayer_notifications (account_id, kind, target_id, topic_id, created_at)
            SELECT DISTINCT recorded.account_id, 'PRAYER_ANSWER', ?, t.id, UTC_TIMESTAMP(6)
            FROM prayer_records recorded JOIN prayer_feed_topics t ON t.id = recorded.topic_id
            JOIN visible_accounts a ON a.id = recorded.account_id AND a.withdrawal_requested_at IS NULL
            WHERE t.id = ? AND recorded.account_id <> t.author_id AND recorded.deleted_at IS NULL
              AND recorded.seconds > 0 AND (${PrayerTopics.accessFor("recorded.account_id")})
            """.trimIndent(), answer, topic,
        )
        enqueue("n.kind = 'PRAYER_ANSWER' AND n.target_id = ? AND n.topic_id = ?", answer, topic)
    }

    // Only explicit @tags subscribe to activity. A mention in prose is not a subscription.
    private fun taggedReaders(topic: Long, actor: Long): List<Long> = jdbc.query(
        """
        SELECT m.account_id FROM prayer_topic_mentions m
        JOIN prayer_feed_topics t ON t.id = m.topic_id
        JOIN visible_accounts a ON a.id = m.account_id AND a.withdrawal_requested_at IS NULL
        JOIN prayer_topic_tags tag ON tag.topic_id = t.id AND tag.tag_key = CONCAT('@', a.nickname_key)
        LEFT JOIN prayer_notification_preferences p ON p.account_id = a.id
        WHERE m.topic_id = ? AND m.account_id <> ? AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=m.account_id AND bp.other_id=$actor) AND COALESCE(p.mentions, TRUE)
          AND (${PrayerTopics.accessFor("m.account_id")})
        """.trimIndent(), { row, _ -> row.getLong(1) }, topic, actor,
    )

    fun topicReactionAdded(actor: Long, topic: Long, code: String) {
        val recipients = taggedReaders(topic, actor).associateWith { NotificationKind.TAG_REACTION }.toMutableMap()
        if (code == "HEART") {
            jdbc.query(
                """
                SELECT a.id FROM prayer_feed_topics t JOIN visible_accounts a ON a.id = t.author_id
                LEFT JOIN prayer_notification_preferences p ON p.account_id = a.id
                WHERE t.id = ? AND a.id <> ? AND a.withdrawal_requested_at IS NULL AND COALESCE(p.heart_alerts, TRUE)
                """.trimIndent(), { row, _ -> row.getLong(1) }, topic, actor,
            ).forEach { recipients[it] = NotificationKind.TOPIC_HEART }
        }
        if (recipients.isEmpty()) return
        // Reuse the per-topic, per-actor event, but deduplicate separately for each recipient.
        jdbc.update("INSERT IGNORE INTO prayer_topic_heart_events (topic_id, actor_id) VALUES (?, ?)", topic, actor)
        val event = jdbc.queryForObject(
            "SELECT id FROM prayer_topic_heart_events WHERE topic_id = ? AND actor_id = ? FOR SHARE",
            Long::class.java, topic, actor,
        )!!
        for ((recipient, kind) in recipients) {
            val inserted = jdbc.update(
                """
                INSERT IGNORE INTO prayer_notifications (account_id, kind, target_id, topic_id, heart_event_id, created_at)
                VALUES (?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                """.trimIndent(), recipient, kind.name, event, topic, event,
            )
            if (inserted != 0) queueDelivery(recipient, kind, event)
        }
    }

    fun followerAdded(follower: Long, recipient: Long) {
        // Called only for a newly inserted follow. Retire any earlier follow and its pending deliveries.
        jdbc.update(
            "DELETE FROM prayer_notifications WHERE account_id = ? AND kind = 'FOLLOW' AND target_id = ?",
            recipient, follower,
        )
        val inserted = jdbc.update(
            """
            INSERT INTO prayer_notifications (account_id, kind, target_id, follower_id, created_at)
            SELECT a.id, 'FOLLOW', ?, ?, UTC_TIMESTAMP(6) FROM visible_accounts a
            LEFT JOIN prayer_notification_preferences p ON p.account_id = a.id
            WHERE a.id = ? AND a.withdrawal_requested_at IS NULL AND COALESCE(p.follow_alerts, TRUE)
            """.trimIndent(), follower, follower, recipient,
        )
        if (inserted != 0) queueDelivery(recipient, NotificationKind.FOLLOW, follower)
    }

    fun topicTimerStarted(actor: Long, topic: Long, session: UUID) {
        val inserted = jdbc.update(
            """
            INSERT IGNORE INTO prayer_topic_timer_starts (actor_id, topic_id, session_id, actor_shared)
            SELECT actor.id, t.id, ?, TRUE FROM prayer_feed_topics t
            JOIN visible_accounts actor ON actor.id = ? AND actor.withdrawal_requested_at IS NULL
            JOIN visible_accounts author ON author.id = t.author_id AND author.withdrawal_requested_at IS NULL
            LEFT JOIN prayer_notification_preferences p ON p.account_id = actor.id
            LEFT JOIN prayer_notification_preferences receiver ON receiver.account_id = author.id
            WHERE t.id = ? AND author.id <> actor.id AND COALESCE(p.share_prayer_start, TRUE)
              AND COALESCE(receiver.timer_start_alerts, TRUE)
            """.trimIndent(), session.toString(), actor, topic,
        )
        if (inserted == 0) return
        val (event, recipient) = jdbc.queryForObject(
            """
            SELECT timer_event.id, t.author_id FROM prayer_topic_timer_starts timer_event
            JOIN prayer_feed_topics t ON t.id = timer_event.topic_id
            WHERE timer_event.actor_id = ? AND timer_event.topic_id = ? AND timer_event.session_id = ?
            """.trimIndent(),
            { row, _ -> row.getLong(1) to row.getLong(2) }, actor, topic, session.toString(),
        )
        jdbc.update(
            """
            INSERT INTO prayer_notifications (account_id, kind, target_id, topic_id, timer_start_id, created_at)
            VALUES (?, 'TOPIC_TIMER_START', ?, ?, ?, UTC_TIMESTAMP(6))
            """.trimIndent(), recipient, event, topic, event,
        )
        queueDelivery(recipient, NotificationKind.TOPIC_TIMER_START, event)
    }

    fun topicTimerFinished(actor: Long, topic: Long, entryId: String, seconds: Int) {
        if (seconds <= 0) return
        val inserted = jdbc.update(
            """
            INSERT IGNORE INTO prayer_topic_timer_finishes (actor_id, topic_id, entry_id, seconds)
            SELECT actor.id, t.id, ?, ? FROM prayer_feed_topics t
            JOIN visible_accounts actor ON actor.id = ? AND actor.withdrawal_requested_at IS NULL
            JOIN visible_accounts author ON author.id = t.author_id AND author.withdrawal_requested_at IS NULL
            LEFT JOIN prayer_notification_preferences p ON p.account_id = actor.id
            LEFT JOIN prayer_notification_preferences receiver ON receiver.account_id = author.id
            WHERE t.id = ? AND author.id <> actor.id AND COALESCE(p.share_prayer_start, TRUE)
              AND COALESCE(receiver.timer_start_alerts, TRUE)
            """.trimIndent(), entryId, seconds, actor, topic,
        )
        if (inserted == 0) return
        val (event, recipient) = jdbc.queryForObject(
            """
            SELECT finish_event.id, t.author_id FROM prayer_topic_timer_finishes finish_event
            JOIN prayer_feed_topics t ON t.id = finish_event.topic_id
            WHERE finish_event.actor_id = ? AND finish_event.entry_id = ?
            """.trimIndent(),
            { row, _ -> row.getLong(1) to row.getLong(2) }, actor, entryId,
        )
        jdbc.update(
            """
            INSERT INTO prayer_notifications (account_id, kind, target_id, topic_id, timer_finish_id, created_at)
            VALUES (?, 'TOPIC_TIMER_FINISH', ?, ?, ?, UTC_TIMESTAMP(6))
            """.trimIndent(), recipient, event, topic, event,
        )
        queueDelivery(recipient, NotificationKind.TOPIC_TIMER_FINISH, event)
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
    fun groupActivity(recipient: Long, group: Long, request: Long, kind: NotificationKind) {
        val inserted = jdbc.update(
            """
            INSERT IGNORE INTO prayer_notifications (account_id, kind, target_id, group_id, created_at)
            VALUES (?, ?, ?, ?, UTC_TIMESTAMP(6))
            """.trimIndent(), recipient, kind.name, request, group,
        )
        if (inserted != 0) queueDelivery(recipient, kind, request)
    }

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
        for (reader in taggedReaders(topic, actor)) recipients.putIfAbsent(reader, NotificationKind.TAG_COMMENT)
        if (parentAuthor != null) recipients[parentAuthor] = NotificationKind.REPLY
        recipients.remove(actor)
        for ((recipient, kind) in recipients) {
            val inserted = jdbc.update(
                """
                INSERT IGNORE INTO prayer_notifications (account_id, kind, target_id, topic_id, comment_id)
                SELECT a.id, ?, ?, t.id, ? FROM visible_accounts a JOIN prayer_feed_topics t ON t.id = ?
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
                SELECT a.id FROM visible_accounts a JOIN (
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

    fun liveRoomInvite(sender: Long, recipient: Long, room: Long): Boolean {
        val inserted = jdbc.update(
            """
            INSERT IGNORE INTO prayer_notifications (account_id, kind, target_id, room_id, room_inviter_id)
            VALUES (?, 'ROOM_INVITE', ?, ?, ?)
            """.trimIndent(), recipient, room, room, sender,
        ) != 0
        if (inserted) queueDelivery(recipient, NotificationKind.ROOM_INVITE, room)
        return inserted
    }

    fun goalAchieved(account: Long, event: Long) {
        val recipients = jdbc.query(
            """
            SELECT r.recipient_id FROM prayer_goal_recipients r
            JOIN prayer_follows f ON f.follower_id = r.recipient_id AND f.followed_id = r.account_id
            JOIN visible_accounts a ON a.id = r.recipient_id AND a.withdrawal_requested_at IS NULL
            WHERE r.account_id = ?
            """.trimIndent(), { row, _ -> row.getLong(1) }, account,
        )
        for (recipient in recipients) {
            jdbc.update(
                "INSERT INTO prayer_notifications (account_id, kind, target_id, goal_event_id) VALUES (?, 'PRAYER_GOAL', ?, ?)",
                recipient, event, event,
            )
            queueDelivery(recipient, NotificationKind.PRAYER_GOAL, event)
        }
    }

    internal fun queueDelivery(account: Long, kind: NotificationKind, target: Long) =
        enqueue("n.account_id = ? AND n.kind = ? AND n.target_id = ?", account, kind.name, target)

    // Both channels are enqueued inside the notification transaction, never during network I/O.
    private fun enqueue(filter: String, vararg args: Any) {
        for ((table, subscriptions, key) in listOf(
            Triple("prayer_notification_deliveries", "web_push_subscriptions", "endpoint_hash"),
            Triple("mobile_push_deliveries", "mobile_push_tokens", "token_id"),
        )) {
            val sourceKey = if (key == "token_id") "id" else key
            jdbc.update(
                """
                INSERT INTO $table (notification_id, $key, retry_after, expires_at)
                SELECT n.id, s.$sourceKey, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6) + INTERVAL 1 HOUR
                FROM prayer_notifications n JOIN $subscriptions s ON s.account_id = n.account_id
                LEFT JOIN prayer_notification_preferences p ON p.account_id = n.account_id
                WHERE $filter AND ($pushEnabled)
                """.trimIndent(), *args,
            )
        }
    }

    companion object {
        private const val pageSize = 25
        fun actorLabel(alias: String) =
            "IF($alias.nickname IS NULL, NULL, IF(NULLIF(TRIM($alias.name), '') IS NOT NULL, CONCAT(TRIM($alias.name), ' (@', $alias.nickname, ')'), CONCAT('@', $alias.nickname)))"
        const val previewMode = """
            CASE WHEN NOT COALESCE(p.push_previews, TRUE) THEN 'HIDDEN'
                WHEN p.push_preview_mode = 'TITLE' THEN 'TITLE'
                ELSE 'FULL'
            END
        """
        const val pushEnabled = """
            CASE n.kind
                WHEN 'GROUP_REQUEST' THEN COALESCE(p.group_invite, TRUE)
                WHEN 'GROUP_APPROVED' THEN COALESCE(p.group_invite, TRUE)
                WHEN 'GROUP_REJECTED' THEN COALESCE(p.group_invite, TRUE)
                WHEN 'GROUP_REMOVED' THEN COALESCE(p.group_invite, TRUE)
                WHEN 'GROUP_INVITE' THEN COALESCE(p.group_invite, TRUE)
                WHEN 'ROOM_START' THEN COALESCE(p.room_start, TRUE)
                WHEN 'ROOM_INVITE' THEN COALESCE(p.room_invite, TRUE)
                WHEN 'TAG_COMMENT' THEN COALESCE(p.mentions, TRUE) AND COALESCE(p.comments, TRUE)
                WHEN 'TAG_REACTION' THEN COALESCE(p.mentions, TRUE) AND COALESCE(p.heart_alerts, TRUE)
                WHEN 'MENTION' THEN COALESCE(p.mentions, TRUE)
                WHEN 'MENTION_DIGEST' THEN COALESCE(p.mention_digest, TRUE)
                WHEN 'FOLLOW' THEN COALESCE(p.follow_alerts, TRUE)
                WHEN 'TOPIC_TIMER_START' THEN COALESCE(p.timer_start_alerts, TRUE)
                WHEN 'TOPIC_TIMER_FINISH' THEN COALESCE(p.timer_start_alerts, TRUE)
                WHEN 'PRAYER_GOAL' THEN TRUE
                WHEN 'PRAYER_ANSWER' THEN TRUE
                WHEN 'ANSWER_REMINDER' THEN TRUE
                WHEN 'TOPIC_HEART' THEN COALESCE(p.heart_alerts, TRUE)
                ELSE COALESCE(p.comments, TRUE)
            END
        """
        const val visibleTargets = """
            LEFT JOIN prayer_goal_events goal_event ON goal_event.id = n.goal_event_id
            LEFT JOIN visible_accounts goal_actor ON goal_actor.id = goal_event.account_id AND goal_actor.withdrawal_requested_at IS NULL
            LEFT JOIN prayer_feed_topics t ON t.id = n.topic_id AND t.reported_at IS NULL AND NOT EXISTS (SELECT 1 FROM hidden_topics ht WHERE ht.topic_id=t.id AND ht.viewer_id=n.account_id)
            LEFT JOIN prayer_groups g ON g.id = n.group_id
            LEFT JOIN prayer_rooms r ON r.id = n.room_id
            LEFT JOIN visible_accounts room_inviter ON room_inviter.id = n.room_inviter_id AND room_inviter.withdrawal_requested_at IS NULL
            LEFT JOIN prayer_mention_digests dg ON dg.id = n.digest_id
            LEFT JOIN visible_accounts follower ON follower.id = n.follower_id AND follower.withdrawal_requested_at IS NULL
            LEFT JOIN prayer_topic_timer_starts started_event ON started_event.id = n.timer_start_id AND started_event.actor_shared
            LEFT JOIN visible_accounts timer_actor ON timer_actor.id = started_event.actor_id AND timer_actor.withdrawal_requested_at IS NULL
            LEFT JOIN prayer_topic_timer_finishes finish_event ON finish_event.id = n.timer_finish_id
            LEFT JOIN visible_accounts finish_actor ON finish_actor.id = finish_event.actor_id AND finish_actor.withdrawal_requested_at IS NULL
            LEFT JOIN prayer_topic_heart_events heart_event ON heart_event.id = n.heart_event_id
            LEFT JOIN visible_accounts heart_actor ON heart_actor.id = heart_event.actor_id AND heart_actor.withdrawal_requested_at IS NULL
        """
        val visible = """
            (g.id IS NOT NULL AND (n.kind <> 'GROUP_REQUEST' OR g.owner_id = n.account_id))
            OR (t.id IS NOT NULL
                AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=n.account_id AND
                    (bp.other_id IN (heart_actor.id,timer_actor.id,finish_actor.id)
                     OR EXISTS (SELECT 1 FROM prayer_topic_comments cm WHERE cm.id=n.comment_id AND cm.author_id=bp.other_id)))
                AND (${PrayerTopics.accessFor("n.account_id")})
                AND (n.kind NOT IN ('TOPIC_HEART', 'TAG_REACTION') OR heart_actor.nickname IS NOT NULL)
                AND (n.kind <> 'TOPIC_TIMER_FINISH' OR finish_actor.nickname IS NOT NULL))
            OR (r.id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=n.account_id AND bp.other_id=room_inviter.id) AND (${PrayerCommunity.roomAccessFor("n.account_id")}))
            OR dg.id IS NOT NULL
            OR (goal_actor.id IS NOT NULL AND EXISTS (
                SELECT 1 FROM prayer_goal_recipients gr JOIN prayer_follows gf
                    ON gf.followed_id = gr.account_id AND gf.follower_id = gr.recipient_id
                WHERE gr.account_id = goal_event.account_id AND gr.recipient_id = n.account_id
            ))
            OR (follower.nickname IS NOT NULL AND EXISTS (
                SELECT 1 FROM prayer_follows f WHERE f.follower_id = follower.id AND f.followed_id = n.account_id
            ))
        """.trimIndent()
    }
}
