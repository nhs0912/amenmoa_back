package com.moa.amenmoa.api.global.security

import kotlin.test.*
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

class SharedLinkFilterTests {
    @Test
    fun limitsGuestStartsWithoutBlockingFinishes() {
        val filter = SharedLinkFilter()
        repeat(60) { assertTrue(filter.admit("peer", true, 1)) }
        assertFalse(filter.admit("peer", true, 2))
        assertTrue(filter.admit("peer", false, 2))
        assertTrue(filter.admit("peer", true, 60000))
    }

    @Test
    fun sharedPagesAndContentCannotBeCachedOrIndexed() {
        for (path in listOf("/api/v1/invite/test", "/api/v1/pray/test", "/api/v1/pray/test/content")) {
            val response = MockHttpServletResponse()
            val request = MockHttpServletRequest().apply { servletPath = path }
            SharedLinkFilter().doFilter(request, response, MockFilterChain())
            assertContains(response.getHeader("Cache-Control").orEmpty(), "no-store")
            assertContains(response.getHeader("X-Robots-Tag").orEmpty(), "noindex")
            assertEquals("no-referrer", response.getHeader("Referrer-Policy"))
        }
    }
}
