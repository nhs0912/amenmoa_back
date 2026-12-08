package com.moa.amenmoa.api.domain.auth.service

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Service
import java.time.Instant

@Service
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
internal class SupabaseSpringPassword(
    private val accounts: SupabaseAccountService,
    private val supabase: SupabaseVerifiedEmail,
    private val credentials: AccountCredentials,
    private val springCredentials: SupabaseSpringCredentials,
) {
    fun save(jwt: Jwt, password: String) {
        val attemptedAt = Instant.now()
        val now = attemptedAt.epochSecond
        val methods = (jwt.claims["amr"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
        // Token refresh can advance iat by hours without the user signing in again.
        if (jwt.hasClaim("client_id") || methods.none { method ->
                method["method"] in recentSignInMethods &&
                    (method["timestamp"] as? Number)?.toLong()?.let { it in (now - 600)..(now + 30) } == true
            }
        ) {
            throw AccountException(AccountFailure.SUPABASE_REAUTHENTICATION_REQUIRED)
        }
        requireNewPassword(password)
        val email = credentials.normalizeEmail(supabase.requireConfirmedEmail(jwt))
        val account = accounts.resolve(jwt)
        springCredentials.save(account.id, email, password, attemptedAt)
    }

    private companion object {
        val recentSignInMethods = setOf("password", "oauth", "otp", "magiclink")
    }
}
