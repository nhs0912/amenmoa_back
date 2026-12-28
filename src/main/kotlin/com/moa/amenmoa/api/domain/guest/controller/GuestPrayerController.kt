package com.moa.amenmoa.api.domain.guest.controller

import com.moa.amenmoa.api.domain.guest.dto.GuestFinish
import com.moa.amenmoa.api.domain.guest.dto.GuestStart
import com.moa.amenmoa.api.domain.guest.service.GuestPrayerService
import org.springframework.core.io.ClassPathResource
import org.springframework.web.bind.annotation.*
import org.springframework.http.ResponseEntity

@RestController
@RequestMapping("/api/v1/pray/{token}")
internal class GuestPrayerController(private val service: GuestPrayerService) {
    private val template = ClassPathResource("guest-prayer.html").inputStream.bufferedReader().use { it.readText() }

    @GetMapping(produces = ["text/html;charset=UTF-8"])
    fun page(@PathVariable token: String): ResponseEntity<String> {
        service.topic(token)
        return ResponseEntity.ok()
            .header("Content-Security-Policy", "default-src 'none'; connect-src 'self'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'")
            .body(template)
    }

    @PostMapping("/content")
    fun content(@PathVariable token: String): Map<String, String> {
        val topic = service.topic(token)
        return mapOf("title" to topic.title, "body" to topic.body)
    }

    @PostMapping("/start")
    fun start(@PathVariable token: String, @RequestBody input: GuestStart): Map<String, String> =
        service.start(token, input)

    @PostMapping("/finish")
    fun finish(@PathVariable token: String, @RequestBody input: GuestFinish): Map<String, Int> =
        service.finish(token, input)
}
