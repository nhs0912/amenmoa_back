package com.moa.amenmoa.api.domain.feed

import com.moa.amenmoa.api.domain.auth.service.SupabaseAccountService
import com.moa.amenmoa.api.global.security.AuthMode
import com.moa.amenmoa.api.global.security.AuthModeProperties
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Component

internal const val PRAYER_FEED_PATH = "/api/v1/prayer-feed"

@Component
internal class PrayerFeedAccountResolver(
    private val auth: AuthModeProperties,
    private val supabaseAccounts: ObjectProvider<SupabaseAccountService>,
) {
    fun resolve(jwt: Jwt): Long = when (auth.mode) {
        AuthMode.SUPABASE -> supabaseAccounts.getObject().resolve(jwt).let {
            if (!it.nicknameRegistered) {
                throw FeedFailure(HttpStatus.FORBIDDEN, "먼저 닉네임을 설정해 주세요.", code = "PROFILE_INCOMPLETE")
            }
            it.id
        }
        AuthMode.SPRING -> jwt.subject?.toLongOrNull()
            ?: throw FeedFailure(HttpStatus.UNAUTHORIZED, "다시 로그인해 주세요.", code = "UNAUTHENTICATED")
    }
}

class FeedFailure(
    val status: HttpStatus,
    override val message: String,
    val code: String = defaultErrorCode(status),
) : RuntimeException(message)

internal fun defaultErrorCode(status: HttpStatus): String = when (status) {
    HttpStatus.BAD_REQUEST -> "INVALID_REQUEST"
    HttpStatus.UNAUTHORIZED -> "UNAUTHENTICATED"
    HttpStatus.FORBIDDEN -> "FORBIDDEN"
    HttpStatus.NOT_FOUND -> "RESOURCE_NOT_FOUND"
    HttpStatus.CONFLICT -> "CONFLICT"
    HttpStatus.GONE -> "ACCOUNT_WITHDRAWAL_PENDING"
    HttpStatus.PAYLOAD_TOO_LARGE -> "PAYLOAD_TOO_LARGE"
    HttpStatus.TOO_MANY_REQUESTS -> "RATE_LIMITED"
    HttpStatus.SERVICE_UNAVAILABLE -> "SERVICE_UNAVAILABLE"
    else -> status.name
}
