package com.moa.amenmoa.api.domain.auth.service

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
internal class AccountWithdrawalScheduling

@Component
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
internal class AccountWithdrawalBatch(
    private val jdbc: JdbcTemplate,
    private val transactions: TransactionTemplate,
    private val mail: WithdrawalMail,
    private val admin: SupabaseAccountAdmin,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // Leave the scheduling record in MySQL until both systems have been cleaned up.
    @Scheduled(cron = "0 * * * * *", zone = "UTC")
    fun purgeDueAccounts() {
        val due = jdbc.query(
            """
            SELECT id, supabase_user_id FROM accounts
            WHERE withdrawal_requested_at <= UTC_TIMESTAMP(6) - INTERVAL 7 DAY
              AND supabase_user_id IS NOT NULL
            ORDER BY withdrawal_requested_at, id LIMIT 100
            """.trimIndent(),
        ) { row, _ -> DueAccount(row.getLong("id"), row.getString("supabase_user_id")) }

        for (account in due) {
            try {
                transactions.executeWithoutResult { purgeAccount(account) }
            } catch (error: Exception) {
                // The next run can retry. Do not log provider responses, credentials, or email addresses.
                log.warn("Account withdrawal purge will retry for account {} ({})", account.id, error.javaClass.simpleName)
            }
        }
    }

    private fun purgeAccount(account: DueAccount) {
        val id = account.id
        val locked = jdbc.queryForList(
            "SELECT id FROM accounts WHERE id = ? AND withdrawal_requested_at <= UTC_TIMESTAMP(6) - INTERVAL 7 DAY FOR UPDATE",
            Long::class.javaObjectType, id,
        )
        if (locked.isEmpty()) return

        admin.deleteUser(account.subject)
        mail.enqueue(id, true)
        jdbc.update("""UPDATE prayer_topic_comments SET author_id=NULL, request_id=UUID(),
            body='탈퇴한 회원입니다' WHERE author_id=?""", id)
        val groups = jdbc.queryForList(
            "SELECT id FROM prayer_groups WHERE owner_id = ? FOR UPDATE",
            Long::class.javaObjectType, id,
        )
        for (group in groups) {
            // Only the owner can author announcements.
            jdbc.update("DELETE FROM prayer_group_announcements WHERE group_id = ?", group)
            val successor = jdbc.queryForList(
                """
                SELECT a.id FROM prayer_group_members m JOIN accounts a ON a.id = m.account_id
                WHERE m.group_id = ? AND a.id <> ? AND a.withdrawal_requested_at IS NULL
                ORDER BY a.id LIMIT 1
                """.trimIndent(),
                Long::class.javaObjectType, group, id,
            ).firstOrNull()
            if (successor != null) {
                jdbc.update("UPDATE prayer_groups SET owner_id = ?, request_id = UUID() WHERE id = ?", successor, group)
            } else {
                // Other authors can still find their own topics after an empty group is removed.
                jdbc.update(
                    "UPDATE prayer_feed_topics SET visibility = 'PRIVATE', group_id = NULL WHERE group_id = ? AND author_id <> ?",
                    group, id,
                )
            }
        }
        jdbc.update("DELETE FROM auth_login_history WHERE account_id = ?", id)
        jdbc.update("DELETE FROM device_sessions WHERE subject_id = (SELECT supabase_user_id FROM accounts WHERE id = ?)", id)
        jdbc.update("DELETE FROM accounts WHERE id = ?", id)
    }

    private data class DueAccount(val id: Long, val subject: String)
}
