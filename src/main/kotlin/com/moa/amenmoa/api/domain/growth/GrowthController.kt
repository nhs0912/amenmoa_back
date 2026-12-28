package com.moa.amenmoa.api.domain.growth

import com.moa.amenmoa.api.domain.feed.PrayerFeedAccountResolver
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.*
import org.springframework.web.server.ResponseStatusException

internal data class VisitRef(val visitor: UUID)

@RestController
@RequestMapping("/api/v1/discovery")
internal class GrowthController(
    private val growth: GrowthRepository,
    private val accounts: PrayerFeedAccountResolver,
) {
    @PostMapping("/event", consumes = ["text/plain"])
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun event(@RequestBody event: String) {
        when {
            event in setOf("landing_view", "cta_start_click", "invite_shared", "invite_opened") -> growth.hit(event)
            event.matches(Regex("visit:[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}")) ->
                growth.visit(event.removePrefix("visit:"))
            else -> throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        }
    }

    @PostMapping("/conversion")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun convert(@AuthenticationPrincipal jwt: Jwt, @RequestBody ref: VisitRef) {
        growth.convert(ref.visitor.toString(), accounts.resolve(jwt))
    }
}
