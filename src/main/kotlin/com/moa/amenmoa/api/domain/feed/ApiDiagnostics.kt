package com.moa.amenmoa.api.domain.feed

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.time.Instant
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
)

@Component
@Order(-150)
internal class ApiDiagnostics : OncePerRequestFilter() {
    private val log = LoggerFactory.getLogger(ApiDiagnostics::class.java)
    private val server = ArrayDeque<ApiIncident>()
    private val client = ArrayDeque<ApiIncident>()

    @Synchronized
    fun recent(category: Int) = (if (category == 5) server else client).toList()

    @Synchronized
    private fun record(event: ApiIncident) {
        val queue = if (event.status >= 500) server else client
        queue.addFirst(event)
        if (queue.size > 300) queue.removeLast()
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
            if (status >= 400) {
                // Only MVC templates, never raw URLs, headers, bodies or exception messages.
                val route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE)?.toString() ?: "—"
                val error = failure ?: request.getAttribute("amenmoa.diagnostic") as? Throwable
                val root = generateSequence(error) { it.cause }.take(8).lastOrNull()
                val frames = root?.stackTrace.orEmpty().filter { it.className.startsWith("com.moa.amenmoa.") }
                    .take(5).map { it.toString() }
                val event = ApiIncident(id, Instant.now().toString(), status, request.method.take(12), route,
                    (System.nanoTime() - start) / 1_000_000, root?.javaClass?.simpleName ?: "HTTP $status", frames)
                record(event)
                if (status >= 500) log.error("API incident {}", event)
            }
        }
    }
}
