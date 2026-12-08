package com.moa.amenmoa.api.domain.auth.controller

import com.moa.amenmoa.api.domain.auth.dto.request.LoginRequest
import com.moa.amenmoa.api.domain.auth.service.SupabasePasswordLogin
import com.moa.amenmoa.api.global.security.SUPABASE_PASSWORD_LOGIN_PATH
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode

@RestController
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
internal class SupabasePasswordLoginController(private val logins: SupabasePasswordLogin) {
    @PostMapping(SUPABASE_PASSWORD_LOGIN_PATH)
    fun login(@RequestBody request: LoginRequest): ResponseEntity<JsonNode> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(logins.login(request.email, request.password))
}
