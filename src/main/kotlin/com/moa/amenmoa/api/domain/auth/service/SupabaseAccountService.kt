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
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.annotation.Transactional
import java.security.SecureRandom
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
    private val withdrawalMail: WithdrawalMail,
    private val contactEmailDelivery: ContactEmailDelivery,
    private val passwordEncoder: PasswordEncoder,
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
        if (existing != null && existing.memberStatus != "ACTIVE") throw AccountException(AccountFailure.INVALID_CREDENTIALS)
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
            preferredTheme = account.preferredTheme,
            preferredLanguage = account.preferredLanguage,
        )
    }

    fun requestContactEmailChange(jwt: Jwt, input: String) {
        val account = resolve(jwt)
        val email = credentials.normalizeEmail(input)
        requireAvailableContactEmail(account, email)
        val code = random.nextInt(100_000_000).toString().padStart(8, '0')
        val linkToken = UUID.randomUUID().toString()
        val updated = jdbc.update(
            """
            UPDATE accounts
            SET pending_contact_email = ?, contact_email_code = ?, contact_email_link = ?, contact_email_attempts = 0,
                contact_email_code_sent_at = UTC_TIMESTAMP(6)
            WHERE id = ? AND withdrawal_requested_at IS NULL
              AND (contact_email_code_sent_at IS NULL
                   OR contact_email_code_sent_at <= UTC_TIMESTAMP(6) - INTERVAL 1 MINUTE)
            """.trimIndent(),
            email, passwordEncoder.encode(code), passwordEncoder.encode(linkToken), account.id,
        )
        if (updated == 0) throw AccountException(AccountFailure.CONTACT_EMAIL_RATE_LIMITED)
        contactEmailDelivery.send(email, code, linkToken)
    }

    @Transactional(noRollbackFor = [AccountException::class])
    fun verifyContactEmail(jwt: Jwt, input: String?, code: String?, linkToken: String?) {
        val fromLink = linkToken != null
        val proof = if (fromLink) linkToken else code
        if (proof == null || (fromLink && !proof.matches(Regex("[a-f0-9-]{36}"))) ||
            (!fromLink && (input == null || !proof.matches(Regex("[0-9]{8}"))))
        ) invalidContactCode()
        val account = resolve(jwt)
        val pending = jdbc.query(
            """
            SELECT pending_contact_email, contact_email_code, contact_email_link FROM accounts
            WHERE id = ? AND withdrawal_requested_at IS NULL AND (? OR contact_email_attempts < 5)
              AND contact_email_code_sent_at > UTC_TIMESTAMP(6) - INTERVAL 10 MINUTE
              AND pending_contact_email IS NOT NULL
            FOR UPDATE
            """.trimIndent(),
            { row, _ ->
                row.getString("pending_contact_email") to
                    row.getString(if (fromLink) "contact_email_link" else "contact_email_code")
            },
            account.id, fromLink,
        ).firstOrNull() ?: invalidContactCode()
        val (email, hash) = pending
        if (input != null && credentials.normalizeEmail(input) != email) invalidContactCode()
        if (hash == null || !passwordEncoder.matches(proof, hash)) {
            if (!fromLink) {
                jdbc.update("UPDATE accounts SET contact_email_attempts = contact_email_attempts + 1 WHERE id = ?", account.id)
            }
            invalidContactCode()
        }
        requireAvailableContactEmail(account, email)
        try {
            jdbc.update(
                """
                UPDATE accounts SET contact_email = ?, pending_contact_email = NULL, contact_email_code = NULL, contact_email_link = NULL
                WHERE id = ?
                """.trimIndent(),
                email, account.id,
            )
        } catch (_: DuplicateKeyException) {
            throw AccountException(AccountFailure.EMAIL_TAKEN)
        }
    }

    private fun invalidContactCode(): Nothing = throw AccountException(AccountFailure.INVALID_CONTACT_EMAIL_CODE)

    private fun requireAvailableContactEmail(account: AccountResponse, email: String) {
        val legacyOwner = accounts.findByEmail(email)
        val contactOwner = jdbc.query(
            "SELECT id FROM accounts WHERE contact_email = ?", { row, _ -> row.getLong("id") }, email,
        ).firstOrNull()
        if ((contactOwner != null && contactOwner != account.id) ||
            (legacyOwner != null && legacyOwner.id != account.id) ||
            (account.email?.trim()?.lowercase(Locale.ROOT) != email && !emailAvailability.isAvailable(email))
        ) throw AccountException(AccountFailure.EMAIL_TAKEN)
    }

    fun withdrawalStatus(jwt: Jwt): Map<String, Any> {
        val requested = accounts.findBySupabaseUserId(subject(jwt))?.withdrawalRequestedAt
        val now = java.time.Instant.now()
        return mapOf("pending" to (requested != null), "now" to now.toEpochMilli(),
            "deadline" to (requested ?: now).plusSeconds(604800).toEpochMilli())
    }

    @Transactional
    fun restore(jwt: Jwt) {
        val signedIn = (jwt.claims["amr"] as? List<*>)?.filterIsInstance<Map<*, *>>()
            ?.filter { it["method"] in setOf("password", "oauth", "otp", "magiclink", "sso/saml", "sso/oidc") }
            ?.mapNotNull { (it["timestamp"] as? Number)?.toLong() }?.maxOrNull()
        if (jwt.hasClaim("client_id") || signedIn == null || signedIn > java.time.Instant.now().epochSecond + 30)
            throw AccountException(AccountFailure.SUPABASE_REAUTHENTICATION_REQUIRED)
        val updated = jdbc.update(
            """UPDATE accounts SET withdrawal_requested_at=NULL
               WHERE supabase_user_id=? AND withdrawal_requested_at > UTC_TIMESTAMP(6) - INTERVAL 7 DAY
               AND withdrawal_requested_at < ?""",
            subject(jwt), java.sql.Timestamp.from(java.time.Instant.ofEpochSecond(signedIn)),
        )
        if (updated != 1) withdrawalPending()
    }

    @Transactional
    fun requestWithdrawal(jwt: Jwt, deadlineMinute: Long?) {
        admin.requireConfigured()
        val subject = subject(jwt)
        if (accounts.findBySupabaseUserId(subject)?.withdrawalRequestedAt != null) return
        val account = try {
            resolve(jwt)
        } catch (error: AccountException) {
            if (error.failure == AccountFailure.ACCOUNT_WITHDRAWAL_PENDING) return
            throw error
        }
        val updated = jdbc.update(
            """UPDATE accounts SET withdrawal_requested_at = UTC_TIMESTAMP(6)
               WHERE id = ? AND withdrawal_requested_at IS NULL
               AND (? IS NULL OR TIMESTAMPDIFF(MINUTE,'1970-01-01', UTC_TIMESTAMP(6) + INTERVAL 7 DAY) = ?)""",
            account.id, deadlineMinute, deadlineMinute,
        )
        if (updated != 1) throw AccountException(AccountFailure.ACCOUNT_WITHDRAWAL_UNAVAILABLE)
        withdrawalMail.enqueue(account.id, false)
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
        val random = SecureRandom()
        const val defaultNickname = "아멘모아 회원"
    }
}
