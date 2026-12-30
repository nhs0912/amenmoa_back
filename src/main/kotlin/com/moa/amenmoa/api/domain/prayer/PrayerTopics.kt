package com.moa.amenmoa.api.domain.prayer

import com.moa.amenmoa.api.domain.feed.FeedFailure
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository

internal data class FeedPage(val items: List<FeedTopic>, val nextBefore: String?)
internal data class PrayerParticipant(
    val id: String, val nickname: String, val name: String?, val avatarVersion: String?,
    val mine: Boolean = false, val followed: Boolean = false,
)
internal data class PrayerParticipantPage(val items: List<PrayerParticipant>, val nextBefore: String?)
internal data class TagMember(val id: String, val avatarVersion: String?)
internal data class FeedTopic(
    val tagMembers: Map<String, TagMember> = emptyMap(),
    val id: String,
    val author: String,
    val authorId: String,
    val authorName: String?,
    val authorAvatarVersion: String?,
    val authorFollowed: Boolean,
    val mine: Boolean,
    val title: String,
    val reported: Boolean = false,
    val body: String,
    val visibility: TopicVisibility,
    val groupName: String?,
    val groupId: String? = null,
    val canDelete: Boolean = mine,
    val createdAt: String,
    val photoIds: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val reactionCounts: Map<String, Long> = emptyMap(),
    val followedHearts: List<PrayerParticipant> = emptyList(),
    val myReaction: String?,
    val commentCount: Long,
    val repostCount: Long,
    val reposted: Boolean,
    val saved: Boolean,
    val repostedBy: String?,
    val prayerParticipantCount: Long = 0,
    val prayerSeconds: Long = 0,
    val hideLikeCount: Boolean = false,
    val hideShareCount: Boolean = false,
    val commentsEnabled: Boolean = true,
    val latestAnswerId: String? = null,
    val shareToken: String? = null,
    val guestCount: Long = 0,
    val guestSeconds: Long = 0,
    val readerCount: Long = 0,
    val recipients: Map<String, String> = emptyMap(),
)

@Repository
internal class PrayerTopics(private val jdbc: JdbcTemplate) {
    fun timeline(account: Long, source: FeedSource, before: Long?): FeedPage {
        val scope = when (source) {
            FeedSource.ALL -> accessFor(viewer)
            FeedSource.FOLLOWING -> "(${followerAccess(viewer)}) OR (${friendAccess(viewer)})"
            FeedSource.GROUPS -> groupAccess(viewer)
            FeedSource.MINE -> "t.author_id = $viewer AND (${accessFor(viewer)})"
            FeedSource.SAVED -> "(${accessFor(viewer)}) AND ${hasInteraction("prayer_topic_bookmarks")}"
            FeedSource.LIKED -> "(${accessFor(viewer)}) AND " +
                hasInteraction("prayer_topic_reactions", "AND i.reaction_code = 'HEART'")
            FeedSource.REPOSTED -> "(${accessFor(viewer)}) AND ${hasInteraction("prayer_topic_reposts")}"
        }
        return page(account, before, scope)
    }

    fun memberTopics(account: Long, author: Long, before: Long?): FeedPage =
        if (account == author) page(account, before, "t.author_id = ? AND (${accessFor(viewer)})", author)
        else page(account, before, sharedProfileScope, author)

    private val sharedProfileScope =
        "t.author_id = ? AND t.visibility IN ('FOLLOWERS', 'FRIENDS') AND (${accessFor(viewer)})"

    fun sharedProfileCount(account: Long, author: Long): Long = jdbc.queryForObject(
        """SELECT COUNT(*) FROM prayer_feed_topics t
           CROSS JOIN (SELECT CAST(? AS SIGNED) AS account_id) viewer
           WHERE $sharedProfileScope
           AND NOT EXISTS (SELECT 1 FROM hidden_topics ht WHERE ht.viewer_id=$viewer AND ht.topic_id=t.id)""",
        Long::class.java, account, author,
    )!!

