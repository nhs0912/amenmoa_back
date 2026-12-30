package com.moa.amenmoa.api.domain.feed

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.service.normalizeNickname
import com.moa.amenmoa.api.domain.group.GroupRequests
import com.moa.amenmoa.api.domain.group.NewGroup
import com.moa.amenmoa.api.domain.notification.NotificationKind
import com.moa.amenmoa.api.domain.notification.PrayerMentions
import com.moa.amenmoa.api.domain.notification.PrayerNotifications
import com.moa.amenmoa.api.domain.prayer.AnswerReaction
import com.moa.amenmoa.api.domain.prayer.FeedPage
import com.moa.amenmoa.api.domain.prayer.FeedSource
import com.moa.amenmoa.api.domain.prayer.FeedTopic
import com.moa.amenmoa.api.domain.prayer.NewTopic
import com.moa.amenmoa.api.domain.prayer.PrayerParticipantPage
import com.moa.amenmoa.api.domain.prayer.PrayerTopics
import com.moa.amenmoa.api.domain.prayer.TopicEdit
import com.moa.amenmoa.api.domain.prayer.TopicSettings
import com.moa.amenmoa.api.domain.prayer.TopicVisibility
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional

internal data class FollowedPerson(val id: String, val nickname: String, val avatarVersion: String? = null)
internal data class GroupMember(val id: String, val nickname: String?, val name: String?, val owner: Boolean, val mine: Boolean, val avatarVersion: String? = null)
internal data class FeedGroup(val id: String, val name: String, val inviteCode: String?, val public: Boolean, val joined: Boolean = true, val canDelete: Boolean = false, val pending: Boolean = false)
internal data class FeedMember(
    val id: String,
    val userName: String,
    val name: String?,
    val avatarVersion: String?,
    val mine: Boolean,
    val followed: Boolean,
    val followers: Long,
    val following: Long,
    val privateProfile: Boolean,
    val topicCount: Long?,
    val calendarAvailable: Boolean,
)
internal enum class ConnectionList { FOLLOWERS, FOLLOWING }
internal data class ConnectionPage(val items: List<FeedMember>, val nextBefore: String?)

