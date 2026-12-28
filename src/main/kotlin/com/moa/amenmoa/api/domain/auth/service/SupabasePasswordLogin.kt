package com.moa.amenmoa.api.domain.auth.service

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.stereotype.Service
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Instant

@Service
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
internal class SupabasePasswordLogin(
    private val auth: SupabaseAuthServer,
    private val decoder: JwtDecoder,
    private val accounts: SupabaseAccountService,
    private val credentials: AccountCredentials,
    private val springCredentials: SupabaseSpringCredentials,
    private val json: JsonMapper,
) {
    fun login(inputEmail: String, password: String): JsonNode {
        if (!hasValidPasswordLength(password)) throw AccountException(AccountFailure.INVALID_CREDENTIALS)
        val email = try {
            credentials.normalizeEmail(inputEmail)
        } catch (_: AccountException) {
            throw AccountException(AccountFailure.INVALID_CREDENTIALS)
        }

        val attemptedAt = Instant.now()
        val session = auth.passwordGrant(email, password)
        val accessToken = session.path("access_token").stringValue()
        val refreshToken = session.path("refresh_token").stringValue()
        if (accessToken.isNullOrBlank() || refreshToken.isNullOrBlank()) {
            throw AccountException(AccountFailure.SUPABASE_LOGIN_UNAVAILABLE)
        }
        val jwt = try {
            decoder.decode(accessToken)
        } catch (_: JwtException) {
            throw AccountException(AccountFailure.SUPABASE_LOGIN_UNAVAILABLE)
        }
        val user = session.path("user")
        val confirmedEmail = confirmedSupabaseEmail(user, jwt)
            ?: throw AccountException(AccountFailure.EMAIL_NOT_CONFIRMED)
        if (credentials.normalizeEmail(confirmedEmail) != email) {
            throw AccountException(AccountFailure.INVALID_CREDENTIALS)
        }
        val account = try {
            accounts.resolve(jwt)
        } catch (failure: AccountException) {
            if (failure.failure != AccountFailure.ACCOUNT_WITHDRAWAL_PENDING) throw failure
            return json.createObjectNode().apply {
                listOf("access_token", "refresh_token", "token_type", "expires_in", "expires_at", "user")
                    .forEach { name -> session.get(name)?.let { set(name, it) } }
                put("spring_credential_status", "withdrawal_pending")
            }
        }
        val status = if (user.hasVerifiedFactor()) {
            springCredentials.disable(account.id, attemptedAt)
            "mfa_enabled"
        } else {
            try {
                springCredentials.save(account.id, email, password, attemptedAt)
                "ready"
            } catch (error: AccountException) {
                if (error.failure != AccountFailure.EMAIL_TAKEN) throw error
                springCredentials.disable(account.id, attemptedAt)
                "email_conflict"
            }
        }

        return json.createObjectNode().apply {
            listOf("access_token", "refresh_token", "token_type", "expires_in", "expires_at", "user")
                .forEach { name -> session.get(name)?.let { set(name, it) } }
            put("spring_credential_status", status)
        }
    }
}
