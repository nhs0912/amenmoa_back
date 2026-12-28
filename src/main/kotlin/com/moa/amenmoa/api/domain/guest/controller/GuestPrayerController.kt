package com.moa.amenmoa.api.domain.guest.controller

import com.moa.amenmoa.api.domain.guest.dto.GuestFinish
import com.moa.amenmoa.api.domain.guest.dto.GuestStart
import com.moa.amenmoa.api.domain.guest.service.GuestPrayerService
import org.springframework.core.io.ClassPathResource
import org.springframework.web.bind.annotation.*
import org.springframework.web.util.HtmlUtils

@RestController
@RequestMapping("/api/v1/pray/{token}")
internal class GuestPrayerController(private val service: GuestPrayerService) {
    private val template = ClassPathResource("guest-prayer.html").inputStream.bufferedReader().use { it.readText() }

    @GetMapping(produces = ["text/html;charset=UTF-8"])
    fun page(@PathVariable token: String): String {
        val data = service.topic(token)
        val description = data.body.replace(Regex("\\s+"), " ").take(150)
        val values = mapOf("title" to data.title, "body" to data.body, "description" to description, "token" to token)
        return Regex("@(title|body|description|token)@").replace(template) {
            HtmlUtils.htmlEscape(values.getValue(it.groupValues[1])).replace("\"", "&quot;").replace("'", "&#39;")
        }
    }

    @PostMapping("/start")
    fun start(@PathVariable token: String, @RequestBody input: GuestStart): Map<String, String> =
        service.start(token, input)

    @PostMapping("/finish")
    fun finish(@PathVariable token: String, @RequestBody input: GuestFinish): Map<String, Int> =
        service.finish(token, input)
}
