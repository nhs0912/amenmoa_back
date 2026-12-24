package com.moa.amenmoa.api.domain.feed

import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ApiDiagnosticsTests {
    @Test
    fun countryAndIdentity() {
        val filter = ApiDiagnostics(true)
        fun hit(path: String, status: Int, authenticated: Boolean = false) {
            val request = MockHttpServletRequest("POST", "/api/v1/$path")
            request.addHeader("CF-IPCountry", "KR")
            request.addHeader("User-Agent", "Android private")
            if (authenticated) request.setAttribute("diagnostic.subject", "internal-only")
            filter.doFilter(request, MockHttpServletResponse().apply { this.status = status }) { _, _ -> }
        }
        hit("auth/login", 401)
        hit("auth/supabase/login", 200)
        hit("me", 200, true)
        hit("me", 403, true)
        assertEquals(CountryActivity("KR", 2, 1, 1), filter.summary().single())
        val (event, subject) = filter.recent(4).first()
        assertEquals("internal-only", subject)
        assertFalse(event.toString().contains("internal-only"))
        assertEquals("Android", event.device)
        val disabled = ApiDiagnostics(false)
        val login = MockHttpServletRequest("POST", "/api/v1/auth/login")
        login.addHeader("CF-IPCountry", "KR")
        disabled.doFilter(login, MockHttpServletResponse()) { _, _ -> }
        assertEquals("ZZ", disabled.summary().single().country)
    }
}