    fun groupTopics(account: Long, group: Long, before: Long?): FeedPage =
        page(account, before, "t.group_id = ? AND ${groupAccess(viewer)}", group)

    fun requireOwner(account: Long, id: Long) {
        val owned = jdbc.query(
            "SELECT id FROM prayer_feed_topics WHERE id = ? AND author_id = ? FOR UPDATE",
            { _, _ -> true }, id, account,
        ).isNotEmpty()
        if (!owned) inaccessible()
    }

    private fun page(account: Long, before: Long?, scope: String, vararg filters: Any): FeedPage {
        val rows = jdbc.query(
            """
            ${topicSelect()}
            WHERE t.id < ? AND ($scope)
              AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$viewer AND bp.other_id=t.author_id)
              AND NOT EXISTS (SELECT 1 FROM hidden_topics ht WHERE ht.viewer_id=$viewer AND ht.topic_id=t.id)
            ORDER BY t.id DESC LIMIT ?
            """.trimIndent(),
            topicMapper, account, before ?: Long.MAX_VALUE, *filters, pageSize + 1,
        )
        val page = withDetails(account, rows.take(pageSize))
        return FeedPage(page, if (rows.size > pageSize) page.last().id else null)
    }

    fun byRequest(account: Long, key: String): FeedTopic? =
        withDetails(account, jdbc.query(
            "${topicSelect()} WHERE t.author_id = $viewer AND t.request_id = ?",
            topicMapper, account, key,
        )).firstOrNull()

    fun byId(account: Long, id: Long): FeedTopic = withDetails(account, jdbc.query(
        "${topicSelect()} WHERE t.id = ? AND (${accessFor(viewer)})",
        topicMapper, account, id,
    )).firstOrNull() ?: inaccessible()

    fun requireAnswer(topic: Long, answer: Long) {
        if (jdbc.query(
                "SELECT id FROM prayer_topic_answers WHERE topic_id = ? AND id = ?",
                { _, _ -> true }, topic, answer,
            ).isEmpty()
        ) inaccessible()
    }

    fun requireReadable(account: Long, id: Long, showHearts: Boolean = false, showShares: Boolean = false) {
        val visible = jdbc.query(
            """
            SELECT t.id FROM prayer_feed_topics t CROSS JOIN (SELECT CAST(? AS SIGNED) AS account_id) viewer
            WHERE t.id = ? AND (${accessFor(viewer)}) AND (? = FALSE OR t.hide_like_count = FALSE)
              AND (? = FALSE OR t.hide_share_count = FALSE)
            """.trimIndent(),
            { _, _ -> true }, account, id, showHearts, showShares,
        ).isNotEmpty()
        if (!visible) inaccessible()
    }

    fun repostMembers(account: Long, topic: Long, before: Long?, query: String?): PrayerParticipantPage {
        requireReadable(account, topic, showShares = true)
        return members(account, before, query, "prayer_topic_reposts h", "h.topic_id = ?", listOf(topic))
    }

    fun heartMembers(
        account: Long, topic: Long, comment: Long?, before: Long?, query: String?,
        answer: Long?, reaction: AnswerReaction,
    ): PrayerParticipantPage {
        requireReadable(account, topic, showHearts = comment == null && answer == null)
        return when {
            comment != null -> members(account, before, query,
                "prayer_topic_comment_hearts h JOIN prayer_topic_comments c ON c.id = h.comment_id",
                "c.topic_id = ? AND c.id = ? AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=c.author_id) AND h.reaction_code = 'HEART'", listOf(topic, comment))
            answer != null -> members(account, before, query,
                "prayer_answer_reactions h JOIN prayer_topic_answers r ON r.id = h.answer_id",
                "r.topic_id = ? AND r.id = ? AND h.reaction = ?", listOf(topic, answer, reaction.name))
            else -> members(account, before, query, "prayer_topic_reactions h",
                "h.topic_id = ? AND h.reaction_code = ?", listOf(topic, reaction.name))
        }
    }

