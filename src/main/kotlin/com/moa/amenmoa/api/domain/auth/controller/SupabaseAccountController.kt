package com.moa.amenmoa.api.domain.auth.controller

import com.moa.amenmoa.api.domain.auth.dto.request.EmailRequest
import com.moa.amenmoa.api.domain.auth.dto.request.NicknameRequest
import com.moa.amenmoa.api.domain.auth.dto.response.AccountResponse
import com.moa.amenmoa.api.domain.auth.dto.response.AvailabilityResponse
import com.moa.amenmoa.api.domain.auth.service.SupabaseAccountService
import com.moa.amenmoa.api.domain.auth.service.SupabaseEmailAvailability
import com.moa.amenmoa.api.global.security.ACCOUNT_WITHDRAWAL_PATH
import com.moa.amenmoa.api.global.security.CONTACT_EMAIL_PATH
import com.moa.amenmoa.api.global.security.CURRENT_ACCOUNT_PATH
import com.moa.amenmoa.api.global.security.CURRENT_NICKNAME_PATH
import com.moa.amenmoa.api.global.security.EMAIL_AVAILABILITY_PATH
import com.moa.amenmoa.api.global.security.NICKNAME_AVAILABILITY_PATH
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
class SupabaseAccountController(
    private val accounts: SupabaseAccountService,
    private val emailAvailability: SupabaseEmailAvailability,
) {
    @PostMapping(EMAIL_AVAILABILITY_PATH)
    fun emailAvailability(@RequestBody request: EmailRequest): SignupAvailability {
        val available = emailAvailability.isAvailable(request.email)
        return SignupAvailability(available, !available && emailAvailability.isPendingSignup(request.email))
    }

    data class SignupAvailability(val available: Boolean, val pendingVerification: Boolean)

    @PostMapping(NICKNAME_AVAILABILITY_PATH)
    fun nicknameAvailability(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestBody request: NicknameRequest,
    ): AvailabilityResponse = AvailabilityResponse(accounts.isNicknameAvailable(jwt, request.nickname))

    @PutMapping(CURRENT_NICKNAME_PATH)
    fun updateNickname(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestBody request: NicknameRequest,
    ): AccountResponse = accounts.saveNickname(jwt, request.nickname)

    @PostMapping("$CONTACT_EMAIL_PATH/request")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun updateContactEmail(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: EmailRequest) {
        accounts.requestContactEmailChange(jwt, request.email)
    }

    @PostMapping("$CONTACT_EMAIL_PATH/verify")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun verifyContactEmail(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: ContactEmailCodeRequest) {
        accounts.verifyContactEmail(jwt, request.email, request.code, request.linkToken)
    }

    @GetMapping(ACCOUNT_WITHDRAWAL_PATH)
    fun withdrawalStatus(@AuthenticationPrincipal jwt: Jwt) = accounts.withdrawalStatus(jwt)

    @PostMapping("$ACCOUNT_WITHDRAWAL_PATH/restore")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun restore(@AuthenticationPrincipal jwt: Jwt) = accounts.restore(jwt)

    @PostMapping(ACCOUNT_WITHDRAWAL_PATH)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun requestWithdrawal(@AuthenticationPrincipal jwt: Jwt, @RequestParam(required = false) deadlineMinute: Long?) {
        accounts.requestWithdrawal(jwt, deadlineMinute)
    }

    @GetMapping(CURRENT_ACCOUNT_PATH)
    fun me(@AuthenticationPrincipal jwt: Jwt): AccountResponse = accounts.resolve(jwt)
}

data class ContactEmailCodeRequest(val email: String? = null, val code: String? = null, val linkToken: String? = null)
