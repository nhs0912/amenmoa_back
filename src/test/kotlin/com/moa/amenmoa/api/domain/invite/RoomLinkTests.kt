package com.moa.amenmoa.api.domain.invite

import java.util.Locale
import kotlin.test.*
import org.mockito.Mockito.*
import org.springframework.web.server.ResponseStatusException

class RoomLinkTests {
    @Test
    fun previewEscapesRoomTitleAndLocalizesJoinLink() {
        val token = "a".repeat(43)
        for ((locale, action) in mapOf(Locale.KOREAN to "기도방 참여하기", Locale.ENGLISH to "Join prayer room", Locale.JAPANESE to "参加する")) {
            val html = invitePage(token, RoomPreview("\"><script>alert(1)</script>", 2), locale)
            assertFalse(html.contains("<script>"))
            assertContains(html, "&lt;script&gt;")
            assertContains(html, "https://app.amenmoa.com/#invite=$token")
            assertContains(html, action)
            assertContains(html, "og:image")
        }
    }

    @Test
    fun malformedTokensNeverQueryTheDatabase() {
        val repository = mock(RoomLinkRepository::class.java)
        assertFailsWith<ResponseStatusException> { RoomLinkService(repository).preview("bad") }
        verifyNoInteractions(repository)
    }

    @Test
    fun fullLinkAllowsOnlyExistingVisitorsToRetry() {
        val links = mock(RoomLinkRepository::class.java)
        val token = "A".repeat(43)
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
        `when`(links.find(hash)).thenReturn(8L)
        `when`(links.find(hash, true)).thenReturn(8L)
        `when`(links.lockPublicRoom(8L)).thenReturn(3L)
        `when`(links.visitors(8L)).thenReturn((1L..100L).toList())
        val service = RoomLinkService(links)
        assertEquals(8L, service.accept(token, 50L))
        assertFailsWith<ResponseStatusException> { service.accept(token, 101L) }
        verify(links, never()).record(anyLong(), anyLong())
    }
}
