package com.moa.amenmoa.api.domain.admin

import com.moa.amenmoa.api.domain.admin.repository.AdminRepository
import com.moa.amenmoa.api.domain.admin.service.*
import com.moa.amenmoa.api.domain.feed.DeviceSessions
import com.moa.amenmoa.api.domain.feed.PrayerFeedAccountResolver
import kotlin.test.Test
import kotlin.test.assertFailsWith
import org.mockito.Mockito.*
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.server.ResponseStatusException

import java.time.LocalDate
import kotlin.test.assertEquals

class DashboardPeriodTests {
    private val repository = mock(AdminRepository::class.java)
    private val sessions = mock(DeviceSessions::class.java)
    private val accounts = mock(PrayerFeedAccountResolver::class.java)
    private val jwt = mock(Jwt::class.java)
    private val service = AdminService(repository, mock(com.moa.amenmoa.api.domain.user.repository.AccountStatisticsRepository::class.java), mock(com.moa.amenmoa.api.domain.growth.GrowthRepository::class.java), accounts, mock(com.moa.amenmoa.api.domain.feed.PrayerFeed::class.java), sessions, mock(com.moa.amenmoa.api.domain.feed.ApiDiagnostics::class.java))


    init {
        `when`(accounts.resolve(jwt)).thenReturn(1L)
        `when`(repository.adminCount(1L)).thenReturn(1L)
    }


    @Test
    fun yearAndLeapMonthUseDifferentBuckets() {
        val first = LocalDate.of(2024, 1, 1)
        `when`(repository.firstDay()).thenReturn(first)
        `when`(repository.dailyTotals(first, LocalDate.of(2024, 12, 31)))
            .thenReturn(mapOf("2024-02-01" to 15L, "2024-02-29" to 30L))
        val year = service.dashboard(jwt, 7, 2024)["daily"] as List<*>
        assertEquals(12, year.size)
        assertEquals(mapOf("date" to "2024-02", "seconds" to 45L), year[1])
        val month = service.dashboard(jwt, 7, 2024, 2)["daily"] as List<*>
        assertEquals(29, month.size)
        assertEquals(mapOf("date" to "2024-02-29", "seconds" to 0L), month.last())
    }

    @Test
    fun allAndRollingPeriods() {
        `when`(repository.firstDay()).thenReturn(LocalDate.of(2020, 3, 18))
        assertEquals("2020-03-18", service.dashboard(jwt, 0)["start"])
        for (days in listOf(7, 30, 60)) {
            assertEquals(days, (service.dashboard(jwt, days)["daily"] as List<*>).size)
        }
        assertFailsWith<ResponseStatusException> { service.dashboard(jwt, 7, month = 1) }
        assertFailsWith<ResponseStatusException> { service.dashboard(jwt, 7, 2024, 13) }
        assertFailsWith<ResponseStatusException> { service.dashboard(jwt, 7, 9999) }
    }
}
