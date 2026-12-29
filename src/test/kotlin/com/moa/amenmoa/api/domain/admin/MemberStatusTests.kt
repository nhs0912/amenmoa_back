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

class MemberStatusTests {
    private val repository = mock(AdminRepository::class.java)
    private val sessions = mock(DeviceSessions::class.java)
    private val accounts = mock(PrayerFeedAccountResolver::class.java)
    private val jwt = mock(Jwt::class.java)
    private val service = AdminService(repository, mock(com.moa.amenmoa.api.domain.user.repository.AccountStatisticsRepository::class.java), mock(com.moa.amenmoa.api.domain.growth.GrowthRepository::class.java), accounts, mock(com.moa.amenmoa.api.domain.feed.PrayerFeed::class.java), sessions, mock(com.moa.amenmoa.api.domain.feed.ApiDiagnostics::class.java))
    private val change = StatusChange(MemberStatus.ACTIVE, MemberStatus.INACTIVE)

    init {
        `when`(accounts.resolve(jwt)).thenReturn(1L)
        `when`(repository.adminCount(1L)).thenReturn(1L)
    }

    @Test
    fun protectedOrStaleChangesDoNotRevokeSessions() {
        assertFailsWith<ResponseStatusException> { service.changeStatus(jwt, 1L, change) }
        assertFailsWith<ResponseStatusException> { service.changeStatus(jwt, 2L, change) }
        verifyNoInteractions(sessions)
    }

    @Test
    fun deactivationAuditsAndRevokesBothLoginTypes() {
        `when`(repository.changeStatus(2L, "ACTIVE", "INACTIVE")).thenReturn(true)
        `when`(repository.memberSubject(2L)).thenReturn("provider-id")
        service.changeStatus(jwt, 2L, change)
        verify(repository).audit(1L, "user_INACTIVE", 2L)
        verify(sessions).revoke("provider-id", null)
        verify(sessions).revoke("2", null)
    }

    @Test
    fun memberReportsRequireAdminAndOnlyAuditSuccessfulReviews() {
        `when`(repository.adminCount(1L)).thenReturn(0L)
        assertFailsWith<ResponseStatusException> { service.reports(jwt, 0, "members") }
        assertFailsWith<ResponseStatusException> { service.reviewMemberReport(jwt, 9L) }
        verify(repository, never()).reviewMemberReport(9L)
        verify(repository, never()).reports(0, "members")

        `when`(repository.adminCount(1L)).thenReturn(1L)
        `when`(repository.reviewMemberReport(9L)).thenReturn(true, false)
        service.reports(jwt, 0, "members")
        verify(repository).reports(0, "members")
        service.reviewMemberReport(jwt, 9L)
        assertFailsWith<ResponseStatusException> { service.reviewMemberReport(jwt, 9L) }
        verify(repository, times(1)).audit(1L, "member_review", 9L)
        verifyNoInteractions(sessions)
    }

    @Test
    fun activationDoesNotRevokeSessions() {
        `when`(repository.changeStatus(2L, "LOCKED", "ACTIVE")).thenReturn(true)
        service.changeStatus(jwt, 2L, StatusChange(MemberStatus.LOCKED, MemberStatus.ACTIVE))
        verify(repository).audit(1L, "user_ACTIVE", 2L)
        verifyNoInteractions(sessions)
    }
}
