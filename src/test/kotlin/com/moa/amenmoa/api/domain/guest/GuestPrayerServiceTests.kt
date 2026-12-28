package com.moa.amenmoa.api.domain.guest

import com.moa.amenmoa.api.domain.guest.dto.GuestFinish
import com.moa.amenmoa.api.domain.guest.repository.GuestPrayerRepository
import com.moa.amenmoa.api.domain.guest.repository.GuestTopic
import com.moa.amenmoa.api.domain.guest.service.GuestPrayerService
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.mockito.Mockito.*
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException

class GuestPrayerServiceTests {
    private val repository = mock(GuestPrayerRepository::class.java)
    private val service = GuestPrayerService(repository)
    private val token = "A".repeat(32)

    @Test
    fun malformedTokenNeverQueriesDatabase() {
        val failure = assertFailsWith<ResponseStatusException> { service.topic("invalid") }
        assertEquals(HttpStatus.NOT_FOUND, failure.statusCode)
        verifyNoInteractions(repository)
    }

    @Test
    fun finishLocksTopicAndReturnsPreviouslyRecordedDuration() {
        val input = GuestFinish(UUID.randomUUID(), UUID.randomUUID(), 100)
        `when`(repository.topic(token, true)).thenReturn(GuestTopic(1L, "Title", "Body"))
        `when`(repository.finish(1L, input.guest, input.session, 100)).thenReturn(90)
        assertEquals(mapOf("seconds" to 90), service.finish(token, input))
    }

    @Test
    fun invalidDurationDoesNotWrite() {
        `when`(repository.topic(token, true)).thenReturn(GuestTopic(1L, "Title", "Body"))
        val failure = assertFailsWith<ResponseStatusException> {
            service.finish(token, GuestFinish(UUID.randomUUID(), UUID.randomUUID(), 14401))
        }
        assertEquals(HttpStatus.BAD_REQUEST, failure.statusCode)
        verify(repository).topic(token, true)
        verifyNoMoreInteractions(repository)
    }
}
