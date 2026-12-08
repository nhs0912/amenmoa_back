package com.moa.amenmoa.api.domain.auth.service

import com.sun.net.httpserver.HttpServer
import jakarta.validation.Validation
import java.net.InetSocketAddress
import java.time.Duration
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.data.redis.core.ReactiveValueOperations
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import reactor.core.publisher.Mono
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SupabaseEmailAvailabilityTests {
    @Test
    fun `uses Supabase as the source of truth and denies availability when lookup fails`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val replies = ArrayDeque(listOf(200 to "true", 200 to "false", 503 to "{}", 200 to "true"))
        val emails = mutableListOf<String>()
        val keys = mutableListOf<String>()
        server.createContext("/rest/v1/rpc/amenmoa_email_exists") { exchange ->
            emails += exchange.requestBody.bufferedReader().use { it.readText() }
            keys += exchange.requestHeaders.getFirst("apikey")
            val (status, body) = replies.removeFirst()
            val bytes = body.toByteArray()
            exchange.responseHeaders.set("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            Validation.buildDefaultValidatorFactory().use { factory ->
                val url = "http://127.0.0.1:${server.address.port}"
                val cache = FakeRedis()
                val service = SupabaseEmailAvailability(url, "sb_secret_test_only", factory.validator, cache.redis)
                assertFalse(service.isAvailable(" MEMBER@EXAMPLE.COM "))
                assertFalse(service.isAvailable("member@example.com"))
                assertEquals(1, emails.size)
                assertTrue(service.isAvailable("new@example.com"))
                assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertFailsWith<ResponseStatusException> {
                    service.isAvailable("new@example.com")
                }.statusCode)
                assertEquals(HttpStatus.BAD_REQUEST, assertFailsWith<ResponseStatusException> {
                    service.isAvailable("bad-input")
                }.statusCode)
                assertEquals(1, cache.ttls.size)
                assertEquals(Duration.ofSeconds(15), cache.ttls.single())
                assertTrue(cache.cachedKeys.single().matches(Regex("amenmoa:auth:supabase:email-taken:[a-f0-9]{64}")))

                cache.offline = true
                assertFalse(service.isAvailable("member@example.com"))

                val unconfiguredCache = mock(ReactiveStringRedisTemplate::class.java)
                val unconfigured = SupabaseEmailAvailability(url, "", factory.validator, unconfiguredCache)
                assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertFailsWith<ResponseStatusException> {
                    unconfigured.isAvailable("new@example.com")
                }.statusCode)
                verifyNoInteractions(unconfiguredCache)
            }
            assertEquals(4, emails.size)
            assertContains(emails.first(), "\"p_email\":\"member@example.com\"")
            assertEquals(setOf("sb_secret_test_only"), keys.toSet())
        } finally {
            server.stop(0)
        }
    }

    private class FakeRedis {
        val redis = mock(ReactiveStringRedisTemplate::class.java)
        val cachedKeys = mutableSetOf<String>()
        val ttls = mutableListOf<Duration>()
        var offline = false

        init {
            @Suppress("UNCHECKED_CAST")
            val values = mock(ReactiveValueOperations::class.java) as ReactiveValueOperations<String, String>
            doAnswer { values }.`when`(redis).opsForValue()
            doAnswer { call ->
                cacheAnswer { call.getArgument<String>(0) in cachedKeys }
            }.`when`(redis).hasKey(anyString())
            doAnswer { call ->
                cacheAnswer {
                    cachedKeys += call.getArgument<String>(0)
                    ttls += call.getArgument<Duration>(2)
                    true
                }
            }.`when`(values).set(anyString(), anyString(), any(Duration::class.java) ?: Duration.ZERO)
        }

        private fun cacheAnswer(action: () -> Boolean): Mono<Boolean> =
            if (offline) Mono.error(RedisConnectionFailureException("Redis unavailable"))
            else Mono.just(action())
    }
}
