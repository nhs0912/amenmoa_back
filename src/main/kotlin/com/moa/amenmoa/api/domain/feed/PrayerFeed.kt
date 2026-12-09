package com.moa.amenmoa.api.domain.feed

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.service.normalizeNickname
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

internal data class FeedPage(val items: List<FeedTopic>, val nextBefore: String?)
internal data class FeedTopic(
    val id: String,
    val author: String,
    val mine: Boolean,
    val title: String,
    val body: String,
    val visibility: TopicVisibility,
    val groupName: String?,
    val createdAt: String,
)
internal data class FollowedPerson(val id: String, val nickname: String)
internal data class FeedGroup(val id: String, val name: String, val inviteCode: String?)

@Service
internal class PrayerFeed(private val jdbc: JdbcTemplate) {
    fun timeline(account: Long, source: FeedSource, before: Long?): FeedPage {
        val own = "t.author_id = ?"
        val following = """
            (t.visibility = 'FOLLOWERS' AND EXISTS (
                SELECT 1 FROM prayer_follows f WHERE f.follower_id = ? AND f.followed_id = t.author_id
            ))
        """.trimIndent()
        val groups = """
            (t.visibility = 'GROUP' AND EXISTS (
                SELECT 1 FROM prayer_group_members m WHERE m.account_id = ? AND m.group_id = t.group_id
            ))
        """.trimIndent()
        val (scope, viewers) = when (source) {
            FeedSource.ALL -> "($own OR $following OR $groups)" to listOf(account, account, account)
            FeedSource.FOLLOWING -> following to listOf(account)
            FeedSource.GROUPS -> groups to listOf(account)
            FeedSource.MINE -> own to listOf(account)
        }
        val rows = jdbc.query(
            """
            $topicSelect
            WHERE t.id < ? AND $scope
            ORDER BY t.id DESC LIMIT ?
            """.trimIndent(),
            topicMapper(account), before ?: Long.MAX_VALUE, *viewers.toTypedArray(), pageSize + 1,
        )
        val page = rows.take(pageSize)
        return FeedPage(page, if (rows.size > pageSize) page.last().id else null)
    }

    @Transactional
    fun publish(account: Long, post: NewTopic): FeedTopic {
        val key = post.requestId.toString()
        val title = requiredText(post.title, 120, "기도제목은 1~120자로 입력해 주세요.")
        val body = post.body.trim()
        if (body.length > 3000) invalid("내용은 3000자까지 입력할 수 있어요.")
        existingTopic(account, key)?.let { return it }
        if (post.visibility == TopicVisibility.GROUP) {
            val group = post.groupId ?: invalid("공유할 모임을 골라 주세요.")
            val member = jdbc.query(
                "SELECT group_id FROM prayer_group_members WHERE account_id = ? AND group_id = ? FOR SHARE",
                { row, _ -> row.getLong(1) }, account, group,
            ).isNotEmpty()
            if (!member) throw FeedFailure(HttpStatus.FORBIDDEN, "가입한 모임에만 공유할 수 있어요.")
        } else if (post.groupId != null) {
            invalid("모임 공유를 선택해 주세요.")
        }
        jdbc.update(
            """
            INSERT INTO prayer_feed_topics (author_id, request_id, title, body, visibility, group_id, created_at)
            VALUES (?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE id = id
            """.trimIndent(),
            account, key, title, body, post.visibility.name, post.groupId,
        )
        return checkNotNull(existingTopic(account, key, lock = true))
    }

    fun following(account: Long): List<FollowedPerson> = jdbc.query(
        """
        SELECT a.id, a.nickname FROM prayer_follows f JOIN accounts a ON a.id = f.followed_id
        WHERE f.follower_id = ? ORDER BY a.nickname, a.id
        """.trimIndent(),
        { row, _ -> FollowedPerson(row.getString("id"), row.getString("nickname")) }, account,
    )

    fun follow(account: Long, nickname: String) {
        val key = try {
            normalizeNickname(nickname).key
        } catch (_: AccountException) {
            invalid("팔로우할 친구의 닉네임을 확인해 주세요.")
        }
        val id = jdbc.query(
            "SELECT id FROM accounts WHERE nickname_key = ?",
            { row, _ -> row.getLong("id") }, key,
        ).firstOrNull() ?: throw FeedFailure(HttpStatus.NOT_FOUND, "해당 닉네임의 친구를 찾지 못했어요.")
        if (id == account) invalid("내 계정은 팔로우할 수 없어요.")
        jdbc.update(
            """
            INSERT INTO prayer_follows (follower_id, followed_id) VALUES (?, ?)
            ON DUPLICATE KEY UPDATE followed_id = followed_id
            """.trimIndent(),
            account, id,
        )
    }

