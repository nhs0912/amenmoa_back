package com.moa.amenmoa.api.domain.profile.controller

import com.moa.amenmoa.api.domain.profile.dto.LanguageRequest
import com.moa.amenmoa.api.domain.profile.dto.ProfileRequest
import com.moa.amenmoa.api.domain.profile.dto.ThemeRequest
import com.moa.amenmoa.api.domain.profile.service.AccountProfileService
import com.moa.amenmoa.api.global.security.CURRENT_ACCOUNT_PATH
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

@RestController
internal class AccountProfileController(private val service: AccountProfileService) {

    @PutMapping("$CURRENT_ACCOUNT_PATH/profile")
    fun update(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: ProfileRequest): ProfileRequest =
        service.update(jwt, request)

    @PutMapping("$CURRENT_ACCOUNT_PATH/theme")
    fun updateTheme(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: ThemeRequest): ThemeRequest =
        service.updateTheme(jwt, request)

    @PutMapping("$CURRENT_ACCOUNT_PATH/language")
    fun updateLanguage(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: LanguageRequest): LanguageRequest =
        service.updateLanguage(jwt, request)
}
