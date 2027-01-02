package com.moa.amenmoa.api.domain.feed

import com.moa.amenmoa.api.domain.group.GroupRequests
import com.moa.amenmoa.api.domain.notification.PrayerNotifications
import org.springframework.scheduling.annotation.Scheduled
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

internal data class GroupInvitation(val id: String, val name: String, val inviter: String)
internal data class InvitationDecision(val accept: Boolean)
internal data class GroupVisibility(val public: Boolean)
internal data class NewAnnouncement(val requestId: UUID, val body: String)
internal data class GroupAnnouncement(val id: String, val body: String, val createdAt: String)
internal data class NewPrayerRoom(
    val requestId: UUID,
    val title: String,
    val goalMinutes: Int? = null,
    val startsAt: Instant? = null,
    val endsAt: Instant? = null,
    val guestIds: List<Long> = emptyList(),
    val groupIds: List<Long> = emptyList(),
)
internal data class PrayerRoom(
    val id: String,
    val title: String,
    val goalMinutes: Int?,
    val startsAt: String?,
    val endsAt: String?,
    val activeCount: Int,
    val open: Boolean,
    val mine: Boolean,
    val restricted: Boolean,
    val liveStartedAt: String? = null,
)

internal enum class Greeting { WAVE, SMILE, HEART }
internal data class WaitingUpdate(val greeting: Greeting? = null)
internal data class WaitingMember(val id: String, val userName: String, val mine: Boolean, val greeting: String?)
internal data class LiveRoomMember(
    val id: String,
    val userName: String,
    val name: String?,
    val mine: Boolean,
    val avatarVersion: String?,
)
internal data class LiveRoomParticipants(
    val activeCount: Int,
    val people: List<LiveRoomMember>,
    val liveStartedAt: String? = null,
    val serverNow: String? = null,
)
internal data class LiveRoomInviteRequest(val accountIds: List<String>)
internal data class LiveRoomInviteResult(val invited: Int)

internal data class RoomAudience(val guests: Map<String, String>, val groupIds: List<String>)

