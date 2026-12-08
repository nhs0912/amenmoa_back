package com.moa.amenmoa.api.domain.auth.service

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Service
import tools.jackson.databind.JsonNode
import java.time.Instant

@Service
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
internal class SupabaseVerifiedEmail(private val auth: SupabaseAuthServer) {
    fun requireConfirmedEmail(jwt: Jwt): String {
        val user = auth.user(jwt.tokenValue)
        val email = confirmedSupabaseEmail(user, jwt)
            ?: throw AccountException(AccountFailure.SUPABASE_VERIFIED_EMAIL_REQUIRED)
        if (user.hasVerifiedFactor()) throw AccountException(AccountFailure.SUPABASE_MFA_ENABLED)
        if (user.path("app_metadata").path("providers").any { it.stringValue() == "email" } ||
            user.path("app_metadata").path("provider").stringValue() == "email"
        ) {
            throw AccountException(AccountFailure.USE_EMAIL_PASSWORD_SIGN_IN)
        }
        return email
    }
}

internal fun confirmedSupabaseEmail(user: JsonNode, jwt: Jwt): String? {
    val email = user.path("email").stringValue()?.takeIf { it.isNotBlank() }
    val confirmedAt = user.path("email_confirmed_at").stringValue()
    return email?.takeIf {
        user.path("id").stringValue() == jwt.subject && confirmedAt != null &&
            runCatching { Instant.parse(confirmedAt) }.isSuccess
    }
}

internal fun JsonNode.hasVerifiedFactor(): Boolean =
    path("factors").any { it.path("status").stringValue() == "verified" }
