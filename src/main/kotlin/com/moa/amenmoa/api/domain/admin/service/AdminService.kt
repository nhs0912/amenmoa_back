package com.moa.amenmoa.api.domain.admin.service

import com.moa.amenmoa.api.domain.user.repository.AccountStatisticsRepository
import com.moa.amenmoa.api.domain.admin.repository.AdminRepository
import com.moa.amenmoa.api.domain.feed.ApiDiagnostics
import com.moa.amenmoa.api.domain.feed.ApiIncident
import com.moa.amenmoa.api.domain.feed.DeviceSessions
import com.moa.amenmoa.api.domain.feed.PrayerFeed
import com.moa.amenmoa.api.domain.feed.PrayerFeedAccountResolver
import com.moa.amenmoa.api.domain.group.DeleteGroup
import java.time.LocalDate
import java.time.ZoneOffset
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException

internal data class ReportReview(val version: Long, val hide: Boolean)

internal enum class MemberStatus { ACTIVE, INACTIVE, LOCKED }
internal data class StatusChange(val previous: MemberStatus, val status: MemberStatus)

@Service
internal class AdminService(
    private val repository: AdminRepository,
    private val statistics: AccountStatisticsRepository,
    private val growth: com.moa.amenmoa.api.domain.growth.GrowthRepository,
    private val accounts: PrayerFeedAccountResolver,
    private val feed: PrayerFeed,
    private val sessions: DeviceSessions,
    private val diagnostics: ApiDiagnostics,
) {
    private fun admin(jwt: Jwt): Long {
        val id = accounts.resolve(jwt)
        if (repository.adminCount(id) != 1L)
            throw ResponseStatusException(HttpStatus.FORBIDDEN)
        return id
    }

    fun reports(jwt: Jwt, page: Int, filter: String): List<Map<String, Any?>> {
        admin(jwt)
        if (page !in 0..1000000 || filter !in setOf("all", "pending", "hidden", "resolved", "reporters", "members"))
            throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        return repository.reports(page, filter)
    }

    @Transactional
    fun reviewMemberReport(jwt: Jwt, reportId: Long) {
        val actor = admin(jwt)
        if (!repository.reviewMemberReport(reportId)) throw ResponseStatusException(HttpStatus.CONFLICT)
        repository.audit(actor, "member_review", reportId)
    }

    @Transactional
    fun review(jwt: Jwt, id: Long, request: ReportReview) {
        val actor = admin(jwt)
        if (!repository.review(id, request.version, request.hide))
            throw ResponseStatusException(HttpStatus.CONFLICT)
        repository.audit(actor, if (request.hide) "report_hide" else "report_clear", id)
    }

    @Transactional
    fun changeStatus(jwt: Jwt, id: Long, change: StatusChange) {
        val actor = admin(jwt)
        if (actor == id || change.previous == change.status ||
            !repository.changeStatus(id, change.previous.name, change.status.name)
        ) throw ResponseStatusException(HttpStatus.CONFLICT)
        repository.audit(actor, "user_${change.status.name}", id)
        if (change.status != MemberStatus.ACTIVE) {
            setOf(repository.memberSubject(id), id.toString()).forEach { sessions.revoke(it, null) }
        }
    }

    fun security(jwt: Jwt): Map<String, Any> {
        admin(jwt)
        val activity = diagnostics.summary()
        return mapOf(
            "since" to diagnostics.since,
            "success" to activity.sumOf { it.successes },
            "failed" to activity.sumOf { it.attempts - it.successes },
            "active" to repository.active(),
            "devices" to repository.devices(),
        )
    }

    fun revoke(jwt: Jwt, id: Long) {
        val actor = admin(jwt)
        val sub = repository.subject(id) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        if (sub == jwt.subject) throw ResponseStatusException(HttpStatus.FORBIDDEN)
        repository.audit(actor, "session", id)
        sessions.revoke(sub, id)
    }

    fun activity(jwt: Jwt): Map<String, Any> {
        admin(jwt)
        return mapOf("since" to diagnostics.since, "enabled" to diagnostics.trustCountry, "rows" to diagnostics.summary())
    }

    fun errors(jwt: Jwt, category: Int): List<ApiIncident> {
        admin(jwt)
        if (category !in 4..5) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val events = diagnostics.recent(category)
        val subjects = events.mapNotNull { it.second }.distinct()
        if (subjects.isEmpty()) return events.map { it.first }
        val members = repository.identities(subjects)
        return events.map { (event, subject) -> event.copy(member = subject?.let { members[it] }) }
    }

    fun rankings(jwt: Jwt, metric: String,
                 days: Int): List<Map<String, Any?>> {
        admin(jwt)
        if (metric !in setOf("posts", "time") || days !in listOf(1, 7, 30, 0)) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val today = LocalDate.now(ZoneOffset.ofHours(9))
        val start = if (days == 0) LocalDate.of(1970, 1, 1) else today.minusDays(days - 1L)
        return repository.rankings(metric, start, today)
    }

    fun dashboard(jwt: Jwt, days: Int, year: Int? = null, month: Int? = null): Map<String, Any> {
        admin(jwt)
        val today = LocalDate.now(ZoneOffset.ofHours(9))
        if (days !in listOf(0, 7, 30, 60) || (year != null && year !in 1970..today.year) ||
            (month != null && (year == null || month !in 1..12))) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        }
        val first = minOf(repository.firstDay(), today)
        val start = when {
            year != null -> LocalDate.of(year, month ?: 1, 1)
            days == 0 -> first
            else -> today.minusDays(days - 1L)
        }
        if (start > today) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val end = when {
            year == null -> today
            month == null -> minOf(today, start.plusYears(1).minusDays(1))
            else -> minOf(today, start.plusMonths(1).minusDays(1))
        }
        val monthly = month == null && (year != null || days == 0)
        fun bucket(date: LocalDate) = if (monthly) date.withDayOfMonth(1) else date
        val totals = repository.dailyTotals(start, end).entries
            .groupingBy { bucket(LocalDate.parse(it.key)) }.fold(0L) { sum, entry -> sum + entry.value }
        val dates = generateSequence(bucket(start)) { if (monthly) it.plusMonths(1) else it.plusDays(1) }
        return repository.periodStats(start, end) + mapOf(
            "firstYear" to first.year, "today" to today.toString(),
            "start" to start.toString(), "end" to end.toString(),
            "browserStart" to maxOf(start, today.minusDays(36)).toString(),
            "growth" to growth.summary(start, end, year == null && days != 0),
            "users" to statistics.activeCount(),
            "joined" to statistics.activeCount(today.atStartOfDay().toInstant(ZoneOffset.ofHours(9))),
            "rooms" to repository.rooms(),
            "topics" to repository.topics(),
            "daily" to dates.takeWhile { it <= end }.map {
                mapOf("date" to it.toString().take(if (monthly) 7 else 10), "seconds" to (totals[it] ?: 0L))
            }.toList(),
        )
    }

    fun list(jwt: Jwt, section: String,
             identities: Boolean,
             page: Int, q: String): List<Map<String, Any?>> {
        admin(jwt)
        if (page !in 0..1000000 || q.length > 120) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        return repository.list(section, identities, page, q)
    }

    @Transactional
    fun remove(jwt: Jwt, section: String,
               id: Long, request: DeleteGroup) {
        val actor = admin(jwt)
        if (section == "groups") {
            feed.deleteGroup(actor, id, request.confirmation)
        } else {
            val title = repository.lockPublicTitle(id)
            if (title != request.confirmation) throw ResponseStatusException(HttpStatus.CONFLICT)
            feed.delete(actor, id)
        }
        repository.audit(actor, section, id)
    }
}
