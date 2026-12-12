package com.moa.amenmoa.api.domain.auth.exception

import com.moa.amenmoa.api.domain.auth.controller.AuthController
import com.moa.amenmoa.api.domain.auth.controller.AccountProfileController
import com.moa.amenmoa.api.domain.auth.controller.SupabaseAccountController
import com.moa.amenmoa.api.domain.auth.controller.SupabaseSpringPasswordController
import com.moa.amenmoa.api.domain.auth.controller.SupabasePasswordLoginController
import com.moa.amenmoa.api.domain.feed.PrayerFeedController
import com.moa.amenmoa.api.domain.records.PrayerRecordsController
import com.moa.amenmoa.api.global.response.ErrorResponse
import org.springframework.dao.QueryTimeoutException
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

@RestControllerAdvice(
    assignableTypes = [
        AuthController::class,
        PrayerFeedController::class,
        PrayerRecordsController::class,
        AccountProfileController::class,
        SupabaseAccountController::class,
        SupabaseSpringPasswordController::class,
        SupabasePasswordLoginController::class,
    ],
)
class AuthExceptionHandler {
    @ExceptionHandler(AccountException::class)
    fun accountError(exception: AccountException): ResponseEntity<ErrorResponse> {
        val status = when (exception.failure) {
            AccountFailure.INVALID_CONTACT_EMAIL_CODE, AccountFailure.INVALID_EMAIL, AccountFailure.INVALID_NICKNAME, AccountFailure.INVALID_PASSWORD ->
                HttpStatus.BAD_REQUEST
            AccountFailure.EMAIL_TAKEN, AccountFailure.NICKNAME_TAKEN -> HttpStatus.CONFLICT
            AccountFailure.ACCOUNT_WITHDRAWAL_PENDING -> HttpStatus.GONE
            AccountFailure.INVALID_CREDENTIALS -> HttpStatus.UNAUTHORIZED
            AccountFailure.EMAIL_NOT_CONFIRMED,
            AccountFailure.USE_EMAIL_PASSWORD_SIGN_IN,
            AccountFailure.SUPABASE_MFA_ENABLED,
            AccountFailure.SUPABASE_REAUTHENTICATION_REQUIRED,
            AccountFailure.SUPABASE_VERIFIED_EMAIL_REQUIRED -> HttpStatus.FORBIDDEN
            AccountFailure.CONTACT_EMAIL_RATE_LIMITED, AccountFailure.LOGIN_RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS
            AccountFailure.CONTACT_EMAIL_DELIVERY_UNAVAILABLE,
            AccountFailure.ACCOUNT_WITHDRAWAL_UNAVAILABLE,
            AccountFailure.SUPABASE_LOGIN_UNAVAILABLE,
            AccountFailure.SPRING_PASSWORD_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE
        }
        return error(status, exception.failure.name)
    }

    @ExceptionHandler(InvalidRefreshTokenException::class)
    fun invalidRefreshToken(): ResponseEntity<ErrorResponse> =
        error(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN")

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun invalidRequest(): ResponseEntity<ErrorResponse> =
        error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST")

    @ExceptionHandler(RedisConnectionFailureException::class, QueryTimeoutException::class)
    fun temporarilyUnavailable(): ResponseEntity<ErrorResponse> =
        error(HttpStatus.SERVICE_UNAVAILABLE, "AUTH_TEMPORARILY_UNAVAILABLE")

    private fun error(status: HttpStatus, code: String): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(status).body(ErrorResponse(code))
}
