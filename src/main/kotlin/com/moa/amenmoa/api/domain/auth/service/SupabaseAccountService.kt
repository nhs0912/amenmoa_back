package com.moa.amenmoa.api.domain.auth.service

import com.moa.amenmoa.api.domain.auth.dto.response.AccountResponse
import com.moa.amenmoa.api.domain.user.repository.AccountRepository
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

@Service
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
class SupabaseAccountService(
    private val accounts: AccountRepository,
    private val jdbc: JdbcTemplate,
    private val json: JsonMapper,
) {
    fun resolve(jwt: Jwt): AccountResponse {
        val subject = UUID.fromString(requireNotNull(jwt.subject)).toString()
        val metadata = jwt.claims["user_metadata"] as? Map<*, *>
        val nickname = (metadata?.get("nickname") as? String)?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= 255 }
        val email = (jwt.claims["email"] as? String)?.takeIf { it.isNotBlank() && it.length <= 254 }
        val appMetadata = jwt.claims["app_metadata"] as? Map<*, *>
        val providers = (appMetadata?.get("providers") as? List<*>)?.filterIsInstance<String>()
            ?: listOfNotNull(appMetadata?.get("provider") as? String)
        val issuedAt = jwt.issuedAt?.epochSecond ?: 0

        // A refreshed token can update the profile. An older token cannot revert it.
        // The unique Supabase ID is the sole key used to resolve the MySQL account.
        jdbc.update(
            """
            INSERT INTO accounts (supabase_user_id, nickname, supabase_email, supabase_providers,
                                  supabase_profile_issued_at, created_at)
            VALUES (?, COALESCE(?, '아멘모아 회원'), ?, ?, ?, UTC_TIMESTAMP(6)) AS profile
            ON DUPLICATE KEY UPDATE
                nickname = IF(profile.supabase_profile_issued_at >= COALESCE(accounts.supabase_profile_issued_at, 0),
                              COALESCE(?, accounts.nickname), accounts.nickname),
                supabase_email = IF(profile.supabase_profile_issued_at >= COALESCE(accounts.supabase_profile_issued_at, 0),
                                    profile.supabase_email, accounts.supabase_email),
                supabase_providers = IF(profile.supabase_profile_issued_at >= COALESCE(accounts.supabase_profile_issued_at, 0),
                                        profile.supabase_providers, accounts.supabase_providers),
                supabase_profile_issued_at = GREATEST(profile.supabase_profile_issued_at,
                                                      COALESCE(accounts.supabase_profile_issued_at, 0))
            """.trimIndent(),
            subject,
            nickname,
            email,
            json.writeValueAsString(providers.distinct()),
            issuedAt,
            nickname,
        )
        val account = checkNotNull(accounts.findBySupabaseUserId(subject))
        return AccountResponse(id = account.id, email = email, nickname = account.nickname, supabaseUserId = subject)
    }
}
