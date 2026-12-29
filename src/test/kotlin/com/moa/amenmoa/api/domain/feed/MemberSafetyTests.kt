package com.moa.amenmoa.api.domain.feed

import com.moa.amenmoa.api.domain.prayer.PrayerTopics
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.mockito.Mockito.*
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.jwt.Jwt

class MemberSafetyTests {
    private val jdbc = mock(JdbcTemplate::class.java)
    private val accounts = mock(PrayerFeedAccountResolver::class.java)
    private val jwt = mock(Jwt::class.java)
    private val safety = MemberSafety(accounts, jdbc, mock(PrayerTopics::class.java))

    @Test
    fun rejectsSelfReportArbitraryTextAndInaccessibleTargets() {
        `when`(accounts.resolve(jwt)).thenReturn(1L)
        fun reject(id: Long, reason: String) = assertFailsWith<FeedFailure> {
            safety.reportMember(jwt, id, MemberReport(reason))
        }.status
        assertEquals(HttpStatus.NOT_FOUND, reject(1, "SPAM"))
        assertEquals(HttpStatus.BAD_REQUEST, reject(2, "free text"))
        verifyNoInteractions(jdbc)
        assertEquals(HttpStatus.NOT_FOUND, reject(2, "HARASSMENT"))
        verify(jdbc).queryForList(contains("blocked_pairs"), eq(2L), eq(1L), eq(2L))
        verifyNoMoreInteractions(jdbc)
    }
}
