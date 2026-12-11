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
import java.util.Locale
import java.util.UUID

@Service
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
class SupabaseAccountService internal constructor(
    private val accounts: AccountRepository,
    private val jdbc: JdbcTemplate,
    private val json: JsonMapper,
    private val auth: SupabaseAuthServer,
    private val admin: SupabaseAccountAdmin,
    private val emailAvailability: SupabaseEmailAvailability,
    private val credentials: AccountCredentials,
) {
    fun isNicknameAvailable(jwt: Jwt, nickname: String): Boolean {
        val normalized = normalizeNickname(nickname)
        if (accounts.findBySupabaseUserId(subject(jwt))?.withdrawalRequestedAt != null) withdrawalPending()
        return accounts.findByNicknameKey(normalized.key)
            ?.let { it.supabaseUserId == subject(jwt) } ?: true
    }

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
        val existing = accounts.findBySupabaseUserId(subject)
        if (existing?.withdrawalRequestedAt != null) withdrawalPending()
        if (existing == null) {
            // After the purge, a signed token issued before deletion must not recreate an account.
            if (auth.user(jwt.tokenValue).path("id").stringValue(null) != subject) {
                throw AccountException(AccountFailure.INVALID_CREDENTIALS)
            }
            jdbc.update(
                """
                INSERT INTO accounts (supabase_user_id, nickname, created_at)
                VALUES (?, ?, UTC_TIMESTAMP(6)) AS new_account
                ON DUPLICATE KEY UPDATE supabase_user_id = new_account.supabase_user_id
                """.trimIndent(),
                subject, defaultNickname,
            )
        }
        val metadata = jwt.claims["user_metadata"] as? Map<*, *>
        val nickname = (metadata?.get("nickname") as? String)?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= 255 }
        val email = (jwt.claims["email"] as? String)?.takeIf { it.isNotBlank() && it.length <= 254 }
        val appMetadata = jwt.claims["app_metadata"] as? Map<*, *>
        val providers = (appMetadata?.get("providers") as? List<*>)?.filterIsInstance<String>()
            ?: listOfNotNull(appMetadata?.get("provider") as? String)
        val issuedAt = jwt.issuedAt?.epochSecond ?: 0

        // A refreshed token can update the profile. An older token cannot revert it.
        jdbc.update(
            """
            UPDATE accounts
            SET nickname = IF(nickname_key IS NULL, COALESCE(?, nickname), nickname),
                supabase_email = ?, supabase_providers = ?, supabase_profile_issued_at = ?
            WHERE supabase_user_id = ? AND withdrawal_requested_at IS NULL
              AND COALESCE(supabase_profile_issued_at, 0) <= ?
            """.trimIndent(),
            nickname, email, json.writeValueAsString(providers.distinct()), issuedAt, subject, issuedAt,
        )
        val account = accounts.findBySupabaseUserId(subject) ?: withdrawalPending()
        if (jdbc.queryForObject(
                "SELECT COUNT(*) FROM accounts WHERE id = ? AND withdrawal_requested_at IS NULL",
                Int::class.javaObjectType, account.id,
            ) != 1
        ) withdrawalPending()
        val adopted = if (account.nicknameKey == null) adoptLegacyNickname(account.id, account.nickname) else null
        return AccountResponse(
            id = account.id,
            email = email,
            nickname = adopted ?: account.nickname,
            supabaseUserId = subject,
            nicknameRegistered = account.nicknameKey != null || adopted != null,
            name = account.name,
            contactEmail = account.contactEmail,
        )
    }

    fun saveContactEmail(jwt: Jwt, input: String) {
        val account = resolve(jwt)
        val email = credentials.normalizeEmail(input)
        // The legacy email mirror can contain an address from a separate Spring account.
        val legacyOwner = accounts.findByEmail(email)
        if ((legacyOwner != null && legacyOwner.id != account.id) ||
            (account.email?.trim()?.lowercase(Locale.ROOT) != email && !emailAvailability.isAvailable(email))
        ) {
            throw AccountException(AccountFailure.EMAIL_TAKEN)
        }
        try {
            val updated = jdbc.update(
                "UPDATE accounts SET contact_email = ? WHERE id = ? AND withdrawal_requested_at IS NULL",
                email, account.id,
            )
            if (updated == 0) withdrawalPending()
        } catch (_: DuplicateKeyException) {
            throw AccountException(AccountFailure.EMAIL_TAKEN)
        }
    }

    fun requestWithdrawal(jwt: Jwt) {
        admin.requireConfigured()
        val subject = subject(jwt)
        if (accounts.findBySupabaseUserId(subject)?.withdrawalRequestedAt != null) return
        val account = try {
            resolve(jwt)
        } catch (error: AccountException) {
            if (error.failure == AccountFailure.ACCOUNT_WITHDRAWAL_PENDING) return
            throw error
        }
        jdbc.update(
            "UPDATE accounts SET withdrawal_requested_at = UTC_TIMESTAMP(6) WHERE id = ? AND withdrawal_requested_at IS NULL",
            account.id,
        )
    }

    private fun withdrawalPending(): Nothing = throw AccountException(AccountFailure.ACCOUNT_WITHDRAWAL_PENDING)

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
