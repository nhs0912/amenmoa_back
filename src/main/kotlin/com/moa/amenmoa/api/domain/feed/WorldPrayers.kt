package com.moa.amenmoa.api.domain.feed

import java.time.*
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.web.bind.annotation.*
import org.springframework.web.server.ResponseStatusException

@RestController
internal class WorldPrayers(private val db: JdbcTemplate, private val redis: StringRedisTemplate) {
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

    @GetMapping("/api/v1/world-prayers")
    fun summary(@RequestParam start: Long, @RequestParam end: Long): Map<String, Long> {
        // Admit only today's actual midnight pairs, including daylight saving changes.
        if (!allowed(start, end)) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val key = "world-prayers:v1:$start:$end"
        val cached = runCatching { redis.opsForValue().get(key)?.split(",")?.map(String::toLong) }.getOrNull()
        if (cached?.size == fields.size) return fields.zip(cached).toMap()
        val from = LocalDateTime.ofEpochSecond(start, 0, ZoneOffset.UTC)
        val until = LocalDateTime.ofEpochSecond(end, 0, ZoneOffset.UTC)
        // Legacy guest totals have no completion dates. Subtract post-cutoff events
        // for cumulative figures and use only dated events for yesterday.
        val values = db.queryForObject("""
            WITH recent AS (
              SELECT topic_id,guest,SUM(IF(finished_at>=?,seconds,0)) AS later,
                SUM(IF(finished_at<?,seconds,0)) AS yesterday
              FROM guest_prayer_events WHERE finished_at>=? GROUP BY topic_id,guest
            ), guests AS (
              SELECT g.guest,g.total_seconds-COALESCE(r.later,0) AS duration,COALESCE(r.yesterday,0) AS yesterday
              FROM guest_prayers g LEFT JOIN recent r USING(topic_id,guest)
              WHERE g.total_seconds>0
            )
            SELECT COUNT(DISTINCT account_id)+(SELECT COUNT(DISTINCT guest) FROM guests WHERE duration>0),
              COALESCE(SUM(seconds),0)+(SELECT COALESCE(SUM(duration),0) FROM guests),
              COUNT(DISTINCT IF(prayed_at>=?,account_id,NULL))+
                (SELECT COUNT(DISTINCT guest) FROM guests WHERE yesterday>0),
              COALESCE(SUM(IF(prayed_at>=?,seconds,0)),0)+(SELECT COALESCE(SUM(yesterday),0) FROM guests)
            FROM prayer_records WHERE deleted_at IS NULL AND seconds>0 AND prayed_at<?
        """, { row, _ -> (1..4).map { row.getLong(it) } }, until, until, from, from, from, until)!!
        runCatching { redis.opsForValue().set(key, values.joinToString(","), Duration.ofMinutes(30)) }
        return fields.zip(values).toMap()
    }
}