    private fun members(
        account: Long, before: Long?, query: String?, source: String, condition: String, target: List<Any>,
    ): PrayerParticipantPage {
        val term = query.orEmpty().trim().removePrefix("@").take(50)
        val rows = jdbc.query(
            """
            SELECT h.account_id, a.nickname, a.name, a.avatar_version,
                a.id = ? AS mine, f.followed_id IS NOT NULL AS followed
            FROM $source JOIN visible_accounts a ON a.id = h.account_id
            LEFT JOIN prayer_follows f ON f.follower_id = ? AND f.followed_id = a.id
            WHERE $condition AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=a.id) AND a.withdrawal_requested_at IS NULL AND h.account_id < ?
                AND (? = '' OR LOCATE(?, a.nickname) > 0 OR LOCATE(?, a.name) > 0)
            ORDER BY h.account_id DESC LIMIT ?
            """.trimIndent(),
            { row, index -> participantMapper.mapRow(row, index)!!.copy(
                mine = row.getBoolean("mine"), followed = row.getBoolean("followed"),
            ) },
            account, account, *target.toTypedArray(), before ?: Long.MAX_VALUE, term, term, term, pageSize + 1,
        )
        val page = rows.take(pageSize)
        return PrayerParticipantPage(page, if (rows.size > pageSize) page.last().id else null)
    }

    fun prayerParticipants(account: Long, topic: Long, before: Long?): PrayerParticipantPage {
        requireReadable(account, topic)
        val rows = jdbc.query(
            """
            SELECT r.account_id, a.nickname, a.name, a.avatar_version
            FROM prayer_records r JOIN visible_accounts a ON a.id = r.account_id
            WHERE NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=a.id) AND r.topic_id = ? AND r.account_id < ? AND r.seconds > 0
            GROUP BY r.account_id, a.nickname, a.name, a.avatar_version
            ORDER BY r.account_id DESC LIMIT ?
            """.trimIndent(),
            participantMapper,
            topic, before ?: Long.MAX_VALUE, pageSize + 1,
        )
        val page = rows.take(pageSize)
        return PrayerParticipantPage(page, if (rows.size > pageSize) page.last().id else null)
    }

    /**
     * Mutations hold the permission row while writing, so leaving a group or
     * unfollowing cannot invalidate access between the check and the write.
     */
    fun requireVisible(account: Long, id: Long, commenting: Boolean = false): TopicVisibility {
        val topic = jdbc.query(
            "SELECT author_id, visibility, group_id, comments_enabled FROM prayer_feed_topics WHERE NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=prayer_feed_topics.author_id) AND id = ? AND author_id IN (SELECT id FROM visible_accounts) FOR SHARE",
            { row, _ ->
                TopicAccess(
                    row.getLong("author_id"),
                    TopicVisibility.valueOf(row.getString("visibility")),
                    row.getLong("group_id"),
                    row.getBoolean("comments_enabled"),
                )
            }, id,
        ).firstOrNull() ?: inaccessible()
        val allowed = topic.author == account || when (topic.visibility) {
            TopicVisibility.PRIVATE -> false
            TopicVisibility.PUBLIC -> true
            TopicVisibility.FOLLOWERS -> jdbc.query(
                "SELECT 1 FROM prayer_follows WHERE follower_id = ? AND followed_id = ? FOR SHARE",
                { _, _ -> true }, account, topic.author,
            ).isNotEmpty()
            TopicVisibility.FRIENDS -> jdbc.query(
                "SELECT 1 FROM prayer_topic_recipients WHERE topic_id = ? AND account_id = ? FOR SHARE",
                { _, _ -> true }, id, account,
            ).isNotEmpty()
            TopicVisibility.GROUP -> jdbc.query(
                "SELECT 1 FROM prayer_group_members WHERE account_id = ? AND group_id = ? FOR SHARE",
                { _, _ -> true }, account, topic.group,
            ).isNotEmpty()
        }
        if (!allowed) inaccessible()
        if (commenting && !topic.commentsEnabled) {
            throw FeedFailure(HttpStatus.CONFLICT, "댓글이 꺼져 있어요.")
        }
        return topic.visibility
    }

