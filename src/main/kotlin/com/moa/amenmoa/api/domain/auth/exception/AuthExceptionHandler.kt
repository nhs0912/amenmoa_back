package com.moa.amenmoa.api.domain.auth.exception

import com.moa.amenmoa.api.domain.auth.controller.AuthController
import com.moa.amenmoa.api.domain.auth.controller.SupabaseAccountController
import com.moa.amenmoa.api.domain.auth.controller.SupabasePasswordLoginController
import com.moa.amenmoa.api.domain.auth.controller.SupabaseSpringPasswordController
import com.moa.amenmoa.api.domain.comment.CommentController
import com.moa.amenmoa.api.domain.feed.FeedFailure
import com.moa.amenmoa.api.domain.feed.PrayerFeedCommunityController
import com.moa.amenmoa.api.domain.feed.PrayerFeedMemberController
import com.moa.amenmoa.api.domain.feed.defaultErrorCode
import com.moa.amenmoa.api.domain.group.GroupController
import com.moa.amenmoa.api.domain.notification.MobilePushController
import com.moa.amenmoa.api.domain.notification.PrayerFeedNotificationController
import com.moa.amenmoa.api.domain.prayer.PrayerFeedController
import com.moa.amenmoa.api.domain.profile.controller.AccountProfileController
import com.moa.amenmoa.api.domain.records.PrayerRecordsController
import com.moa.amenmoa.api.global.response.ErrorResponse
import org.springframework.dao.QueryTimeoutException
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.server.ResponseStatusException

@RestControllerAdvice(
    assignableTypes = [
        AuthController::class,
        PrayerFeedController::class,
        CommentController::class,
        GroupController::class,
        PrayerFeedMemberController::class,
        com.moa.amenmoa.api.domain.feed.TopicPhotos::class,
        PrayerFeedCommunityController::class,
        PrayerFeedNotificationController::class,
        MobilePushController::class,
        PrayerRecordsController::class,
        AccountProfileController::class,
        SupabaseAccountController::class,
        SupabaseSpringPasswordController::class,
        SupabasePasswordLoginController::class,
    ],
)
class AuthExceptionHandler {
    @ExceptionHandler(AccountException::class)
    fun accountError(exception: AccountException, request: jakarta.servlet.http.HttpServletRequest? = null): ResponseEntity<ErrorResponse> {
        request?.setAttribute("diagnostic.code", exception.failure.name)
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
        return error(status, exception.failure.name, exception.failure.defaultMessage)
    }

    @ExceptionHandler(FeedFailure::class)
    fun feedError(exception: FeedFailure, request: jakarta.servlet.http.HttpServletRequest? = null): ResponseEntity<ErrorResponse> {
        request?.setAttribute("diagnostic.code", exception.code)
        return error(exception.status, exception.code, exception.message)
    }

    @ExceptionHandler(ResponseStatusException::class)
    fun responseStatus(exception: ResponseStatusException): ResponseEntity<ErrorResponse> {
        val status = HttpStatus.resolve(exception.statusCode.value()) ?: HttpStatus.INTERNAL_SERVER_ERROR
        return ResponseEntity.status(exception.statusCode)
            .headers(exception.headers)
            .body(ErrorResponse(defaultErrorCode(status), exception.reason))
    }

    @ExceptionHandler(InvalidRefreshTokenException::class)
    fun invalidRefreshToken(): ResponseEntity<ErrorResponse> =
        error(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN", "다시 로그인해 주세요.")

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun invalidRequest(): ResponseEntity<ErrorResponse> =
        error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "요청 형식을 확인해 주세요.")

    @ExceptionHandler(RedisConnectionFailureException::class, QueryTimeoutException::class)
    fun temporarilyUnavailable(exception: Exception, request: jakarta.servlet.http.HttpServletRequest): ResponseEntity<ErrorResponse> {
        request.setAttribute("amenmoa.diagnostic", exception)
        return error(HttpStatus.SERVICE_UNAVAILABLE, "AUTH_TEMPORARILY_UNAVAILABLE", "일시적인 서버 오류가 발생했어요. 잠시 후 다시 시도해 주세요.")

    }

    private fun error(status: HttpStatus, code: String, message: String? = null): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(status).body(ErrorResponse(code, message))
}
