package com.moa.amenmoa.api.domain.auth.service

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component
import java.sql.Timestamp
import java.time.Instant

@Component
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
internal class SupabaseSpringCredentials(
    private val passwords: PasswordEncoder,
    private val jdbc: JdbcTemplate,
) {
    fun save(id: Long, email: String, password: String, verifiedAt: Instant) {
        val hash = checkNotNull(passwords.encode(password))
        val timestamp = Timestamp.from(verifiedAt)
        try {
            jdbc.update(
                """
                UPDATE accounts
                SET email = ?, password_hash = ?, spring_password_verified_at = ?
                WHERE id = ? AND (spring_password_verified_at IS NULL OR spring_password_verified_at <= ?)
                """.trimIndent(),
                email, hash, timestamp, id, timestamp,
            )
        } catch (_: DuplicateKeyException) {
            throw AccountException(AccountFailure.EMAIL_TAKEN)
        }
    }

    fun disable(id: Long, verifiedAt: Instant) {
        val timestamp = Timestamp.from(verifiedAt)
        jdbc.update(
            """
            UPDATE accounts
            SET password_hash = NULL, spring_password_verified_at = ?
            WHERE id = ? AND (spring_password_verified_at IS NULL OR spring_password_verified_at <= ?)
            """.trimIndent(),
            timestamp, id, timestamp,
        )
    }
}
