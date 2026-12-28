package com.moa.amenmoa.api.domain.prayer

import com.moa.amenmoa.api.domain.feed.FeedFailure
import com.moa.amenmoa.api.domain.notification.PrayerNotifications
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
internal class PrayerTopicInteractions(
    private val jdbc: JdbcTemplate,
    private val topics: PrayerTopics,
    private val notifications: PrayerNotifications,
) {
    @Transactional
    fun react(account: Long, id: Long, code: String?): FeedTopic {
        topics.requireVisible(account, id)
        if (code == null) {
            jdbc.update("DELETE FROM prayer_topic_reactions WHERE topic_id = ? AND account_id = ?", id, account)
        } else {
            val enabled = jdbc.query(
                "SELECT code FROM prayer_reaction_types WHERE code = ? AND enabled = TRUE FOR SHARE",
                { _, _ -> true }, code,
            ).isNotEmpty()
            if (!enabled) throw FeedFailure(HttpStatus.BAD_REQUEST, "사용할 수 없는 반응이에요.")
            val inserted = jdbc.update(
                "INSERT IGNORE INTO prayer_topic_reactions (topic_id, account_id, reaction_code) VALUES (?, ?, ?)",
                id, account, code,
            )
            val changed = inserted != 0 || jdbc.update(
                "UPDATE prayer_topic_reactions SET reaction_code = ? WHERE topic_id = ? AND account_id = ? AND reaction_code <> ?",
                code, id, account, code,
            ) != 0
            if (changed) notifications.topicReactionAdded(account, id, code)
        }
        return topics.byId(account, id)
    }

    @Transactional
    fun repost(account: Long, id: Long, enabled: Boolean): FeedTopic {
        val visibility = topics.requireVisible(account, id)
        if (enabled && (visibility == TopicVisibility.PRIVATE || visibility == TopicVisibility.FRIENDS)) {
            throw FeedFailure(HttpStatus.FORBIDDEN, "비공개 또는 지정한 친구만 보는 기도제목은 리포스트할 수 없어요.")
        }
        updateTopicLink(TopicLink.REPOST, account, id, enabled)
        return topics.byId(account, id)
    }

    @Transactional
    fun bookmark(account: Long, id: Long, enabled: Boolean): FeedTopic {
        topics.requireVisible(account, id)
        updateTopicLink(TopicLink.BOOKMARK, account, id, enabled)
        return topics.byId(account, id)
    }

    private fun updateTopicLink(link: TopicLink, account: Long, id: Long, enabled: Boolean) {
        val table = link.table
        if (enabled) {
            jdbc.update(
                "INSERT INTO $table (topic_id, account_id) VALUES (?, ?) ON DUPLICATE KEY UPDATE account_id = account_id",
                id, account,
            )
        } else {
            jdbc.update("DELETE FROM $table WHERE topic_id = ? AND account_id = ?", id, account)
        }
    }

    private enum class TopicLink(val table: String) {
        REPOST("prayer_topic_reposts"),
        BOOKMARK("prayer_topic_bookmarks"),
    }
}
