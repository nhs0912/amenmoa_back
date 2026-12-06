package com.moa.amenmoa.api.domain.auth.repository

import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

enum class LoginOutcome { SUCCESS, FAILURE }

@Repository
class LoginHistoryRepository(private val jdbc: JdbcTemplate) {
    fun record(accountId: Long?, outcome: LoginOutcome) {
        try {
            jdbc.update(
                "INSERT INTO auth_login_history (account_id, outcome) VALUES (?, ?)",
                accountId,
                outcome.name,
            )
        } catch (_: DataAccessException) {
            logger.warn("Could not write login history (outcome={})", outcome)
        }
    }

    private companion object {
        val logger = LoggerFactory.getLogger(LoginHistoryRepository::class.java)
    }
}
