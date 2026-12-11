package com.moa.amenmoa.api.domain.auth.service

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import com.moa.amenmoa.api.global.security.SupabaseAuthProperties
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpMethod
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
internal class SupabaseAccountAdmin(
    properties: SupabaseAuthProperties,
    @Value("\${amenmoa.auth.supabase-secret-key}") private val secretKey: String,
) {
    private val http = RestClient.builder()
        .baseUrl(properties.issuer)
        .requestFactory(
            JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build())
                .apply { setReadTimeout(Duration.ofSeconds(5)) },
        )
        .build()

    fun requireConfigured() {
        if (!secretKey.startsWith("sb_secret_")) unavailable()
    }

    fun deleteUser(userId: String) {
        requireConfigured()
        try {
            http.method(HttpMethod.DELETE)
                .uri("/admin/users/{id}", userId)
                .headers {
                    it.set("apikey", secretKey)
                    it.setBearerAuth(secretKey)
                }
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf("should_soft_delete" to false))
                .retrieve().toBodilessEntity()
        } catch (error: RestClientResponseException) {
            val code = error.responseHeaders?.getFirst("x-sb-error-code") ?: runCatching {
                error.getResponseBodyAs(JsonNode::class.java)?.path("error_code")?.stringValue()
            }.getOrNull()
            if (error.statusCode != HttpStatus.NOT_FOUND || code != "user_not_found") unavailable()
        } catch (_: RestClientException) {
            unavailable()
        }
    }

    private fun unavailable(): Nothing = throw AccountException(AccountFailure.ACCOUNT_WITHDRAWAL_UNAVAILABLE)
}
