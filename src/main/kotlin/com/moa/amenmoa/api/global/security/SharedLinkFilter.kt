package com.moa.amenmoa.api.global.security

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

@Component
internal class SharedLinkFilter : OncePerRequestFilter() {
    private val windows = HashMap<String, Int>()
    private var minute = -1L

    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        request.servletPath != "/api/v1/discovery/event" && !request.servletPath.startsWith("/api/v1/pray/") && !request.servletPath.startsWith("/api/v1/invite/")

    // Bound memory and use only the peer address, never the token or untrusted forwarding headers.
    @Synchronized
    internal fun admit(peer: String, start: Boolean, now: Long): Boolean {
        if (minute != now / 60000) {
            windows.clear()
            minute = now / 60000
        }
        val key = "$peer:$start"
        val count = windows[key] ?: if (windows.size < 8192) 0 else return false
        val limit = if (start) 60 else 600
        if (count >= limit) return false
        windows[key] = count + 1
        return true
    }

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        response.setHeader("Cache-Control", "private, no-store")
        response.setHeader("X-Robots-Tag", "noindex, nofollow, noarchive, nosnippet")
        response.setHeader("Referrer-Policy", "no-referrer")
        val now = System.currentTimeMillis()
        if (!admit(request.remoteAddr, request.servletPath.endsWith("/start"), now)) {
            response.setHeader("Retry-After", (60 - now / 1000 % 60).toString())
            response.status = 429
            return
        }
        chain.doFilter(request, response)
    }
}
