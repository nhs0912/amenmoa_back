package com.moa.amenmoa.api.domain.auth.service

import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentLinkedQueue
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

@Component
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
internal class WithdrawalMail(private val jdbc: JdbcTemplate, private val delivery: ContactEmailDelivery) {
    private data class Notice(val address: String, val language: String?, val deadline: Long,
                              val complete: Boolean, val key: String, val attempt: Int = 0)
    // Do not persist deleted users' addresses. Retry transient failures in memory.
    private val queue = ConcurrentLinkedQueue<Notice>()

    fun enqueue(id: Long, complete: Boolean) {
        val notice = jdbc.query(
            """SELECT COALESCE(NULLIF(TRIM(contact_email),''),NULLIF(TRIM(supabase_email),''),NULLIF(TRIM(email),'')) AS recipient,
               preferred_language, withdrawal_requested_at FROM accounts
               WHERE id=? AND withdrawal_requested_at IS NOT NULL""",
            { row, _ ->
                val deadline = row.getObject("withdrawal_requested_at", LocalDateTime::class.java)
                    .plusDays(7).toInstant(ZoneOffset.UTC).toEpochMilli()
                row.getString("recipient")?.let {
                    Notice(it, row.getString("preferred_language"), deadline, complete, "withdraw-$id-$deadline-$complete")
                }
            }, id,
        ).firstOrNull() ?: return
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() {
                queue.add(notice)
            }
        })
    }

    @Scheduled(fixedDelay = 15000)
    fun send() {
        repeat(minOf(queue.size, 10)) {
            val notice = queue.poll() ?: return
            try {
                delivery.withdrawal(notice.address, notice.language, notice.deadline, notice.complete, notice.key)
            } catch (_: Exception) {
                if (notice.attempt < 4) queue.add(notice.copy(attempt = notice.attempt + 1))
                else LoggerFactory.getLogger(javaClass).warn("Withdrawal email delivery failed after retries")
            }
        }
    }
}
