package com.moa.amenmoa.api.domain.auth.service

import com.moa.amenmoa.api.domain.auth.dto.response.AccountResponse
import com.moa.amenmoa.api.domain.user.entity.Account
import com.moa.amenmoa.api.domain.user.repository.AccountRepository
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Service
import java.util.UUID

@Service
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
class SupabaseAccountService(
    private val accounts: AccountRepository,
    private val jdbc: JdbcTemplate,
) {
    fun resolve(jwt: Jwt): AccountResponse {
        val subject = UUID.fromString(requireNotNull(jwt.subject)).toString()
        val metadata = jwt.claims["user_metadata"] as? Map<*, *>
        val nickname = (metadata?.get("nickname") as? String)?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= 255 }
        val account = accounts.findBySupabaseUserId(subject)
            ?: createAccount(subject, nickname ?: "아멘모아 회원")

        return AccountResponse(
            id = account.id,
            email = jwt.claims["email"] as? String,
            nickname = nickname ?: account.nickname,
        )
    }

    private fun createAccount(subject: String, nickname: String): Account {
        // 이메일이 바뀌거나 같아도 같은 계정인지 판단하는 기준은 검증된 Supabase 사용자 ID다.
        jdbc.update(
            """
            INSERT INTO accounts (supabase_user_id, nickname, created_at)
            VALUES (?, ?, UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE id = id
            """.trimIndent(),
            subject,
            nickname,
        )
        return checkNotNull(accounts.findBySupabaseUserId(subject))
    }
}