@Service
internal class PrayerFeed(
    private val jdbc: JdbcTemplate,
    private val topics: PrayerTopics,
    private val notifications: PrayerNotifications,
    private val mentions: PrayerMentions,
    private val requests: GroupRequests,
) {
    @Transactional(readOnly = true)
    fun timeline(account: Long, source: FeedSource, before: Long?): FeedPage =
        topics.timeline(account, source, before)

    @Transactional(readOnly = true)
    fun topic(account: Long, id: Long): FeedTopic = topics.byId(account, id)

    @Transactional(readOnly = true)
    fun memberTopics(account: Long, member: Long, before: Long?): FeedPage =
        topics.memberTopics(account, member, before)

    @Transactional(readOnly = true)
    fun prayerParticipants(account: Long, topic: Long, before: Long?): PrayerParticipantPage =
        topics.prayerParticipants(account, topic, before)

    @Transactional(readOnly = true)
    fun heartMembers(account: Long, topic: Long, comment: Long?, before: Long?, query: String?, answer: Long?, reaction: AnswerReaction): PrayerParticipantPage =
        topics.heartMembers(account, topic, comment, before, query, answer, reaction)

    @Transactional(readOnly = true)
    fun groupTopics(account: Long, group: Long, before: Long?): FeedPage {
        if (!isGroupMember(account, group)) {
            throw FeedFailure(HttpStatus.NOT_FOUND, "가입한 모임을 찾을 수 없어요.")
        }
        return topics.groupTopics(account, group, before)
    }

    @Transactional
    fun externalShare(account: Long, id: Long, enable: Boolean): Map<String, String> {
        topics.requireOwner(account, id)
        if (enable) {
            if (topics.byId(account, id).reported) invalid("신고 처리된 기도문입니다")
            if (jdbc.queryForObject("SELECT visibility FROM prayer_feed_topics WHERE id = ?", String::class.java, id) == "GROUP") {
                invalid("모임 기도제목은 모임 멤버만 볼 수 있어요.")
            }
            jdbc.update(
                """
                UPDATE prayer_feed_topics
                SET share_token = HEX(RANDOM_BYTES(16)),
                    shared_until = UTC_TIMESTAMP(6) + INTERVAL 24 HOUR
                WHERE id = ? AND visibility <> 'GROUP'
                """.trimIndent(), id,
            )
            return mapOf("token" to checkNotNull(jdbc.queryForObject(
                "SELECT share_token FROM prayer_feed_topics WHERE id = ?", String::class.java, id,
            )))
        }
        jdbc.update(
            "UPDATE prayer_feed_topics SET shared_until = NULL, share_token = NULL WHERE id = ?",
            id,
        )
        return emptyMap()
    }

    @Transactional
    fun edit(account: Long, id: Long, post: TopicEdit): FeedTopic {
        topics.requireOwner(account, id)
        val title = requiredText(post.title, 120, "기도제목은 1~120자로 입력해 주세요.")
        val body = normalizedBody(post.body)
        val tags = normalizedTags(post.tags)
        val recipients = validateAudience(account, post.visibility, post.groupId, post.recipientIds)
        jdbc.update(
            """
            UPDATE prayer_feed_topics
            SET share_token = NULL,
                shared_until = NULL,
                title = ?, body = ?, visibility = COALESCE(?, visibility),
                group_id = CASE WHEN ? IS NULL THEN group_id ELSE ? END
            WHERE id = ?
            """.trimIndent(),
            title, body, post.visibility?.name, post.visibility?.name, post.groupId, id,
        )
        if (post.visibility != null) syncRecipients(id, post.visibility, recipients)
        jdbc.update("DELETE FROM prayer_topic_tags WHERE topic_id = ?", id)
        insertTags(id, tags)
        post.photoIds?.let { jdbc.attachPhotos(account, id, it) }
        mentions.sync(account, id, title, body, tags.values)
        return topics.byId(account, id)
    }

    @Transactional
    fun updateSettings(account: Long, id: Long, settings: TopicSettings): FeedTopic {
        topics.requireOwner(account, id)
        val recipients = validateAudience(account, settings.visibility, settings.groupId, settings.recipientIds)
        jdbc.update(
            """
            UPDATE prayer_feed_topics
            SET shared_until = IF(? IS NULL, shared_until, NULL),
                share_token = IF(? IS NULL, share_token, NULL),
                visibility = COALESCE(?, visibility),
                group_id = CASE WHEN ? IS NULL THEN group_id ELSE ? END,
                hide_like_count = COALESCE(?, hide_like_count),
                hide_share_count = COALESCE(?, hide_share_count),
                comments_enabled = COALESCE(?, comments_enabled)
            WHERE id = ?
            """.trimIndent(),
            settings.visibility?.name, settings.visibility?.name,
            settings.visibility?.name, settings.visibility?.name, settings.groupId,
            settings.hideLikeCount, settings.hideShareCount, settings.commentsEnabled, id,
        )
        if (settings.visibility != null) syncRecipients(id, settings.visibility, recipients)
        return topics.byId(account, id).also { topic ->
            if (settings.visibility != null) mentions.sync(account, id, topic.title, topic.body, topic.tags)
        }
    }

    @Transactional
    fun delete(account: Long, id: Long) {
        topics.requireReadable(account, id)
        val removed = jdbc.update(
            """
            DELETE t FROM prayer_feed_topics t LEFT JOIN prayer_groups g ON g.id = t.group_id
            WHERE t.id = ? AND (t.author_id = ? OR (t.visibility = 'GROUP' AND g.owner_id = ?)
                OR EXISTS (SELECT 1 FROM visible_accounts WHERE id = ? AND role = 'ADMIN'))
            """.trimIndent(),
            id, account, account, account,
        )
        if (removed == 0) throw FeedFailure(HttpStatus.NOT_FOUND, "삭제할 수 있는 기도제목이 없어요.")
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun publish(account: Long, post: NewTopic): FeedTopic {
        val key = post.requestId.toString()
        val title = requiredText(post.title, 120, "기도제목은 1~120자로 입력해 주세요.")
        val body = normalizedBody(post.body)
        topics.byRequest(account, key)?.let { return it }
        val tags = normalizedTags(post.tags)
        val recipients = validateAudience(account, post.visibility, post.groupId, post.recipientIds)
        try {
            jdbc.update(
                """
                INSERT INTO prayer_feed_topics (author_id, request_id, title, body, visibility, group_id, created_at)
                VALUES (?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                """.trimIndent(),
                account, key, title, body, post.visibility.name, post.groupId,
            )
        } catch (_: DuplicateKeyException) {
            return checkNotNull(topics.byRequest(account, key))
        }
        val topic = checkNotNull(topics.byRequest(account, key))
        val topicId = topic.id.toLong()
        syncRecipients(topicId, post.visibility, recipients)
        insertTags(topicId, tags)
        post.photoIds?.let { jdbc.attachPhotos(account, topicId, it) }
        mentions.sync(account, topicId, title, body, tags.values)
        return topics.byId(account, topicId)
    }

    private fun validateAudience(
        account: Long,
        visibility: TopicVisibility?,
        groupId: Long?,
        recipientIds: List<Long>? = null,
    ): Set<Long> {
        if (visibility == TopicVisibility.GROUP) {
            val group = groupId ?: invalid("공유할 모임을 골라 주세요.")
            if (!isGroupMember(account, group, lock = true)) {
                throw FeedFailure(HttpStatus.FORBIDDEN, "가입한 모임에만 공유할 수 있어요.")
            }
            return emptySet()
        }
        if (groupId != null) {
            invalid("모임 공유를 선택해 주세요.")
        }
        if (visibility == TopicVisibility.FRIENDS) {
            val recipients = (recipientIds ?: emptyList()).filter { it > 0 && it != account }.toSortedSet()
            if (recipients.isEmpty()) invalid("공개할 친구를 1명 이상 선택해 주세요.")
            if (recipients.size > 50) invalid("공개할 친구는 최대 50명까지 선택할 수 있어요.")
            recipients.forEach { member(account, it) }
            return recipients
        }
        return emptySet()
    }

    private fun syncRecipients(topicId: Long, visibility: TopicVisibility, recipients: Set<Long>) {
        jdbc.update("DELETE FROM prayer_topic_recipients WHERE topic_id = ?", topicId)
        if (visibility != TopicVisibility.FRIENDS) return
        var inserted = 0
        for (recipient in recipients) {
            inserted += jdbc.update(
                """
                INSERT IGNORE INTO prayer_topic_recipients (topic_id, account_id)
                SELECT ?, id FROM visible_accounts WHERE id = ? AND withdrawal_requested_at IS NULL
                """.trimIndent(),
                topicId, recipient,
            )
        }
        if (inserted == 0) invalid("공개할 친구를 1명 이상 선택해 주세요.")
    }

    private fun isGroupMember(account: Long, group: Long, lock: Boolean = false): Boolean {
        val sql = "SELECT 1 FROM prayer_group_members WHERE account_id = ? AND group_id = ?"
        return jdbc.query(if (lock) "$sql FOR SHARE" else sql, { _, _ -> true }, account, group).isNotEmpty()
    }

    private fun insertTags(id: Long, tags: Map<String, String>) {
        if (tags.isNotEmpty()) {
            jdbc.batchUpdate(
                "INSERT INTO prayer_topic_tags (topic_id, tag_key, tag_label, position) VALUES (?, ?, ?, ?)",
                tags.entries.mapIndexed { index, (tagKey, label) -> arrayOf<Any>(id, tagKey, label, index) },
            )
        }
    }

    fun following(account: Long): List<FollowedPerson> = jdbc.query(
        """
        SELECT a.id, a.nickname, a.avatar_version FROM prayer_follows f JOIN visible_accounts a ON a.id = f.followed_id
        WHERE f.follower_id = ? AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=f.follower_id AND bp.other_id=a.id) ORDER BY a.nickname, a.id
        """.trimIndent(),
        { row, _ -> FollowedPerson(row.getString("id"), row.getString("nickname"), row.getString("avatar_version")) }, account,
    )

    @Transactional
    fun follow(account: Long, nickname: String) {
        val key = try {
            normalizeNickname(nickname).key
        } catch (_: AccountException) {
            invalid("팔로우할 친구의 닉네임을 확인해 주세요.")
        }
        val id = jdbc.query(
            "SELECT id FROM visible_accounts WHERE nickname_key = ?",
            { row, _ -> row.getLong("id") }, key,
        ).firstOrNull() ?: throw FeedFailure(HttpStatus.NOT_FOUND, "해당 닉네임의 친구를 찾지 못했어요.")
        followById(account, id)
    }

    @Transactional
    fun setFollowing(account: Long, target: Long, enabled: Boolean): FeedMember {
        member(account, target)
        if (enabled) followById(account, target) else unfollow(account, target)
        return profile(account, target)
    }

    private fun followById(account: Long, id: Long) {
        member(account, id)
        if (id == account) invalid("내 계정은 팔로우할 수 없어요.")
        val inserted = jdbc.update(
            "INSERT IGNORE INTO prayer_follows (follower_id, followed_id) VALUES (?, ?)",
            account, id,
        )
        if (inserted != 0) notifications.followerAdded(account, id)
    }

    @Transactional
    fun unfollow(account: Long, followed: Long) {
        jdbc.update("DELETE FROM prayer_follows WHERE follower_id = ? AND followed_id = ?", account, followed)
        jdbc.update("DELETE FROM prayer_goal_recipients WHERE account_id = ? AND recipient_id = ?", followed, account)
    }

    @Transactional
    fun startTopicTimer(account: Long, topic: Long, session: UUID) {
        topics.requireVisible(account, topic)
        notifications.topicTimerStarted(account, topic, session)
    }

    fun profile(viewer: Long, id: Long): FeedMember {
        val member = member(viewer, id)
        return if (member.mine) member else member.copy(topicCount = topics.sharedProfileCount(viewer, id))
    }

    fun member(viewer: Long, id: Long): FeedMember = jdbc.query(
        "$memberSelect WHERE a.id = ?", memberMapper(viewer), viewer, id,
    ).firstOrNull() ?: throw FeedFailure(HttpStatus.NOT_FOUND, "회원 프로필을 찾지 못했어요.")

    fun recommendedMembers(viewer: Long): List<FeedMember> = jdbc.query(
        """
        $memberSelect
        WHERE a.id <> viewer.id AND NOT a.private_profile AND a.withdrawal_requested_at IS NULL
            AND a.nickname_key IS NOT NULL
            AND NOT EXISTS (SELECT 1 FROM prayer_follows WHERE follower_id = viewer.id AND followed_id = a.id)
        ORDER BY EXISTS (SELECT 1 FROM prayer_follows WHERE follower_id = a.id AND followed_id = viewer.id) DESC,
            a.id DESC
        LIMIT 6
        """.trimIndent(), memberMapper(viewer), viewer,
    )

    fun searchMembers(viewer: Long, query: String): List<FeedMember> {
        val input = query.trim()
        val term = input.removePrefix("@")
        if (term.isBlank() || term.length > 255) return emptyList()
        val exactKey = if (input.startsWith("@")) {
            try {
                normalizeNickname(term).key
            } catch (_: AccountException) {
                null
            }
        } else null
        return jdbc.query(
            """
            $memberSelect WHERE a.id <> ? AND (
                (NOT a.private_profile AND (LOCATE(?, a.nickname) > 0 OR LOCATE(?, a.name) > 0))
                OR (a.private_profile AND a.nickname_key = ?)
            )
            ORDER BY a.nickname, a.id LIMIT 20
            """.trimIndent(),
            memberMapper(viewer), viewer, viewer, term, term, exactKey,
        )
    }

    @Transactional
    fun setProfilePrivacy(account: Long, privateProfile: Boolean): FeedMember {
        jdbc.update("UPDATE accounts SET private_profile = ? WHERE id = ?", privateProfile, account)
        return member(account, account)
    }

    @Transactional(readOnly = true)
    fun connections(viewer: Long, id: Long, list: ConnectionList, before: Long?): ConnectionPage {
        member(viewer, id)
        val relation = when (list) {
            ConnectionList.FOLLOWERS -> "f.followed_id = ? AND f.follower_id = a.id"
            ConnectionList.FOLLOWING -> "f.follower_id = ? AND f.followed_id = a.id"
        }
        val rows = jdbc.query(
            "$memberSelect WHERE a.id < ? AND EXISTS (SELECT 1 FROM prayer_follows f WHERE $relation) " +
                "ORDER BY a.id DESC LIMIT 26",
            memberMapper(viewer), viewer, before ?: Long.MAX_VALUE, id,
        )
        val page = rows.take(25)
        return ConnectionPage(page, if (rows.size > 25) page.last().id else null)
    }

    private fun memberMapper(viewer: Long) = RowMapper { row, _ ->
        FeedMember(
            row.getString("id"), row.getString("nickname"), row.getString("name"),
            row.getString("avatar_version"), row.getLong("id") == viewer, row.getBoolean("followed"),
            row.getLong("follower_count"), row.getLong("following_count"),
            row.getBoolean("private_profile"), row.getObject("topic_count", Long::class.javaObjectType),
            row.getBoolean("calendar_available"),
        )
    }

    private val memberSelect = """
        SELECT a.id, a.nickname, a.name, a.avatar_version, a.private_profile,
            CASE WHEN a.id = viewer.id THEN
                (SELECT COUNT(*) FROM prayer_feed_topics WHERE author_id = a.id)
            END AS topic_count,
            EXISTS (SELECT 1 FROM prayer_follows WHERE follower_id = viewer.id AND followed_id = a.id) AS followed,
            (
                a.withdrawal_requested_at IS NULL AND COALESCE(s.share_calendar, TRUE)
                AND EXISTS (SELECT 1 FROM prayer_follows WHERE follower_id = viewer.id AND followed_id = a.id)
                AND EXISTS (SELECT 1 FROM prayer_follows WHERE follower_id = a.id AND followed_id = viewer.id)
            ) AS calendar_available,
            (SELECT COUNT(*) FROM prayer_follows WHERE followed_id = a.id) AS follower_count,
            (SELECT COUNT(*) FROM prayer_follows WHERE follower_id = a.id) AS following_count
        FROM visible_accounts a JOIN (SELECT ? AS id) viewer ON NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=viewer.id AND bp.other_id=a.id)
        LEFT JOIN prayer_activity_settings s ON s.account_id = a.id
    """.trimIndent()

    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun openTopic(account: Long, id: Long): FeedTopic {
        markRead(account, id)
        return topics.byId(account, id)
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun markRead(account: Long, id: Long): Map<String, Long> {
        topics.requireReadable(account, id)
        jdbc.update(
            """
            INSERT INTO prayer_topic_readers (topic_id, account_id)
            VALUES (?, ?)
            ON DUPLICATE KEY UPDATE account_id = ?
            """.trimIndent(),
            id, account, account,
        )
        return mapOf("readerCount" to jdbc.queryForObject(
            "SELECT COUNT(*) FROM prayer_topic_readers WHERE topic_id = ?", Long::class.java, id,
        )!!)
    }

    @Transactional
    fun deleteGroup(account: Long, group: Long, confirmation: String) {
        val removed = jdbc.update(
            "DELETE FROM prayer_groups WHERE id = ? AND CAST(name AS BINARY) = CAST(? AS BINARY) AND EXISTS (SELECT 1 FROM visible_accounts WHERE id = ? AND role = 'ADMIN')",
            group, confirmation, account,
        )
        if (removed == 0) throw FeedFailure(HttpStatus.NOT_FOUND, "모임을 찾을 수 없어요.")
    }

    fun groups(account: Long): List<FeedGroup> = jdbc.query(
        """
        SELECT g.id, g.name, IF(g.owner_id = m.account_id, g.short_code, NULL) AS invite_code, g.is_public,
            EXISTS (SELECT 1 FROM visible_accounts WHERE id = m.account_id AND role = 'ADMIN') AS can_delete
        FROM prayer_group_members m JOIN prayer_groups g ON g.id = m.group_id
        WHERE m.account_id = ? ORDER BY g.name, g.id
        """.trimIndent(),
        groupMapper, account,
    )

    fun groupMembers(account: Long, group: Long): List<GroupMember> = jdbc.query(
        """
        SELECT a.id, a.nickname, a.name, a.avatar_version, a.id = g.owner_id AS owner, a.id = viewer.account_id AS mine
        FROM prayer_groups g
        JOIN prayer_group_members viewer ON viewer.group_id = g.id AND viewer.account_id = ?
        JOIN prayer_group_members m ON m.group_id = g.id
        JOIN visible_accounts a ON a.id = m.account_id
        WHERE NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=viewer.account_id AND bp.other_id=a.id) AND g.id = ? ORDER BY owner DESC, a.nickname, a.id
        """.trimIndent(),
        { row, _ ->
            GroupMember(row.getString("id"), row.getString("nickname"), row.getString("name"),
                row.getBoolean("owner"), row.getBoolean("mine"), row.getString("avatar_version"))
        },
        account, group,
    ).ifEmpty { throw FeedFailure(HttpStatus.NOT_FOUND, "가입한 모임을 찾을 수 없어요.") }

    @Transactional
    fun transferGroup(account: Long, group: Long, successor: Long) {
        if (account == successor) invalid("다른 모임 멤버를 선택해 주세요.")
        val owned = jdbc.query(
            "SELECT id FROM prayer_groups WHERE id = ? AND owner_id = ? FOR UPDATE",
            { row, _ -> row.getLong("id") }, group, account,
        ).isNotEmpty()
        if (!owned) throw FeedFailure(HttpStatus.FORBIDDEN, "모임장만 권한을 넘길 수 있어요.")
        if (!isGroupMember(successor, group, lock = true)) invalid("가입한 모임 멤버만 모임장이 될 수 있어요.")
        jdbc.update("UPDATE prayer_groups SET owner_id = ?, request_id = UUID() WHERE id = ?", successor, group)
        jdbc.query("SELECT id FROM prayer_group_requests WHERE group_id = ? AND status = 'PENDING' FOR UPDATE",
            { row, _ -> row.getLong(1) }, group,
        ).forEach { notifications.groupActivity(successor, group, it, NotificationKind.GROUP_REQUEST) }
    }

    @Transactional
    fun createGroup(account: Long, request: NewGroup): FeedGroup {
        val name = requiredText(request.name, 60, "모임 이름은 1~60자로 입력해 주세요.")
        val invitees = request.inviteeIds.toSet() - account
        if (invitees.size > 50) invalid("한 번에 최대 50명을 초대할 수 있어요.")
        val invite = UUID.randomUUID().toString().replace("-", "")
        val key = request.requestId.toString()
        repeat(5) {
            val code = inviteRandom.nextLong(1L shl 40).toString(32).padStart(8, '0').uppercase(Locale.ROOT)
            val shortCode = code.take(4) + "-" + code.drop(4)
            jdbc.update(
                """
                INSERT INTO prayer_groups (owner_id, name, invite_code, short_code, request_id, is_public) VALUES (?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE id = id
                """.trimIndent(),
                account, name, invite, shortCode, key, request.public,
            )
            val group = jdbc.query(
                "SELECT id, name, short_code AS invite_code, is_public, (SELECT role = 'ADMIN' FROM visible_accounts WHERE id = owner_id) AS can_delete FROM prayer_groups WHERE owner_id = ? AND request_id = ? FOR UPDATE",
                groupMapper, account, key,
            ).firstOrNull()
            if (group != null) {
                val groupId = group.id.toLong()
                addMembership(account, groupId)
                for (invitee in invitees) {
                    member(account, invitee)
                    jdbc.update(
                        """
                        INSERT INTO prayer_group_invitations (group_id, account_id)
                        SELECT ?, a.id FROM visible_accounts a
                        WHERE a.id = ? AND NOT EXISTS (
                            SELECT 1 FROM prayer_group_members WHERE group_id = ? AND account_id = a.id
                        )
                        ON DUPLICATE KEY UPDATE decision = prayer_group_invitations.decision
                        """.trimIndent(),
                        groupId, invitee, groupId,
                    )
                    notifications.groupInvited(groupId, invitee)
                }
                return group
            }
        }
        throw FeedFailure(HttpStatus.SERVICE_UNAVAILABLE, "초대 코드를 만들지 못했어요. 다시 시도해 주세요.")
    }

    @Transactional
    fun join(account: Long, inviteCode: String) {
        val input = inviteCode.trim().lowercase(Locale.ROOT)
        val code = input.replace("-", "")
        val column = when {
            input.matches(Regex("[0-9a-f]{32}")) -> "invite_code"
            input.matches(Regex("[0-9a-v]{4}-?[0-9a-v]{4}")) -> "short_code"
            else -> invalid("모임 초대 코드를 확인해 주세요.")
        }
        val normalized = if (column == "short_code") {
            (code.take(4) + "-" + code.drop(4)).uppercase(Locale.ROOT)
        } else code
        val id = jdbc.query(
            "SELECT id FROM prayer_groups WHERE $column = ? FOR UPDATE",
            { row, _ -> row.getLong("id") }, normalized,
        ).firstOrNull() ?: throw FeedFailure(HttpStatus.NOT_FOUND, "초대 코드에 해당하는 모임이 없어요.")
        requests.submit(account, id)
    }

    @Transactional
    fun leave(account: Long, group: Long) {
        requests.lock(group)
        val removed = jdbc.update(
            """
            DELETE m FROM prayer_group_members m JOIN prayer_groups g ON g.id = m.group_id
            WHERE m.account_id = ? AND g.id = ? AND g.owner_id <> ?
            """.trimIndent(),
            account, group, account,
        )
        if (removed != 0) jdbc.update(
            "UPDATE prayer_group_requests SET status = 'LEFT', updated_at = UTC_TIMESTAMP(6) WHERE account_id = ? AND group_id = ? AND status = 'APPROVED'",
            account, group,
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

    private fun normalizedBody(body: String): String = body.trim().also {
        if (it.length > 3000) invalid("내용은 3000자까지 입력할 수 있어요.")
    }

    private fun normalizedTags(input: List<String>): Map<String, String> {
        if (input.size > 10) invalid("태그는 최대 10개까지 입력해 주세요.")
        val tags = linkedMapOf<String, String>()
        for (value in input) {
            val label = Normalizer.normalize(value.trim().removePrefix("#"), Normalizer.Form.NFC)
            if (label.codePointCount(0, label.length) !in 1..30 || !(if (label.startsWith("@")) mentionTag else tagCharacters).matches(label)) {
                invalid("태그는 문자, 숫자, 밑줄, 하이픈을 사용해 1~30자로 입력해 주세요.")
            }
            tags.putIfAbsent(label.lowercase(Locale.ROOT), label)
        }
        return tags
    }

    private fun requiredText(value: String, maxLength: Int, message: String): String =
        value.trim().also { if (it.isEmpty() || it.length > maxLength) invalid(message) }

    private fun invalid(message: String): Nothing = throw FeedFailure(HttpStatus.BAD_REQUEST, message)

    private companion object {
        val inviteRandom = SecureRandom()
        val mentionTag = Regex("""@[\p{L}\p{M}\p{N}_-]+(?:\.[\p{L}\p{M}\p{N}_-]+)*""")
        val tagCharacters = Regex("[\\p{L}\\p{M}\\p{N}_-]+")
        val groupMapper = RowMapper { row, _ ->
            FeedGroup(row.getString("id"), row.getString("name"), row.getString("invite_code"), row.getBoolean("is_public"), canDelete = row.getBoolean("can_delete"))
        }
    }
}
