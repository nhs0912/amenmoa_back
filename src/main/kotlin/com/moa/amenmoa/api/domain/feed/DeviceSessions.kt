package com.moa.amenmoa.api.domain.feed

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.util.concurrent.ConcurrentHashMap
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.*
import org.springframework.web.context.request.async.DeferredResult
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

internal fun Jwt.sessionKey() = getClaimAsString("session_id") ?: getClaimAsString("sid")

@Component
internal class DeviceSessions(private val db: JdbcTemplate) : WebMvcConfigurer, HandlerInterceptor {
    private val watches = ConcurrentHashMap<DeferredResult<Boolean>, Pair<String, String>>()

    override fun addInterceptors(registry: InterceptorRegistry) {
        registry.addInterceptor(this).addPathPatterns("/api/v1/**")
    }

    private fun label(agent: String): String {
        val os = listOf("iPhone", "iPad", "Android", "Windows", "Macintosh", "Linux", "Dart")
            .firstOrNull { it in agent } ?: "Web"
        val browser = when {
            "Edg/" in agent -> "Edge"
            "Firefox" in agent || "FxiOS" in agent -> "Firefox"
            "Chrome" in agent || "CriOS" in agent -> "Chrome"
            "Safari" in agent -> "Safari"
            else -> "AmenMoa"
        }
        return "$os · $browser"
    }

    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        val jwt = (request.userPrincipal as? JwtAuthenticationToken)?.token ?: return true
        val sid = jwt.sessionKey()
        val sub = jwt.subject
        val now = System.currentTimeMillis()
        // Also block freshly issued provider tokens and sessions that predate the status change.
        if (sid != null && sub != null && !restricted(sub)) {
            val last = db.query(
                "SELECT IF(revoked IS NULL,last_seen,-1) FROM device_sessions WHERE subject_id=? AND session_id=?",
                { r, _ -> r.getLong(1) }, sub, sid,
            ).firstOrNull()
            if (last == null) {
                db.update("""INSERT IGNORE INTO device_sessions(subject_id,session_id,device,registered,last_seen)
                    VALUES (?,?,?,?,?)""", sub, sid, label(request.getHeader("User-Agent").orEmpty()), now, now)
                if (active(sub, sid)) return true
            } else if (last >= 0) {
                if (now - last < 60000 || db.update(
                        "UPDATE device_sessions SET last_seen=? WHERE subject_id=? AND session_id=? AND revoked IS NULL",
                        now, sub, sid,
                    ) > 0) return true
            }
        }
        response.status = 401
        response.contentType = "application/json"
        response.writer.write("""{"code":"SESSION_REVOKED"}""")
        return false
    }

    private fun restricted(subject: String): Boolean {
        val localId = subject.toLongOrNull()
        val column = if (localId == null) "supabase_user_id" else "id"
        return db.queryForObject("SELECT EXISTS(SELECT 1 FROM accounts WHERE $column=? AND member_status <> 'ACTIVE')",
            Boolean::class.java, localId ?: subject) == true
    }

    private fun active(sub: String, sid: String) = db.queryForObject(
        "SELECT COUNT(*) FROM device_sessions WHERE subject_id=? AND session_id=? AND revoked IS NULL",
        Long::class.java, sub, sid,
    ) == 1L

    fun watch(jwt: Jwt, installation: String? = null): DeferredResult<Boolean> {
        val uuid = installation?.let { runCatching { java.util.UUID.fromString(it) }.getOrNull() }
        if (uuid != null && uuid.version() == 4) {
            db.update("""UPDATE device_sessions SET installation=?
                WHERE subject_id=? AND session_id=? AND revoked IS NULL AND installation IS NULL""",
                uuid.toString(), jwt.subject, jwt.sessionKey())
        }
        val key = jwt.subject!! to jwt.sessionKey()!!
        val result = DeferredResult<Boolean>(15000L, true)
        watches[result] = key
        result.onCompletion { watches.remove(result) }
        if (!active(key.first, key.second)) result.setResult(false)
        return result
    }

    fun list(jwt: Jwt): List<Map<String, Any?>> = db.query(
        """SELECT id, device, registered, last_seen, revoked, session_id=? AS mine, new_login FROM device_sessions
           WHERE subject_id=? ORDER BY mine DESC, registered DESC LIMIT 100""",
        { r, _ -> mapOf("id" to r.getString(1), "device" to r.getString(2),
            "registered" to r.getLong(3), "lastSeen" to r.getLong(4),
            "revoked" to r.getObject(5), "current" to r.getBoolean(6), "newLogin" to r.getBoolean(7)) },
        jwt.sessionKey(), jwt.subject,
    )

    fun revoke(subject: String, id: Long?) {
        val now = System.currentTimeMillis()
        if (id == null) {
            db.update("UPDATE device_sessions SET revoked=? WHERE subject_id=? AND revoked IS NULL", now, subject)
        } else {
            db.update("UPDATE device_sessions SET revoked=? WHERE subject_id=? AND id=? AND revoked IS NULL", now, subject, id)
        }
        for (subscriptions in listOf("web_push_subscriptions", "mobile_push_tokens")) {
            if (id == null) {
                db.update("DELETE s FROM $subscriptions s JOIN accounts a ON a.id=s.account_id WHERE a.supabase_user_id=?", subject)
            } else {
                db.update("""DELETE s FROM $subscriptions s JOIN accounts a ON a.id=s.account_id
                    JOIN device_sessions d ON d.subject_id=a.supabase_user_id AND d.session_id=s.session_id
                    WHERE d.subject_id=? AND d.id=?""", subject, id)
            }
        }
        watches.forEach { (result, key) ->
            if (key.first == subject && (id == null || !active(subject, key.second))) result.setResult(false)
        }
    }
}

@RestController
@RequestMapping("/api/v1/me/devices")
internal class DeviceController(private val sessions: DeviceSessions) {
    @GetMapping
    fun devices(@AuthenticationPrincipal jwt: Jwt) = sessions.list(jwt)

    @GetMapping("/watch")
    fun watch(@AuthenticationPrincipal jwt: Jwt,
        @RequestHeader("X-Installation", required = false) installation: String? = null,
    ) = sessions.watch(jwt, installation)

    @DeleteMapping("/current")
    fun current(@AuthenticationPrincipal jwt: Jwt) {
        val current = sessions.list(jwt).first { it["current"] == true }
        sessions.revoke(jwt.subject!!, current["id"].toString().toLong())
    }

    @DeleteMapping("/{id}")
    fun remove(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: Long) = sessions.revoke(jwt.subject!!, id)

    @DeleteMapping
    fun all(@AuthenticationPrincipal jwt: Jwt) = sessions.revoke(jwt.subject!!, null)
}
