package com.moa.amenmoa.api.domain.auth.service

import com.moa.amenmoa.api.domain.auth.dto.response.AccountResponse
import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import com.moa.amenmoa.api.domain.user.repository.AccountRepository
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.dao.DuplicateKeyException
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
    fun isNicknameAvailable(jwt: Jwt, nickname: String): Boolean =
        accounts.findByNicknameKey(normalizeNickname(nickname).key)
            ?.let { it.supabaseUserId == subject(jwt) } ?: true

    fun saveNickname(jwt: Jwt, nickname: String): AccountResponse {
        val normalized = normalizeNickname(nickname)
        val account = resolve(jwt)
        try {
            jdbc.update(
                "UPDATE accounts SET nickname = ?, nickname_key = ? WHERE id = ?",
                normalized.display, normalized.key, account.id,
            )
        } catch (_: DuplicateKeyException) {
            throw AccountException(AccountFailure.NICKNAME_TAKEN)
        }
        return account.copy(nickname = normalized.display, nicknameRegistered = true)
    }

    fun resolve(jwt: Jwt): AccountResponse {
        val subject = subject(jwt)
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
            VALUES (?, COALESCE(?, ?), ?, ?, ?, UTC_TIMESTAMP(6)) AS profile
            ON DUPLICATE KEY UPDATE
                nickname = IF(accounts.nickname_key IS NULL AND
                              profile.supabase_profile_issued_at >= COALESCE(accounts.supabase_profile_issued_at, 0),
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
            defaultNickname,
            email,
            json.writeValueAsString(providers.distinct()),
            issuedAt,
            nickname,
        )
        val account = checkNotNull(accounts.findBySupabaseUserId(subject))
        val adopted = if (account.nicknameKey == null) adoptLegacyNickname(account.id, account.nickname) else null
        return AccountResponse(
            id = account.id,
            email = email,
            nickname = adopted ?: account.nickname,
            supabaseUserId = subject,
            nicknameRegistered = account.nicknameKey != null || adopted != null,
            name = account.name,
        )
    }

    // Legacy profile names predate reservations. A collision requires choosing a new nickname.
    private fun adoptLegacyNickname(id: Long, nickname: String): String? {
        if (nickname == defaultNickname) return null
        val normalized = try {
            normalizeNickname(nickname)
        } catch (_: AccountException) {
            return null
        }
        if (accounts.existsByNicknameKey(normalized.key)) return null
        val claimed = try {
            jdbc.update(
                "UPDATE accounts SET nickname = ?, nickname_key = ? WHERE id = ? AND nickname_key IS NULL AND nickname = ?",
                normalized.display, normalized.key, id, nickname,
            )
        } catch (_: DuplicateKeyException) {
            0
        }
        return normalized.display.takeIf { claimed == 1 }
    }

    private fun subject(jwt: Jwt): String = UUID.fromString(requireNotNull(jwt.subject)).toString()

    private companion object {
        const val defaultNickname = "아멘모아 회원"
    }
}
