package com.moa.amenmoa.api.domain.feed

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.time.Instant
import java.util.Locale
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import com.moa.amenmoa.api.global.security.AUTH_PATH
import com.moa.amenmoa.api.global.security.SUPABASE_PASSWORD_LOGIN_PATH
import java.util.UUID
import org.slf4j.LoggerFactory
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.servlet.HandlerMapping

internal data class ApiIncident(
    val id: String,
    val time: String,
    val status: Int,
    val method: String,
    val route: String,
    val elapsedMs: Long,
    val cause: String,
    val frames: List<String>,
    val country: String,
    val authenticated: Boolean,
    val member: String? = null,
    val device: String,

)

internal data class CountryActivity(
    val country: String,
    var attempts: Long = 0,
    var successes: Long = 0,
    var authenticatedRequests: Long = 0,
)

@Component
internal class DiagnosticIdentity : WebMvcConfigurer, HandlerInterceptor {
    override fun addInterceptors(registry: InterceptorRegistry) {
        registry.addInterceptor(this).addPathPatterns("/api/v1/**")
    }

    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        val principal = request.userPrincipal as? JwtAuthenticationToken
        if (principal?.isAuthenticated == true) request.setAttribute("diagnostic.subject", principal.token.subject)
        return true
    }
}

@Component
@Order(-150)
internal class ApiDiagnostics(
    @Value("\${AMENMOA_TRUST_CF_COUNTRY:false}") val trustCountry: Boolean,
) : OncePerRequestFilter() {
    private val countries = Locale.getISOCountries().toSet()
    private val activity = mutableMapOf<String, CountryActivity>()
    private val subjects = mutableMapOf<String, String>()
    val since = Instant.now().toString()

    @Synchronized
    fun summary() = activity.values.map { it.copy() }.sortedByDescending { it.attempts }

    @Synchronized
    private fun count(country: String, login: Boolean, authenticated: Boolean, success: Boolean) {
        if (!login && !(authenticated && success)) return
        val row = activity.getOrPut(country) { CountryActivity(country) }
        if (login) {
            row.attempts++
            if (success) row.successes++
        }
        if (authenticated && success) row.authenticatedRequests++
    }
    private val log = LoggerFactory.getLogger(ApiDiagnostics::class.java)
    private val server = ArrayDeque<ApiIncident>()
    private val client = ArrayDeque<ApiIncident>()

    @Synchronized
    fun recent(category: Int) = (if (category == 5) server else client).map { it to subjects[it.id] }

    @Synchronized
    private fun record(event: ApiIncident, subject: String?) {
        val queue = if (event.status >= 500) server else client
        queue.addFirst(event)
        if (subject != null) subjects[event.id] = subject
        if (queue.size > 300) subjects.remove(queue.removeLast().id)
    }

    override fun shouldNotFilter(request: HttpServletRequest) = !request.requestURI.startsWith("/api/v1/")

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val id = UUID.randomUUID().toString()
        response.setHeader("X-Request-ID", id)
        val start = System.nanoTime()
        var failure: Exception? = null
        try {
            chain.doFilter(request, response)
        } catch (e: Exception) {
            failure = e
            throw e
        } finally {
            val status = if (failure != null) 500 else response.status
            val subject = request.getAttribute("diagnostic.subject") as? String
            val country = if (trustCountry) request.getHeader("CF-IPCountry")?.takeIf { it in countries } ?: "ZZ" else "ZZ"
            val login = request.method == "POST" && request.requestURI in setOf("$AUTH_PATH/login", SUPABASE_PASSWORD_LOGIN_PATH)
            if (!request.requestURI.startsWith("/api/v1/admin/")) {
                count(country, login, subject != null, status in 200..299)
            }
            if (status >= 400) {
                val agent = request.getHeader("User-Agent").orEmpty()
                val device = when {
                    "iPhone" in agent || "iPad" in agent -> "iOS"
                    "Android" in agent -> "Android"
                    "Windows" in agent -> "Windows"
                    "Macintosh" in agent -> "macOS"
                    "Linux" in agent -> "Linux"
                    else -> "기타"
                }
                // Only MVC templates, never raw URLs, headers, bodies or exception messages.
                val route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE)?.toString() ?: "—"
                val error = failure ?: request.getAttribute("amenmoa.diagnostic") as? Throwable
                val root = generateSequence(error) { it.cause }.take(8).lastOrNull()
                val frames = root?.stackTrace.orEmpty().filter { it.className.startsWith("com.moa.amenmoa.") }
                    .take(5).map { it.toString() }
                val event = ApiIncident(id, Instant.now().toString(), status, request.method.take(12), route,
                    (System.nanoTime() - start) / 1_000_000, request.getAttribute("diagnostic.code") as? String
                        ?: root?.javaClass?.simpleName ?: org.springframework.http.HttpStatus.resolve(status)?.name ?: "HTTP $status",
                    frames, country, subject != null, device = device)
                record(event, subject)
                if (status >= 500) log.error("API incident {}", event)
            }
        }
    }
}
