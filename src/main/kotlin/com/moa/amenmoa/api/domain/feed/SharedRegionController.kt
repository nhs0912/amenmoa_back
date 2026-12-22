package com.moa.amenmoa.api.domain.feed

import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.*
import org.springframework.web.server.ResponseStatusException

internal data class SharedRegion(val region: String)

@RestController
@RequestMapping("$PRAYER_FEED_PATH/me/admin-region")
internal class SharedRegionController(
    private val accounts: PrayerFeedAccountResolver,
    private val jdbc: JdbcTemplate,
) {
    @GetMapping
    fun read(@AuthenticationPrincipal jwt: Jwt) = SharedRegion(
        jdbc.queryForObject("SELECT admin_shared_region FROM accounts WHERE id = ?",
            String::class.java, accounts.resolve(jwt)).orEmpty()
    )

    @PutMapping
    fun save(@AuthenticationPrincipal jwt: Jwt, @RequestBody input: SharedRegion): SharedRegion {
        val value = input.region.trim()
        if (value.length > 40 || value.any { it.isISOControl() }) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        jdbc.update("UPDATE accounts SET admin_shared_region = ? WHERE id = ?", value.ifEmpty { null }, accounts.resolve(jwt))
        return SharedRegion(value)
    }
}
