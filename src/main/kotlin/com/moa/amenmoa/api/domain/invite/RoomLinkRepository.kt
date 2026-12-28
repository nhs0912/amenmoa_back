package com.moa.amenmoa.api.domain.invite

import com.moa.amenmoa.api.domain.feed.PrayerCommunity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

internal data class RoomPreview(val title: String, val active: Int)

@Repository
internal class RoomLinkRepository(private val jdbc: JdbcTemplate) {
    fun lockPublicRoom(id: Long): Long? = jdbc.query(
        """SELECT r.owner_id FROM prayer_rooms r JOIN visible_accounts a ON a.id=r.owner_id
           WHERE r.id=? AND NOT r.restricted AND a.withdrawal_requested_at IS NULL
           AND (r.ends_at IS NULL OR r.ends_at>UTC_TIMESTAMP(6)) FOR UPDATE""",
        { row, _ -> row.getLong(1) }, id,
    ).singleOrNull()

    fun revoke(id: Long) = jdbc.update("DELETE FROM prayer_room_links WHERE room_id=?", id)

    fun issue(id: Long, hash: ByteArray) = jdbc.update(
        "INSERT INTO prayer_room_links VALUES (?, ?, UTC_TIMESTAMP(6) + INTERVAL 24 HOUR)", id, hash,
    )

    fun find(hash: ByteArray, lock: Boolean = false) = jdbc.query(
        "SELECT room_id FROM prayer_room_links WHERE token_hash=? AND expires_at>UTC_TIMESTAMP(6)" +
            if (lock) " FOR UPDATE" else "",
        { row, _ -> row.getLong(1) }, hash,
    ).singleOrNull()

    fun preview(hash: ByteArray) = jdbc.query(
        """SELECT r.title, IF(${PrayerCommunity.roomOpen}, (
               SELECT COUNT(DISTINCT p.account_id) FROM prayer_room_presence p
               JOIN visible_accounts a ON a.id=p.account_id WHERE p.room_id=r.id
               AND p.expires_at>UTC_TIMESTAMP(6) AND a.withdrawal_requested_at IS NULL
           ), 0) FROM prayer_room_links l JOIN prayer_rooms r ON r.id=l.room_id
           JOIN visible_accounts owner_account ON owner_account.id=r.owner_id
           WHERE l.token_hash=? AND l.expires_at>UTC_TIMESTAMP(6) AND NOT r.restricted
           AND owner_account.withdrawal_requested_at IS NULL
           AND (r.ends_at IS NULL OR r.ends_at>UTC_TIMESTAMP(6))
           AND (SELECT COUNT(*) FROM prayer_room_link_visitors WHERE room_id=r.id)<100""",
        { row, _ -> RoomPreview(row.getString(1), row.getInt(2)) }, hash,
    ).singleOrNull()

    fun visitors(id: Long) = jdbc.query(
        "SELECT account_id FROM prayer_room_link_visitors WHERE room_id=? FOR UPDATE",
        { row, _ -> row.getLong(1) }, id,
    )

    fun record(id: Long, viewer: Long) = jdbc.update(
        "INSERT INTO prayer_room_link_visitors(room_id, account_id) VALUES (?, ?)", id, viewer,
    )
}