@Service
internal class PrayerCommunity(
    private val jdbc: JdbcTemplate,
    private val requests: GroupRequests,
    private val notifications: PrayerNotifications,
    private val events: org.springframework.context.ApplicationEventPublisher,
) {
    fun publicGroups(viewer: Long): List<FeedGroup> = jdbc.query(
        """
        SELECT g.id, g.name, EXISTS (SELECT 1 FROM visible_accounts WHERE id = ? AND role = 'ADMIN') AS can_delete,
            EXISTS (SELECT 1 FROM prayer_group_requests r WHERE r.group_id = g.id AND r.account_id = ? AND r.pending = 1) AS pending
        FROM prayer_groups g
        WHERE g.is_public AND NOT EXISTS (
            SELECT 1 FROM prayer_group_members m WHERE m.group_id = g.id AND m.account_id = ?
        )
        ORDER BY g.id DESC LIMIT 50
        """.trimIndent(),
        { row, _ -> FeedGroup(row.getString("id"), row.getString("name"), null, public = true, joined = false,
            canDelete = row.getBoolean("can_delete"), pending = row.getBoolean("pending")) },
        viewer, viewer, viewer,
    )

    @Transactional
    fun joinPublicGroup(viewer: Long, group: Long) {
        val available = jdbc.query(
            "SELECT id FROM prayer_groups WHERE id = ? AND is_public FOR UPDATE",
            { row, _ -> row.getLong(1) }, group,
        ).isNotEmpty()
        if (!available) unavailableGroup()
        requests.submit(viewer, group)
    }

    @Transactional
    fun setVisibility(viewer: Long, group: Long, request: GroupVisibility) {
        if (!ownsGroup(viewer, group)) unavailableGroup()
        jdbc.update("UPDATE prayer_groups SET is_public = ? WHERE id = ?", request.public, group)
    }

    fun invitations(viewer: Long, group: Long? = null): List<GroupInvitation> = jdbc.query(
        """
        SELECT g.id, g.name, a.nickname
        FROM prayer_group_invitations i
        JOIN prayer_groups g ON g.id = i.group_id
        JOIN visible_accounts a ON a.id = g.owner_id AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$viewer AND bp.other_id=a.id)
        WHERE i.account_id = ? AND i.decision IS NULL AND (? IS NULL OR i.group_id = ?)
          AND NOT EXISTS (SELECT 1 FROM prayer_group_members m WHERE m.group_id = g.id AND m.account_id = i.account_id)
        ORDER BY i.created_at DESC, g.id DESC LIMIT 50
        """.trimIndent(),
        { row, _ -> GroupInvitation(row.getString("id"), row.getString("name"), row.getString("nickname")) },
        viewer, group, group,
    )

    @Transactional
    fun decideInvitation(viewer: Long, group: Long, request: InvitationDecision) {
        requests.lock(group)
        val status = if (request.accept) "ACCEPTED" else "DECLINED"
        val invitation = jdbc.query(
            "SELECT COALESCE(decision, 'PENDING') FROM prayer_group_invitations WHERE group_id = ? AND account_id = ? FOR UPDATE",
            { row, _ -> row.getString(1) }, group, viewer,
        ).firstOrNull() ?: unavailableGroup()
        if (invitation == status) {
            notifications.markInvitationRead(viewer, group)
            return
        }
        if (invitation != "PENDING") throw FeedFailure(HttpStatus.CONFLICT, "이미 응답한 초대예요.")
        if (request.accept) return requests.submit(viewer, group)
        jdbc.update("UPDATE prayer_group_invitations SET decision = ? WHERE group_id = ? AND account_id = ?", status, group, viewer)
        notifications.markInvitationRead(viewer, group)
    }

    @Transactional(readOnly = true)
    fun announcements(viewer: Long, group: Long): List<GroupAnnouncement> {
        if (!member(viewer, group)) unavailableGroup()
        return jdbc.query(
            "SELECT id, body, created_at FROM prayer_group_announcements WHERE group_id = ? ORDER BY id DESC LIMIT 20",
            { row, _ -> GroupAnnouncement(row.getString("id"), row.getString("body"), row.getObject("created_at", LocalDateTime::class.java).toInstant(ZoneOffset.UTC).toString()) },
            group,
        )
    }

    @Transactional
    fun announce(viewer: Long, group: Long, request: NewAnnouncement) {
        if (!ownsGroup(viewer, group)) unavailableGroup()
        val body = request.body.trim()
        if (body.length !in 1..1000) invalid("공지사항을 1~1000자로 입력해 주세요.")
        jdbc.update(
            """
            INSERT INTO prayer_group_announcements (group_id, request_id, body, created_at)
            VALUES (?, ?, ?, UTC_TIMESTAMP(6)) ON DUPLICATE KEY UPDATE id = id
            """.trimIndent(), group, request.requestId.toString(), body,
        )
    }

    fun rooms(viewer: Long): List<PrayerRoom> = jdbc.query(
        "$roomSelect WHERE $roomAccess AND (r.ends_at IS NULL OR r.ends_at > UTC_TIMESTAMP(6)) " +
            "ORDER BY active_count DESC, r.id DESC LIMIT 100",
        roomMapper, viewer, viewer, viewer, viewer, viewer,
    )

    @Transactional
    fun createRoom(viewer: Long, request: NewPrayerRoom): PrayerRoom {
        val (title, groups, guests) = validateRoom(viewer, request)
        val key = request.requestId.toString()
        val start = request.startsAt?.let { LocalDateTime.ofInstant(it, ZoneOffset.UTC) }
        val restricted = guests.isNotEmpty() || groups.isNotEmpty()
        val created = try {
            jdbc.update(
                """
                INSERT INTO prayer_rooms (owner_id, request_id, title, goal_minutes, restricted, starts_at, ends_at, notification_due_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, IF(?, COALESCE(?, UTC_TIMESTAMP(6)), NULL))
                """.trimIndent(), viewer, key, title, request.goalMinutes, restricted, start,
                request.endsAt?.let { LocalDateTime.ofInstant(it, ZoneOffset.UTC) }, restricted, start,
            )
            true
        } catch (_: DuplicateKeyException) {
            false
        }
        val id = jdbc.queryForObject(
            "SELECT id FROM prayer_rooms WHERE owner_id = ? AND request_id = ? FOR UPDATE",
            Long::class.java, viewer, key,
        )!!
        if (created) writeAudience(id, groups, guests)
        return roomById(viewer, id)
    }

    @Transactional(readOnly = true)
    fun roomAudience(viewer: Long, room: Long): RoomAudience {
        val owned = jdbc.queryForObject(
            "SELECT COUNT(*) FROM prayer_rooms WHERE id = ? AND owner_id = ?",
            Int::class.java, room, viewer,
        ) == 1
        if (!owned) unavailableRoom()
        val guests = jdbc.query(
            "SELECT a.id, a.nickname FROM prayer_room_guests p JOIN visible_accounts a ON a.id = p.account_id WHERE NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$viewer AND bp.other_id=a.id) AND p.room_id = ?",
            { row, _ -> row.getString("id") to row.getString("nickname") }, room,
        ).toMap()
        val groups = jdbc.query(
            "SELECT group_id FROM prayer_room_groups WHERE room_id = ?",
            { row, _ -> row.getString("group_id") }, room,
        )
        return RoomAudience(guests, groups)
    }

    @Transactional
    fun editRoom(viewer: Long, room: Long, request: NewPrayerRoom): PrayerRoom {
        val previousTitle = jdbc.query(
            "SELECT title FROM prayer_rooms WHERE id = ? AND owner_id = ? FOR UPDATE",
            { row, _ -> row.getString(1) }, room, viewer,
        ).singleOrNull() ?: unavailableRoom()
        val (title, groups, guests) = validateRoom(viewer, request, editing = true)
        val restricted = guests.isNotEmpty() || groups.isNotEmpty()
        val start = request.startsAt?.let { LocalDateTime.ofInstant(it, ZoneOffset.UTC) }
        jdbc.update(
            """
            UPDATE prayer_rooms SET title = ?, goal_minutes = ?, restricted = ?, starts_at = ?, ends_at = ?,
                notification_due_at = IF(? AND NOT start_notified, COALESCE(?, UTC_TIMESTAMP(6)), NULL)
            WHERE id = ?
            """.trimIndent(), title, request.goalMinutes, restricted, start,
            request.endsAt?.let { LocalDateTime.ofInstant(it, ZoneOffset.UTC) }, restricted, start, room,
        )
        if (restricted || previousTitle != title) {
            jdbc.update("DELETE FROM prayer_room_links WHERE room_id = ?", room)
        }
        jdbc.update("DELETE FROM prayer_room_groups WHERE room_id = ?", room)
        jdbc.update("DELETE FROM prayer_room_guests WHERE room_id = ?", room)
        writeAudience(room, groups, guests)
        jdbc.update(
            """
            DELETE p FROM prayer_room_presence p
            JOIN prayer_rooms r ON r.id = p.room_id
            WHERE p.room_id = ? AND (
                NOT $roomOpen OR (r.restricted AND p.account_id <> r.owner_id
                    AND NOT EXISTS (SELECT 1 FROM prayer_room_guests g WHERE g.room_id = r.id AND g.account_id = p.account_id)
                    AND NOT EXISTS (SELECT 1 FROM prayer_room_groups g JOIN prayer_group_members m ON m.group_id = g.group_id
                                    WHERE g.room_id = r.id AND m.account_id = p.account_id))
            )
            """.trimIndent(), room,
        )
        events.publishEvent(RoomChanged(room))
        return roomById(viewer, room)
    }

    @Transactional
    fun deleteRoom(viewer: Long, room: Long) {
        if (jdbc.update("DELETE FROM prayer_rooms WHERE id = ? AND owner_id = ?", room, viewer) == 0) unavailableRoom()
        events.publishEvent(RoomChanged(room))
    }

    fun roomDetails(viewer: Long, id: Long): PrayerRoom =
        jdbc.query("$roomSelect WHERE r.id = ? AND $roomAccess", roomMapper, viewer, id, viewer, viewer, viewer, viewer)
            .firstOrNull() ?: unavailableRoom()

    private fun roomById(viewer: Long, id: Long): PrayerRoom =
        jdbc.query("$roomSelect WHERE r.id = ?", roomMapper, viewer, id).single()

    private fun validateRoom(viewer: Long, request: NewPrayerRoom, editing: Boolean = false): Triple<String, Set<Long>, Set<Long>> {
        val title = request.title.trim()
        if (title.length !in 1..80) invalid("기도방 이름을 1~80자로 입력해 주세요.")
        if (request.goalMinutes != null && request.goalMinutes !in 1..1440) invalid("목표 시간은 1~1440분으로 입력해 주세요.")
        val groups = request.groupIds.toSortedSet()
        val guests = request.guestIds.toSortedSet() - viewer
        if (groups.size > 20 || guests.size > 50) invalid("모임은 최대 20개, 친구는 최대 50명까지 추가할 수 있어요.")
        for (group in groups) if (!member(viewer, group, lock = true)) unavailableGroup()
        if (guests.any { jdbc.queryForList(
                "SELECT 1 FROM blocked_pairs WHERE viewer_id=? AND other_id=?", viewer, it,
            ).isNotEmpty() }) unavailableRoom()
        val end = request.endsAt
        val start = request.startsAt
        if (end != null && ((!editing && !end.isAfter(Instant.now())) || (start != null && !end.isAfter(start)))) {
            invalid("종료 시간은 지금과 시작 시간보다 뒤로 설정해 주세요.")
        }
        return Triple(title, groups, guests)
    }

    private fun writeAudience(room: Long, groups: Set<Long>, guests: Set<Long>) {
        for (group in groups) jdbc.update(
            "INSERT INTO prayer_room_groups (room_id, group_id) VALUES (?, ?)",
            room, group,
        )
        for (guest in guests) jdbc.update(
            "INSERT INTO prayer_room_guests (room_id, account_id) SELECT ?, id FROM visible_accounts WHERE id = ?",
            room, guest,
        )
    }

    @Transactional
    fun waitInRoom(viewer: Long, room: Long, session: UUID, update: WaitingUpdate): List<WaitingMember> {
        val allowed = jdbc.query(
            """SELECT r.id FROM prayer_rooms r WHERE r.id=? AND $roomAccess
               AND r.starts_at > UTC_TIMESTAMP(6) AND (r.ends_at IS NULL OR r.ends_at > UTC_TIMESTAMP(6)) FOR SHARE""",
            { row, _ -> row.getLong(1) }, room, viewer, viewer, viewer, viewer)
        if (allowed.isEmpty()) unavailableRoom()
        jdbc.update(
            """INSERT INTO prayer_room_waiting(room_id,account_id,session_id,greeting,expires_at)
               VALUES (?,?,?,?,UTC_TIMESTAMP(6) + INTERVAL 30 SECOND)
               ON DUPLICATE KEY UPDATE greeting=?, expires_at=UTC_TIMESTAMP(6) + INTERVAL 30 SECOND""",
            room, viewer, session.toString(), update.greeting?.name, update.greeting?.name)
        events.publishEvent(RoomChanged(room))
        return jdbc.query(
            """SELECT a.id,a.nickname,MAX(p.greeting) AS greeting
               FROM prayer_room_waiting p JOIN visible_accounts a ON a.id=p.account_id
               JOIN prayer_rooms r ON r.id=p.room_id
               WHERE r.id=? AND $activePresence
                 AND NOT EXISTS (SELECT 1 FROM blocked_pairs b WHERE b.viewer_id=? AND b.other_id=a.id)
               GROUP BY a.id,a.nickname ORDER BY a.nickname,a.id""",
            { row, _ -> WaitingMember(row.getString(1), row.getString(2), row.getLong(1)==viewer, row.getString(3)) },
            room, viewer)
    }

    @Transactional
    fun leaveWaiting(viewer: Long, room: Long, session: UUID) {
        jdbc.update("DELETE FROM prayer_room_waiting WHERE room_id=? AND account_id=? AND session_id=?",
            room, viewer, session.toString())
        events.publishEvent(RoomChanged(room))
    }

    @Scheduled(fixedDelay = 60000)
    fun clearWaiting() {
        jdbc.update("DELETE FROM prayer_room_waiting WHERE expires_at <= UTC_TIMESTAMP(6) LIMIT 1000")
    }

    @Transactional
    fun updatePresence(viewer: Long, room: Long, session: UUID) {
        val available = jdbc.query(
            "SELECT r.id FROM prayer_rooms r WHERE r.id = ? AND $roomAccess AND $roomOpen FOR SHARE",
            { row, _ -> row.getLong(1) }, room, viewer, viewer, viewer, viewer,
        ).isNotEmpty()
        if (!available) throw FeedFailure(HttpStatus.NOT_FOUND, "참여할 수 있는 기도방이 아니에요.")
        val inserted = jdbc.update(
            """
            INSERT INTO prayer_room_presence (room_id, account_id, session_id, started_at, expires_at)
            VALUES (?, ?, ?, UTC_TIMESTAMP(6), DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 120 SECOND))
            ON DUPLICATE KEY UPDATE expires_at = DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 120 SECOND)
            """.trimIndent(), room, viewer, session.toString(),
        )
        if (inserted == 1) events.publishEvent(RoomChanged(room))
    }

    @Transactional(readOnly = true)
    fun liveParticipants(viewer: Long, room: Long): LiveRoomParticipants {
        val details = roomDetails(viewer, room)
        val serverNow = jdbc.queryForObject("SELECT UTC_TIMESTAMP(6)", LocalDateTime::class.java)!!
            .toInstant(ZoneOffset.UTC).toString()
        if (details.activeCount == 0) {
            return LiveRoomParticipants(0, emptyList(), details.liveStartedAt, serverNow)
        }
        val people = jdbc.query(
            """
            SELECT DISTINCT a.id, a.nickname, a.name, a.avatar_version
            FROM prayer_room_presence p JOIN visible_accounts a ON a.id = p.account_id
            JOIN prayer_rooms r ON r.id = p.room_id
            WHERE NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$viewer AND bp.other_id=a.id) AND r.id = ? AND $activePresence ORDER BY a.nickname, a.id LIMIT 100
            """.trimIndent(), { row, _ ->
                LiveRoomMember(
                    row.getString(1), row.getString(2), row.getString(3),
                    row.getLong(1) == viewer, row.getString("avatar_version"),
                )
            }, room,
        )
        return LiveRoomParticipants(details.activeCount, people, details.liveStartedAt, serverNow)
    }

    @Transactional
    fun inviteToLiveRoom(viewer: Long, room: Long, request: LiveRoomInviteRequest): LiveRoomInviteResult {
        val invalidInvite = "초대할 팔로잉 계정을 확인해 주세요."
        if (request.accountIds.size !in 1..50) invalid(invalidInvite)
        val recipients = request.accountIds.map {
            it.toLongOrNull()?.takeIf { id -> id > 0 && id != viewer } ?: invalid(invalidInvite)
        }.distinct()
        val restricted = jdbc.query(
            """
            SELECT r.restricted FROM prayer_rooms r
            WHERE r.id = ? AND $roomOpen AND (NOT r.restricted OR r.owner_id = ?)
              AND EXISTS (SELECT 1 FROM prayer_room_presence p JOIN visible_accounts a ON a.id = p.account_id
                  WHERE p.room_id = r.id AND p.account_id = ? AND $activePresence)
            FOR UPDATE
            """.trimIndent(), { row, _ -> row.getBoolean(1) }, room, viewer, viewer,
        ).firstOrNull() ?: throw FeedFailure(HttpStatus.FORBIDDEN, "현재 기도방에서 초대할 권한이 없어요.")
        val invited = recipients.count { recipient ->
            val available = jdbc.query(
                """
                SELECT a.id FROM prayer_follows f JOIN visible_accounts a ON a.id = f.followed_id
                WHERE f.follower_id = ? AND a.id = ? AND a.withdrawal_requested_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM prayer_room_presence p
                      WHERE p.room_id = ? AND p.account_id = a.id AND p.expires_at > UTC_TIMESTAMP(6))
                """.trimIndent(), { row, _ -> row.getLong(1) }, viewer, recipient, room,
            ).isNotEmpty()
            if (!available) return@count false
            if (restricted) jdbc.update(
                "INSERT IGNORE INTO prayer_room_guests (room_id, account_id) VALUES (?, ?)", room, recipient,
            )
            notifications.liveRoomInvite(viewer, recipient, room)
        }
        return LiveRoomInviteResult(invited)
    }

    @Transactional
    fun leaveRoom(viewer: Long, room: Long, session: UUID) {
        val owner = jdbc.query("SELECT owner_id FROM prayer_rooms WHERE id=? FOR UPDATE",
            { row, _ -> row.getLong(1) }, room).firstOrNull() ?: return
        val left = jdbc.update("DELETE FROM prayer_room_presence WHERE room_id = ? AND account_id = ? AND session_id = ?", room, viewer, session.toString())
        if (left == 0) return
        events.publishEvent(RoomChanged(room))
        // A guest leaving an unused room must not close it for its creator.
        if (owner == viewer) {
            jdbc.update("UPDATE prayer_rooms SET host_left=TRUE WHERE id=?", room)
        }
        jdbc.update(
            """UPDATE prayer_rooms SET ends_at=UTC_TIMESTAMP(6), notification_due_at=NULL
               WHERE id=? AND host_left AND (ends_at IS NULL OR ends_at>UTC_TIMESTAMP(6))
               AND NOT EXISTS (SELECT 1 FROM prayer_room_presence WHERE room_id=? AND expires_at>UTC_TIMESTAMP(6))""",
            room, room)
    }

    private fun ownsGroup(viewer: Long, group: Long): Boolean = jdbc.query(
        "SELECT id FROM prayer_groups WHERE id = ? AND owner_id = ? FOR UPDATE",
        { row, _ -> row.getLong(1) }, group, viewer,
    ).isNotEmpty()

    private fun member(viewer: Long, group: Long, lock: Boolean = false): Boolean {
        val sql = "SELECT 1 FROM prayer_group_members WHERE account_id = ? AND group_id = ?"
        return jdbc.query(if (lock) "$sql FOR SHARE" else sql, { row, _ -> row.getInt(1) }, viewer, group).isNotEmpty()
    }

    private fun unavailableRoom(): Nothing = throw FeedFailure(HttpStatus.NOT_FOUND, "기도방을 찾을 수 없어요.")
    private fun unavailableGroup(): Nothing = throw FeedFailure(HttpStatus.NOT_FOUND, "모임을 찾을 수 없어요.")
    private fun invalid(message: String): Nothing = throw FeedFailure(HttpStatus.BAD_REQUEST, message)

    companion object {
        private val roomAccess = roomAccessFor("?")

        fun roomAccessFor(account: String) = """
            EXISTS (SELECT 1 FROM visible_accounts owner_account WHERE owner_account.id=r.owner_id) AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=r.owner_id)
            AND (NOT r.restricted OR r.owner_id = $account
                OR EXISTS (SELECT 1 FROM prayer_room_guests invited WHERE invited.room_id = r.id AND invited.account_id = $account)
                OR EXISTS (SELECT 1 FROM prayer_room_groups g JOIN prayer_group_members m ON m.group_id = g.group_id
                           WHERE g.room_id = r.id AND m.account_id = $account))
        """
        const val roomOpen = """
            ((r.starts_at IS NULL OR r.starts_at <= UTC_TIMESTAMP(6))
                AND (r.ends_at IS NULL OR r.ends_at > UTC_TIMESTAMP(6)))
        """
        internal val activePresence = """
            p.expires_at > UTC_TIMESTAMP(6) AND a.withdrawal_requested_at IS NULL
              AND ${roomAccessFor("p.account_id")}
        """
        internal val liveStartedAtSelect = """
            IF(r.goal_minutes IS NULL AND $roomOpen,
                COALESCE(
                    (SELECT MIN(p.started_at)
                     FROM prayer_room_presence p JOIN visible_accounts a ON a.id = p.account_id
                     WHERE p.room_id = r.id AND p.account_id = r.owner_id AND $activePresence),
                    IF(r.starts_at IS NOT NULL AND r.starts_at <= UTC_TIMESTAMP(6), r.starts_at, NULL),
                    (SELECT MIN(p.started_at)
                     FROM prayer_room_presence p JOIN visible_accounts a ON a.id = p.account_id
                     WHERE p.room_id = r.id AND $activePresence)
                ),
                NULL)
        """
        private val roomSelect = """
            SELECT r.id, r.title, r.goal_minutes, r.starts_at, r.ends_at, r.restricted,
                $roomOpen AS room_open, r.owner_id = ? AS mine,
                IF($roomOpen, (SELECT COUNT(DISTINCT p.account_id)
                 FROM prayer_room_presence p JOIN visible_accounts a ON a.id = p.account_id
                 WHERE p.room_id = r.id AND $activePresence), 0) AS active_count,
                $liveStartedAtSelect AS live_started_at
            FROM prayer_rooms r
        """
        val roomMapper = RowMapper { row, _ ->
            PrayerRoom(
                row.getString("id"), row.getString("title"),
                row.getObject("goal_minutes", Int::class.javaObjectType),
                row.getObject("starts_at", LocalDateTime::class.java)?.toInstant(ZoneOffset.UTC)?.toString(),
                row.getObject("ends_at", LocalDateTime::class.java)?.toInstant(ZoneOffset.UTC)?.toString(),
                row.getInt("active_count"), row.getBoolean("room_open"), row.getBoolean("mine"), row.getBoolean("restricted"),
                row.getObject("live_started_at", LocalDateTime::class.java)?.toInstant(ZoneOffset.UTC)?.toString(),
            )
        }
    }
}
