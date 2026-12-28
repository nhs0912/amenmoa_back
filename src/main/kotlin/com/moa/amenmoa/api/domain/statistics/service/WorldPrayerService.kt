package com.moa.amenmoa.api.domain.statistics.service

import com.moa.amenmoa.api.domain.statistics.repository.WorldPrayerRepository
import java.time.*
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException

@Service
internal class WorldPrayerService(private val repository: WorldPrayerRepository, private val redis: StringRedisTemplate) {
    private val fields = listOf("people", "seconds", "yesterdayPeople", "yesterdaySeconds")

    private var minute = -1L
    private var boundaries = emptySet<Pair<Long,Long>>()

    @Synchronized
    private fun allowed(start: Long, end: Long): Boolean {
        val now = Instant.now()
        if (now.epochSecond / 60 != minute) {
            boundaries = ZoneId.getAvailableZoneIds().mapTo(mutableSetOf()) {
                val zone = ZoneId.of(it)
                val day = now.atZone(zone).toLocalDate()
                day.minusDays(1).atStartOfDay(zone).toEpochSecond() to day.atStartOfDay(zone).toEpochSecond()
            }
            minute = now.epochSecond / 60
        }
        return (start to end) in boundaries
    }

    fun summary(start: Long, end: Long): Map<String, Long> {
        // Admit only today's actual midnight pairs, including daylight saving changes.
        if (!allowed(start, end)) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val key = "world-prayers:v1:$start:$end"
        val cached = runCatching { redis.opsForValue().get(key)?.split(",")?.map(String::toLong) }.getOrNull()
        if (cached?.size == fields.size) return fields.zip(cached).toMap()
        val from = LocalDateTime.ofEpochSecond(start, 0, ZoneOffset.UTC)
        val until = LocalDateTime.ofEpochSecond(end, 0, ZoneOffset.UTC)
        val values = repository.totals(from, until)
        runCatching { redis.opsForValue().set(key, values.joinToString(","), Duration.ofMinutes(30)) }
        return fields.zip(values).toMap()
    }
}
