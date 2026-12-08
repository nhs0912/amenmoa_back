package com.moa.amenmoa.api.domain.auth.controller

import com.moa.amenmoa.api.domain.auth.service.SupabaseSpringPassword
import com.moa.amenmoa.api.global.security.SPRING_PASSWORD_PATH
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
internal class SupabaseSpringPasswordController(private val passwords: SupabaseSpringPassword) {
    @PutMapping(SPRING_PASSWORD_PATH)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun save(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: SpringPasswordRequest) =
        passwords.save(jwt, request.password)
}

internal class SpringPasswordRequest(val password: String)
