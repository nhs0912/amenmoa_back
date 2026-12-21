package com.moa.amenmoa.api.domain.auth.controller

import com.moa.amenmoa.api.domain.auth.dto.request.EmailRequest
import com.moa.amenmoa.api.domain.auth.dto.request.LoginRequest
import com.moa.amenmoa.api.domain.auth.dto.request.NicknameRequest
import com.moa.amenmoa.api.domain.auth.dto.request.RefreshRequest
import com.moa.amenmoa.api.domain.auth.dto.request.SignupRequest
import com.moa.amenmoa.api.domain.auth.dto.response.AccountResponse
import com.moa.amenmoa.api.domain.auth.dto.response.AvailabilityResponse
import com.moa.amenmoa.api.domain.auth.dto.response.TokenResponse
import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import com.moa.amenmoa.api.domain.auth.service.AccountService
import com.moa.amenmoa.api.domain.auth.service.AuthTokens
import com.moa.amenmoa.api.domain.user.entity.Account
import com.moa.amenmoa.api.global.security.AUTH_PATH
import com.moa.amenmoa.api.global.security.CURRENT_ACCOUNT_PATH
import com.moa.amenmoa.api.global.security.EMAIL_AVAILABILITY_PATH
import com.moa.amenmoa.api.global.security.NICKNAME_AVAILABILITY_PATH
import java.util.UUID
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "spring")
class AuthController(private val accounts: AccountService, private val tokens: AuthTokens) {
    @PostMapping(EMAIL_AVAILABILITY_PATH)
    fun emailAvailability(@RequestBody request: EmailRequest) =
        AvailabilityResponse(accounts.isEmailAvailable(request.email))

    @PostMapping(NICKNAME_AVAILABILITY_PATH)
    fun nicknameAvailability(@RequestBody request: NicknameRequest) =
        AvailabilityResponse(accounts.isNicknameAvailable(request.nickname))

    @PostMapping("$AUTH_PATH/signup")
    @ResponseStatus(HttpStatus.CREATED)
    fun signup(@RequestBody request: SignupRequest): AccountResponse =
        accounts.register(request.email, request.nickname, request.password, request.name).toResponse()

    @PostMapping("$AUTH_PATH/login")
    fun login(@RequestBody request: LoginRequest): ResponseEntity<TokenResponse> =
        tokenResponse(accounts.login(request.email, request.password))

    @PostMapping("$AUTH_PATH/refresh")
    fun refresh(@RequestBody request: RefreshRequest): ResponseEntity<TokenResponse> =
        tokenResponse(tokens.refresh(request.refreshToken))

    @PostMapping("$AUTH_PATH/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun logout(@AuthenticationPrincipal jwt: Jwt) {
        val sessionId = jwt.getClaimAsString("sid")
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            ?: throw AccountException(AccountFailure.INVALID_CREDENTIALS)
        tokens.end(sessionId)
    }

    @GetMapping(CURRENT_ACCOUNT_PATH)
    fun me(@AuthenticationPrincipal jwt: Jwt): AccountResponse {
        val userId = jwt.subject?.toLongOrNull() ?: throw AccountException(AccountFailure.INVALID_CREDENTIALS)
        return accounts.findById(userId).toResponse()
    }

    // Account의 확장 함수로 응답에 공개할 필드를 명시한다.
    private fun Account.toResponse() =
        AccountResponse(
            id = id,
            email = email,
            nickname = nickname,
            supabaseUserId = supabaseUserId,
            name = name,
            preferredTheme = preferredTheme,
            preferredLanguage = preferredLanguage,
        )

    private fun tokenResponse(body: TokenResponse): ResponseEntity<TokenResponse> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body)
}
