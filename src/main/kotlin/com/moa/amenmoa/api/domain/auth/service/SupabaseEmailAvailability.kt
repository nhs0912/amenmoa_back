package com.moa.amenmoa.api.domain.auth.service

import jakarta.validation.Validator
import jakarta.validation.constraints.Email
import java.net.http.HttpClient
import java.time.Duration
import java.util.HexFormat
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Service
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.server.ResponseStatusException
import reactor.core.publisher.Mono
import reactor.core.scheduler.Schedulers
import tools.jackson.databind.JsonNode

@Service
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
class SupabaseEmailAvailability(
    @Value("\${amenmoa.auth.supabase-url}") supabaseUrl: String,
    @Value("\${amenmoa.auth.supabase-secret-key}") private val secretKey: String,
    private val validator: Validator,
    private val redis: ReactiveStringRedisTemplate,
) {
    private val projectOrigin = supabaseUrl.trim().trimEnd('/')
    private val supabase = RestClient.builder()
        .baseUrl(projectOrigin)
        .requestFactory(JdkClientHttpRequestFactory(HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3)).build()).apply { setReadTimeout(Duration.ofSeconds(3)) })
        .build()

    private var windowStartedAt = System.nanoTime()
    private var requestCount = 0

    fun isAvailable(input: String): Boolean {
        if (input.length > 512) throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid email")
        val email = input.trim().lowercase(Locale.ROOT)
        if (email.isEmpty() || email.length > 254 || validator.validate(EmailAddress(email)).isNotEmpty()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid email")
        }
        if (!secretKey.startsWith("sb_secret_")) throw unavailable()
        checkRequestLimit()

        val key = cacheKey(email)
        if (redisResult(redis.hasKey(key))) return false

        val exists = try {
            supabase.post()
                .uri("/rest/v1/rpc/amenmoa_email_exists")
                .header("apikey", secretKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf("p_email" to email))
                .retrieve()
                .body(Boolean::class.javaObjectType)
        } catch (_: RestClientException) {
            throw unavailable()
        } ?: throw unavailable()
        if (exists) {
            // Reuse recent duplicate results. An available address always needs a fresh Supabase lookup.
            redisResult(redis.opsForValue().set(key, "1", TAKEN_TTL))
        }
        return !exists
    }

    // Only signup needs this distinction. Contact email changes must still reject reserved addresses.
    fun isPendingSignup(input: String): Boolean {
        val email = input.trim().lowercase(Locale.ROOT)
        val users = try {
            supabase.get()
                .uri("/auth/v1/admin/users?filter={email}&per_page=10", email)
                .headers {
                    it.set("apikey", secretKey)
                    it.setBearerAuth(secretKey)
                }
                .retrieve()
                .body(JsonNode::class.java)?.path("users")
        } catch (_: RestClientException) {
            throw unavailable()
        }
        if (users == null || !users.isArray) throw unavailable()
        return users.any { user ->
            user.path("email").stringValue(null).equals(email, ignoreCase = true) &&
                !user.path("confirmation_sent_at").stringValue(null).isNullOrBlank() &&
                user.path("email_confirmed_at").stringValue(null).isNullOrBlank() &&
                user.path("app_metadata").path("provider").stringValue(null) == "email"
        }
    }

    // Lettuce can block on first connection acquisition. Keep it within the cache budget too.
    private fun redisResult(operation: Mono<Boolean>): Boolean =
        operation.subscribeOn(Schedulers.boundedElastic()).timeout(CACHE_TIMEOUT).onErrorReturn(false).block() == true

    private fun cacheKey(email: String): String {
        // Use a keyed digest so Redis access alone does not reveal the email through dictionary guesses.
        val hmac = Mac.getInstance("HmacSHA256")
        hmac.init(SecretKeySpec(secretKey.toByteArray(Charsets.UTF_8), hmac.algorithm))
        val digest = hmac.doFinal("$projectOrigin\n$email".toByteArray(Charsets.UTF_8))
        return "amenmoa:auth:supabase:email-taken:${HexFormat.of().formatHex(digest)}"
    }

    @Synchronized
    private fun checkRequestLimit() {
        val now = System.nanoTime()
        if (now - windowStartedAt >= Duration.ofMinutes(1).toNanos()) {
            windowStartedAt = now
            requestCount = 0
        }
        if (requestCount >= 120) throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS)
        requestCount++
    }

    private fun unavailable() = ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Email availability unavailable")

    private data class EmailAddress(@field:Email val value: String)

    private companion object {
        val CACHE_TIMEOUT: Duration = Duration.ofMillis(250)
        val TAKEN_TTL: Duration = Duration.ofSeconds(15)
    }
}