    private fun withDetails(account: Long, rows: List<FeedTopic>): List<FeedTopic> {
        if (rows.isEmpty()) return rows
        val ids = rows.map { it.id.toLong() }.toTypedArray()
        val placeholders = ids.joinToString(", ") { "?" }
        val photos = jdbc.query(
            "SELECT topic_id, photo_id FROM topic_photos WHERE topic_id IN ($placeholders) AND ready ORDER BY position",
            { row, _ -> row.getString(1) to row.getString(2) }, *ids,
        ).groupBy({ it.first }, { it.second })
        val tagMembers = mutableMapOf<String, MutableMap<String, TagMember>>()
        val tags = jdbc.query(
            """SELECT t.topic_id, t.tag_label, a.id AS member_id, a.avatar_version
               FROM prayer_topic_tags t
               LEFT JOIN visible_accounts a ON t.tag_key=CONCAT('@', a.nickname_key)
               WHERE t.topic_id IN ($placeholders) AND NOT EXISTS (
                 SELECT 1 FROM blocked_pairs bp JOIN accounts u ON u.id=bp.other_id
                 WHERE bp.viewer_id=$account AND t.tag_key=CONCAT('@',u.nickname_key))
               ORDER BY t.position""",
            { row, _ ->
                val topic = row.getString("topic_id")
                val label = row.getString("tag_label")
                row.getString("member_id")?.let { id ->
                    tagMembers.getOrPut(topic) { mutableMapOf() }[label] = TagMember(id, row.getString("avatar_version"))
                }
                topic to label
            }, *ids,
        ).groupBy({ it.first }, { it.second })
        val ownedFriendTopicIds = rows
            .filter { it.mine && it.visibility == TopicVisibility.FRIENDS }
            .map { it.id.toLong() }
            .toTypedArray()
        val recipients = if (ownedFriendTopicIds.isEmpty()) {
            emptyMap()
        } else {
            val recipientPlaceholders = ownedFriendTopicIds.joinToString(", ") { "?" }
            jdbc.query(
                """
                SELECT r.topic_id, a.id, a.nickname
                FROM prayer_topic_recipients r
                JOIN visible_accounts a ON a.id = r.account_id
                WHERE NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=a.id) AND r.topic_id IN ($recipientPlaceholders) AND a.withdrawal_requested_at IS NULL
                ORDER BY a.nickname, a.id
                """.trimIndent(),
                { row, _ -> row.getString("topic_id") to (row.getString("id") to row.getString("nickname")) },
                *ownedFriendTopicIds,
            ).groupBy({ it.first }, { it.second }).mapValues { (_, entries) -> entries.toMap() }
        }
        val followedHearts = jdbc.query(
            """
            SELECT * FROM (
                SELECT h.topic_id, h.account_id, a.nickname, a.name, a.avatar_version,
                    ROW_NUMBER() OVER (PARTITION BY h.topic_id ORDER BY h.account_id DESC) AS position_in_topic
                FROM prayer_topic_reactions h
                JOIN prayer_follows f ON f.followed_id = h.account_id AND f.follower_id = ?
                JOIN visible_accounts a ON a.id = h.account_id
                WHERE h.topic_id IN ($placeholders) AND h.reaction_code = 'HEART'
            ) hearts WHERE position_in_topic <= 2
            ORDER BY topic_id, position_in_topic
            """.trimIndent(),
            { row, index -> row.getString("topic_id") to participantMapper.mapRow(row, index)!! },
            account, *ids,
        ).groupBy({ it.first }, { it.second })
        val reactions = jdbc.query(
            """
            SELECT topic_id, reaction_code, COUNT(*) AS total
            FROM prayer_topic_reactions tr WHERE NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=tr.account_id) AND topic_id IN ($placeholders)
            GROUP BY topic_id, reaction_code
            """.trimIndent(),
            { row, _ -> row.getString("topic_id") to (row.getString("reaction_code") to row.getLong("total")) },
            *ids,
        ).groupBy({ it.first }, { it.second })
        val prayers = jdbc.query(
            """
            SELECT topic_id, COUNT(DISTINCT account_id) AS participants, SUM(seconds) AS seconds
            FROM prayer_records pr WHERE NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=pr.account_id) AND topic_id IN ($placeholders) AND seconds > 0
            GROUP BY topic_id
            """.trimIndent(),
            { row, _ -> row.getString("topic_id") to (row.getLong("participants") to row.getLong("seconds")) },
            *ids,
        ).toMap()
        return rows.map { topic ->
            val prayer = prayers[topic.id]
            topic.copy(
                photoIds = if (topic.reported) emptyList() else photos[topic.id].orEmpty(),
                tagMembers = if (topic.reported) emptyMap() else tagMembers[topic.id].orEmpty(),
                tags = if (topic.reported) emptyList() else tags[topic.id].orEmpty(),
                reactionCounts = if (topic.hideLikeCount) emptyMap() else reactions[topic.id].orEmpty().toMap(),
                followedHearts = if (topic.hideLikeCount) emptyList() else followedHearts[topic.id].orEmpty(),
                prayerParticipantCount = prayer?.first ?: 0,
                prayerSeconds = prayer?.second ?: 0,
                recipients = recipients[topic.id].orEmpty(),
            )
        }
    }