    fun unfollow(account: Long, followed: Long) {
        jdbc.update("DELETE FROM prayer_follows WHERE follower_id = ? AND followed_id = ?", account, followed)
    }

    fun groups(account: Long): List<FeedGroup> = jdbc.query(
        """
        SELECT g.id, g.name, IF(g.owner_id = m.account_id, g.invite_code, NULL) AS invite_code
        FROM prayer_group_members m JOIN prayer_groups g ON g.id = m.group_id
        WHERE m.account_id = ? ORDER BY g.name, g.id
        """.trimIndent(),
        groupMapper, account,
    )

    @Transactional
    fun createGroup(account: Long, request: NewGroup): FeedGroup {
        val name = requiredText(request.name, 60, "모임 이름은 1~60자로 입력해 주세요.")
        val invite = UUID.randomUUID().toString().replace("-", "")
        val key = request.requestId.toString()
        jdbc.update(
            """
            INSERT INTO prayer_groups (owner_id, name, invite_code, request_id) VALUES (?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE id = id
            """.trimIndent(),
            account, name, invite, key,
        )
        val group = jdbc.query(
            "SELECT id, name, invite_code FROM prayer_groups WHERE owner_id = ? AND request_id = ? FOR UPDATE",
            groupMapper, account, key,
        ).single()
        addMembership(account, group.id.toLong())
        return group
    }

    @Transactional
    fun join(account: Long, inviteCode: String) {
        val code = inviteCode.trim().lowercase(Locale.ROOT)
        if (!code.matches(Regex("[0-9a-f]{32}"))) invalid("모임 초대 코드를 확인해 주세요.")
        val id = jdbc.query(
            "SELECT id FROM prayer_groups WHERE invite_code = ? FOR SHARE",
            { row, _ -> row.getLong("id") }, code,
        ).firstOrNull() ?: throw FeedFailure(HttpStatus.NOT_FOUND, "초대 코드에 해당하는 모임이 없어요.")
        addMembership(account, id)
    }

    fun leave(account: Long, group: Long) {
        val removed = jdbc.update(
            """
            DELETE m FROM prayer_group_members m JOIN prayer_groups g ON g.id = m.group_id
            WHERE m.account_id = ? AND g.id = ? AND g.owner_id <> ?
            """.trimIndent(),
            account, group, account,
        )
        if (removed == 0 && jdbc.queryForObject(
                "SELECT COUNT(*) FROM prayer_groups WHERE id = ? AND owner_id = ?",
                Int::class.java, group, account,
            ) == 1
        ) invalid("모임장은 이 화면에서 모임을 나갈 수 없어요.")
    }

    private fun addMembership(account: Long, group: Long) {
        jdbc.update(
            """
            INSERT INTO prayer_group_members (account_id, group_id) VALUES (?, ?)
            ON DUPLICATE KEY UPDATE group_id = group_id
            """.trimIndent(),
            account, group,
        )
    }

    private fun existingTopic(account: Long, key: String, lock: Boolean = false): FeedTopic? = jdbc.query(
        "$topicSelect WHERE t.author_id = ? AND t.request_id = ?" + if (lock) " FOR UPDATE" else "",
        topicMapper(account), account, key,
    ).firstOrNull()

    private fun topicMapper(account: Long) = RowMapper { row, _ ->
        FeedTopic(
            row.getString("id"),
            row.getString("nickname"),
            row.getLong("author_id") == account,
            row.getString("title"),
            row.getString("body"),
            TopicVisibility.valueOf(row.getString("visibility")),
            row.getString("group_name"),
            row.getObject("created_at", LocalDateTime::class.java).toInstant(ZoneOffset.UTC).toString(),
        )
    }

    private fun requiredText(value: String, maxLength: Int, message: String): String =
        value.trim().also { if (it.isEmpty() || it.length > maxLength) invalid(message) }

    private fun invalid(message: String): Nothing = throw FeedFailure(HttpStatus.BAD_REQUEST, message)

    private companion object {
        const val pageSize = 20
        const val topicSelect = """
            SELECT t.id, t.author_id, t.title, t.body, t.visibility, t.created_at, a.nickname, g.name AS group_name
            FROM prayer_feed_topics t JOIN accounts a ON a.id = t.author_id
            LEFT JOIN prayer_groups g ON g.id = t.group_id
        """
        val groupMapper = RowMapper { row, _ ->
            FeedGroup(row.getString("id"), row.getString("name"), row.getString("invite_code"))
        }
    }
}
