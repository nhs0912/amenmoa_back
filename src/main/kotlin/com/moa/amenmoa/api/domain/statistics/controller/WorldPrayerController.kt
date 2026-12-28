package com.moa.amenmoa.api.domain.statistics.controller

import com.moa.amenmoa.api.domain.statistics.service.WorldPrayerService
import org.springframework.web.bind.annotation.*

@RestController
internal class WorldPrayerController(private val service: WorldPrayerService) {

    @GetMapping("/api/v1/world-prayers")
    fun summary(@RequestParam start: Long, @RequestParam end: Long): Map<String, Long> =
        service.summary(start, end)
}