    private data class TopicAccess(
        val author: Long,
        val visibility: TopicVisibility,
        val group: Long,
        val commentsEnabled: Boolean,
    )

    companion object {
        private const val pageSize = 20
        private const val viewer = "viewer.account_id"
        private val participantMapper = RowMapper { row, _ ->
            PrayerParticipant(row.getString("account_id"), row.getString("nickname"), row.getString("name"), row.getString("avatar_version"))
        }

        fun inaccessible(): Nothing = throw FeedFailure(HttpStatus.NOT_FOUND, "기도제목을 찾을 수 없어요.")

        fun followerAccess(account: String) = """
            (t.visibility IN ('FOLLOWERS', 'PUBLIC') AND EXISTS (
                SELECT 1 FROM prayer_follows f WHERE f.follower_id = $account AND f.followed_id = t.author_id
            ))
        """.trimIndent()

        fun friendAccess(account: String) = """
            (t.visibility = 'FRIENDS' AND EXISTS (
                SELECT 1 FROM prayer_topic_recipients allowed WHERE allowed.topic_id = t.id AND allowed.account_id = $account
            ))
        """.trimIndent()

        fun groupAccess(account: String) = """
            (t.visibility = 'GROUP' AND EXISTS (
                SELECT 1 FROM prayer_group_members gm WHERE gm.account_id = $account AND gm.group_id = t.group_id
            ))
        """.trimIndent()

        fun accessFor(account: String) =
            "EXISTS (SELECT 1 FROM visible_accounts va WHERE va.id=t.author_id) AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$account AND bp.other_id=t.author_id) AND ((t.author_id = $account AND t.visibility <> 'GROUP') OR t.visibility = 'PUBLIC' OR ${followerAccess(account)} OR ${friendAccess(account)} OR ${groupAccess(account)})"

        fun hasInteraction(table: String, condition: String = "") =
            "EXISTS (SELECT 1 FROM $table i WHERE i.topic_id = t.id AND i.account_id = $viewer $condition)"

        fun topicSelect() = """
            SELECT t.id, t.reported_at IS NOT NULL AS reported,
                IF(t.reported_at IS NULL,t.title,'신고 처리된 기도문입니다') AS title,
                IF(t.reported_at IS NULL,t.body,'') AS body, t.visibility, t.created_at, t.author_id, t.group_id, a.nickname, a.name, a.avatar_version, g.name AS group_name,
                t.hide_like_count, t.hide_share_count, t.comments_enabled,
                t.author_id = $viewer AS mine,
                (t.author_id = $viewer OR (t.visibility = 'GROUP' AND g.owner_id = $viewer)
                    OR EXISTS (SELECT 1 FROM visible_accounts WHERE id = $viewer AND role = 'ADMIN')) AS can_delete,
                (SELECT COUNT(*) FROM prayer_topic_readers x WHERE x.topic_id=t.id AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$viewer AND bp.other_id=x.account_id)) AS reader_count,
                (SELECT MAX(id) FROM prayer_topic_answers WHERE topic_id = t.id) AS latest_answer,
                (SELECT COUNT(*) FROM guest_prayers WHERE topic_id = t.id AND total_seconds > 0) AS guests,
                (SELECT SUM(total_seconds) FROM guest_prayers WHERE topic_id = t.id) AS guest_seconds,
                EXISTS (SELECT 1 FROM prayer_follows WHERE follower_id = $viewer AND followed_id = t.author_id) AS author_followed,
                (SELECT reaction_code FROM prayer_topic_reactions WHERE topic_id = t.id AND account_id = $viewer) AS my_reaction,
                (SELECT COUNT(*) FROM prayer_topic_comments cc WHERE cc.topic_id = t.id AND cc.answer_id IS NULL AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$viewer AND bp.other_id=cc.author_id)) AS comment_count,
                CASE WHEN t.hide_share_count THEN 0 ELSE
                    (SELECT COUNT(*) FROM prayer_topic_reposts x WHERE x.topic_id=t.id AND NOT EXISTS (SELECT 1 FROM blocked_pairs bp WHERE bp.viewer_id=$viewer AND bp.other_id=x.account_id)) END AS repost_count,
                ${hasInteraction("prayer_topic_reposts")} AS reposted,
                ${hasInteraction("prayer_topic_bookmarks")} AS saved,
                (SELECT ra.nickname FROM prayer_topic_reposts rr
                    JOIN prayer_follows rf ON rf.followed_id = rr.account_id
                    JOIN visible_accounts ra ON ra.id = rr.account_id
                    WHERE rr.topic_id = t.id AND rf.follower_id = $viewer AND (${accessFor("rr.account_id")})
                    ORDER BY rr.created_at DESC, rr.account_id DESC LIMIT 1) AS reposted_by
            FROM prayer_feed_topics t JOIN visible_accounts a ON a.id = t.author_id
            CROSS JOIN (SELECT CAST(? AS SIGNED) AS account_id) viewer
            LEFT JOIN prayer_groups g ON g.id = t.group_id
        """.trimIndent()

        val topicMapper = RowMapper { row, _ ->
            FeedTopic(
                id = row.getString("id"),
                author = row.getString("nickname"),
                authorId = row.getString("author_id"),
                authorName = row.getString("name"),
                authorAvatarVersion = row.getString("avatar_version"),
                authorFollowed = row.getBoolean("author_followed"),
                latestAnswerId = row.getString("latest_answer"),
                guestCount = row.getLong("guests"),
                guestSeconds = row.getLong("guest_seconds"),
                readerCount = row.getLong("reader_count"),
                canDelete = row.getBoolean("can_delete"),
                mine = row.getBoolean("mine"),
                title = row.getString("title"),
                reported = row.getBoolean("reported"),
                body = row.getString("body"),
                visibility = TopicVisibility.valueOf(row.getString("visibility")),
                groupName = row.getString("group_name"),
                groupId = row.getString("group_id"),
                createdAt = row.getObject("created_at", LocalDateTime::class.java).toInstant(ZoneOffset.UTC).toString(),
                myReaction = row.getString("my_reaction"),
                commentCount = row.getLong("comment_count"),
                repostCount = row.getLong("repost_count"),
                reposted = row.getBoolean("reposted"),
                saved = row.getBoolean("saved"),
                repostedBy = row.getString("reposted_by"),
                hideLikeCount = row.getBoolean("hide_like_count"),
                hideShareCount = row.getBoolean("hide_share_count"),
                commentsEnabled = row.getBoolean("comments_enabled"),
            )
        }
    }
}
