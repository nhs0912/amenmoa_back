package com.moa.amenmoa.api.global.security

import java.net.URI
import java.net.http.HttpClient
import java.time.Duration
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.JwtAudienceValidator
import org.springframework.security.oauth2.jwt.JwtClaimNames
import org.springframework.security.oauth2.jwt.JwtClaimValidator
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.JwtValidators
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.web.client.RestOperations
import org.springframework.web.client.RestTemplate

@ConfigurationProperties("amenmoa.auth")
internal class SupabaseAuthProperties(supabaseUrl: String) {
    private val origin = URI(supabaseUrl.trim())

    init {
        require(
            origin.scheme == "https" && origin.host != null && origin.userInfo == null &&
                origin.path in setOf("", "/") && origin.query == null && origin.fragment == null,
        ) { "SUPABASE_URL must be an HTTPS project origin" }
    }

    val issuer: String = "${origin.toString().trimEnd('/')}/auth/v1"
}

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SupabaseAuthProperties::class)
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
internal class SupabaseAuthSecurityConfiguration {
    @Bean
    fun supabaseJwtDecoder(properties: SupabaseAuthProperties): JwtDecoder {
        val httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
        val requests = JdkClientHttpRequestFactory(httpClient).apply { setReadTimeout(Duration.ofSeconds(3)) }
        return createSupabaseJwtDecoder(properties.issuer, RestTemplate(requests))
    }
}

internal fun createSupabaseJwtDecoder(issuer: String, restOperations: RestOperations): JwtDecoder =
    NimbusJwtDecoder.withJwkSetUri("$issuer/.well-known/jwks.json")
        .jwsAlgorithm(SignatureAlgorithm.ES256)
        .jwsAlgorithm(SignatureAlgorithm.RS256)
        .restOperations(restOperations)
        .build()
        .apply {
            setJwtValidator(
                JwtValidators.createDefaultWithValidators(
                    JwtTimestampValidator().apply { setAllowEmptyExpiryClaim(false) },
                    JwtIssuerValidator(issuer),
                    JwtAudienceValidator("authenticated"),
                    JwtClaimValidator<Any>("role") { it == "authenticated" },
                    JwtClaimValidator<Any>("is_anonymous") { it == false },
                    JwtClaimValidator<Any>(JwtClaimNames.SUB, ::isUuid),
                    JwtClaimValidator<Any>("session_id", ::isUuid),
                ),
            )
        }

private val uuid = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}", RegexOption.IGNORE_CASE)

private fun isUuid(value: Any): Boolean = value is String && uuid.matches(value)
