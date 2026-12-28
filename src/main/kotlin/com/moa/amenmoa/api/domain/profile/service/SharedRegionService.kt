package com.moa.amenmoa.api.domain.profile.service

import com.moa.amenmoa.api.domain.feed.PrayerFeedAccountResolver
import com.moa.amenmoa.api.domain.profile.dto.SharedRegion
import com.moa.amenmoa.api.domain.profile.repository.SharedRegionRepository
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException

@Service
internal class SharedRegionService(
    private val accounts: PrayerFeedAccountResolver,
    private val repository: SharedRegionRepository,
) {
    fun read(jwt: Jwt) = SharedRegion(
        repository.read(accounts.resolve(jwt))
    )

    fun save(jwt: Jwt, input: SharedRegion): SharedRegion {
        val value = input.region.trim()
        if (value.length > 40 || value.any { it.isISOControl() }) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        repository.save(accounts.resolve(jwt), value)
        return SharedRegion(value)
    }
}
