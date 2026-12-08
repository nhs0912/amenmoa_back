package com.moa.amenmoa.api.domain.auth.service

import com.moa.amenmoa.api.domain.auth.dto.request.LoginRequest
import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import com.moa.amenmoa.api.global.security.SupabaseAuthProperties
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import tools.jackson.databind.JsonNode
import java.net.http.HttpClient
import java.time.Duration

@Component
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
internal class SupabaseAuthServer(
    properties: SupabaseAuthProperties,
    @Value("\${amenmoa.auth.supabase-publishable-key:\${SUPABASE_PUBLISHABLE_KEY:}}")
    private val publishableKey: String,
) {
    private val http = RestClient.builder()
        .baseUrl(properties.issuer)
        .requestFactory(
            JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build())
                .apply { setReadTimeout(Duration.ofSeconds(4)) },
        )
        .build()

    fun user(token: String): JsonNode {
        if (!publishableKey.startsWith("sb_publishable_")) {
            throw AccountException(AccountFailure.SPRING_PASSWORD_UNAVAILABLE)
        }
        return try {
            http.get().uri("/user")
                .headers {
                    it.set("apikey", publishableKey)
                    it.setBearerAuth(token)
                }
                .retrieve().body(JsonNode::class.java)
        } catch (error: RestClientResponseException) {
            val failure = if (error.statusCode in setOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)) {
                AccountFailure.SUPABASE_REAUTHENTICATION_REQUIRED
            } else {
                AccountFailure.SPRING_PASSWORD_UNAVAILABLE
            }
            throw AccountException(failure)
        } catch (_: RestClientException) {
            throw AccountException(AccountFailure.SPRING_PASSWORD_UNAVAILABLE)
        } ?: throw AccountException(AccountFailure.SPRING_PASSWORD_UNAVAILABLE)
    }

    fun passwordGrant(email: String, password: String): JsonNode {
        if (!publishableKey.startsWith("sb_publishable_")) {
            throw AccountException(AccountFailure.SUPABASE_LOGIN_UNAVAILABLE)
        }
        return try {
            http.post().uri("/token?grant_type=password")
                .header("apikey", publishableKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(LoginRequest(email, password))
                .retrieve().body(JsonNode::class.java)
        } catch (error: RestClientResponseException) {
            val code = error.responseHeaders?.getFirst("x-sb-error-code") ?: runCatching {
                val body = error.getResponseBodyAs(JsonNode::class.java)
                body?.path("error_code")?.stringValue() ?: body?.path("code")?.stringValue()
            }.getOrNull()
            val failure = when {
                error.statusCode == HttpStatus.TOO_MANY_REQUESTS -> AccountFailure.LOGIN_RATE_LIMITED
                code == "email_not_confirmed" -> AccountFailure.EMAIL_NOT_CONFIRMED
                code == "invalid_credentials" -> AccountFailure.INVALID_CREDENTIALS
                else -> AccountFailure.SUPABASE_LOGIN_UNAVAILABLE
            }
            throw AccountException(failure)
        } catch (_: RestClientException) {
            throw AccountException(AccountFailure.SUPABASE_LOGIN_UNAVAILABLE)
        } ?: throw AccountException(AccountFailure.SUPABASE_LOGIN_UNAVAILABLE)
    }
}
