package com.moa.amenmoa.api.domain.auth.service

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import com.moa.amenmoa.api.global.security.SupabaseAuthProperties
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Service
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import tools.jackson.databind.JsonNode
import java.net.http.HttpClient
import java.time.Duration
import java.time.Instant

@Service
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
internal class SupabaseVerifiedEmail(
    properties: SupabaseAuthProperties,
    @Value("\${amenmoa.auth.supabase-publishable-key:\${SUPABASE_PUBLISHABLE_KEY:}}")
    private val publishableKey: String,
) {
    private val userUrl = "${properties.issuer}/user"
    private val http = RestClient.builder()
        .requestFactory(JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build())
            .apply { setReadTimeout(Duration.ofSeconds(3)) })
        .build()

    fun requireConfirmedEmail(jwt: Jwt): String {
        if (!publishableKey.startsWith("sb_publishable_")) {
            throw AccountException(AccountFailure.SPRING_PASSWORD_UNAVAILABLE)
        }

        val user = try {
            http.get().uri(userUrl)
                .headers {
                    it.set("apikey", publishableKey)
                    it.setBearerAuth(jwt.tokenValue)
                }
                .retrieve().body(JsonNode::class.java)
        } catch (error: RestClientResponseException) {
            if (error.statusCode == HttpStatus.UNAUTHORIZED || error.statusCode == HttpStatus.FORBIDDEN) {
                throw AccountException(AccountFailure.SUPABASE_REAUTHENTICATION_REQUIRED)
            }
            throw AccountException(AccountFailure.SPRING_PASSWORD_UNAVAILABLE)
        } catch (_: RestClientException) {
            throw AccountException(AccountFailure.SPRING_PASSWORD_UNAVAILABLE)
        }

        val email = user?.path("email")?.stringValue()
        val confirmedAt = user?.path("email_confirmed_at")?.stringValue()
        if (user?.path("id")?.stringValue() != jwt.subject || email.isNullOrBlank() ||
            confirmedAt.isNullOrBlank() || runCatching { Instant.parse(confirmedAt) }.isFailure
        ) {
            throw AccountException(AccountFailure.SUPABASE_VERIFIED_EMAIL_REQUIRED)
        }
        return email
    }
}
