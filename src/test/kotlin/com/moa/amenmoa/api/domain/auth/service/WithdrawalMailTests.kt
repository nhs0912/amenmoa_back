package com.moa.amenmoa.api.domain.auth.service

import java.sql.ResultSet
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import org.mockito.Mockito.*
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.transaction.support.TransactionSynchronizationManager

class WithdrawalMailTests {
    private val requested = LocalDateTime.of(2026, 12, 28, 23, 58)
    private val deadline = requested.plusDays(7).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val delivery = mock(ContactEmailDelivery::class.java)
    private val result = mock(ResultSet::class.java)
    private val db = mock(JdbcTemplate::class.java) { invocation ->
        @Suppress("UNCHECKED_CAST")
        val mapper = invocation.arguments[1] as RowMapper<Any?>
        listOf(mapper.mapRow(result, 0))
    }
    private val mail = WithdrawalMail(db, delivery)

    private fun queue(complete: Boolean, commit: Boolean, address: String?) {
        `when`(result.getString("recipient")).thenReturn(address)
        `when`(result.getString("preferred_language")).thenReturn("ko")
        `when`(result.getObject("withdrawal_requested_at", LocalDateTime::class.java)).thenReturn(requested)
        TransactionSynchronizationManager.initSynchronization()
        try {
            mail.enqueue(17, complete)
            if (commit) TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCommit() }
        } finally {
            TransactionSynchronizationManager.clearSynchronization()
        }
    }

    @Test
    fun noCompletionMessageForRollbackOrMissingEmail() {
        queue(true, false, "user@example.test")
        queue(true, true, null)
        mail.send()
        verifyNoInteractions(delivery)
    }

    @Test
    fun sendsBothStagesWithDistinctKeysOnce() {
        val address = "user@example.test"
        queue(false, true, address)
        queue(true, true, address)
        mail.send()
        mail.send()
        verify(delivery).withdrawal(address, "ko", deadline, false, "withdraw-17-$deadline-false")
        verify(delivery).withdrawal(address, "ko", deadline, true, "withdraw-17-$deadline-true")
        verifyNoMoreInteractions(delivery)
    }
}
