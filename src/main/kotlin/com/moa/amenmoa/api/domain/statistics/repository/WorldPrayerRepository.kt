package com.moa.amenmoa.api.domain.statistics.repository

import java.time.*
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

@Repository
internal class WorldPrayerRepository(private val jdbc: JdbcTemplate) {

    fun totals(from: LocalDateTime, until: LocalDateTime): List<Long> {
        // Legacy guest totals have no completion dates. Subtract post-cutoff events
        // for cumulative figures and use only dated events for yesterday.
        return jdbc.queryForObject("""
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
    }
}
