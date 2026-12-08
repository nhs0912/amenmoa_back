package com.moa.amenmoa.api.domain.auth.controller

import com.moa.amenmoa.api.domain.auth.dto.request.EmailRequest
import com.moa.amenmoa.api.domain.auth.dto.response.AccountResponse
import com.moa.amenmoa.api.domain.auth.dto.response.AvailabilityResponse
import com.moa.amenmoa.api.domain.auth.service.SupabaseAccountService
import com.moa.amenmoa.api.domain.auth.service.SupabaseEmailAvailability
import com.moa.amenmoa.api.global.security.CURRENT_ACCOUNT_PATH
import com.moa.amenmoa.api.global.security.EMAIL_AVAILABILITY_PATH
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

@RestController
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
class SupabaseAccountController(
    private val accounts: SupabaseAccountService,
    private val emailAvailability: SupabaseEmailAvailability,
) {
    @PostMapping(EMAIL_AVAILABILITY_PATH)
    fun emailAvailability(@RequestBody request: EmailRequest): AvailabilityResponse =
        AvailabilityResponse(emailAvailability.isAvailable(request.email))

    @GetMapping(CURRENT_ACCOUNT_PATH)
    fun me(@AuthenticationPrincipal jwt: Jwt): AccountResponse = accounts.resolve(jwt)
}
