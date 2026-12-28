package com.moa.amenmoa.api.domain.profile.controller

import com.moa.amenmoa.api.domain.feed.PRAYER_FEED_PATH
import com.moa.amenmoa.api.domain.profile.dto.SharedRegion
import com.moa.amenmoa.api.domain.profile.service.SharedRegionService
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("$PRAYER_FEED_PATH/me/admin-region")
internal class SharedRegionController(private val service: SharedRegionService) {

    @GetMapping
    fun read(@AuthenticationPrincipal jwt: Jwt) = service.read(jwt)

    @PutMapping
    fun save(@AuthenticationPrincipal jwt: Jwt, @RequestBody input: SharedRegion): SharedRegion =
        service.save(jwt, input)
}
