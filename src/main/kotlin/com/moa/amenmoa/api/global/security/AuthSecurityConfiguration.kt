package com.moa.amenmoa.api.global.security

import com.moa.amenmoa.api.domain.feed.PRAYER_FEED_PATH
import com.moa.amenmoa.api.domain.records.PRAYER_RECORDS_PATH
import jakarta.servlet.DispatcherType
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.http.HttpMethod
import org.springframework.security.config.Customizer
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwtAudienceValidator
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtValidators
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource

internal const val AUTH_PATH = "/api/v1/auth"
internal const val SUPABASE_PASSWORD_LOGIN_PATH = "$AUTH_PATH/supabase/login"
internal const val EMAIL_AVAILABILITY_PATH = "$AUTH_PATH/email-availability"
internal const val NICKNAME_AVAILABILITY_PATH = "/api/v1/users/nickname-availability"
internal const val CURRENT_ACCOUNT_PATH = "/api/v1/me"
internal const val CURRENT_NICKNAME_PATH = "$CURRENT_ACCOUNT_PATH/nickname"
internal const val CONTACT_EMAIL_PATH = "$CURRENT_ACCOUNT_PATH/contact-email"
internal const val ACCOUNT_WITHDRAWAL_PATH = "$CURRENT_ACCOUNT_PATH/withdrawal"
internal const val SPRING_PASSWORD_PATH = "$CURRENT_ACCOUNT_PATH/spring-password"

internal enum class AuthMode { SUPABASE, SPRING }

@ConfigurationProperties("amenmoa.auth")
internal class AuthModeProperties(val mode: AuthMode = AuthMode.SUPABASE)

@ConfigurationProperties("amenmoa.auth")
class AuthProperties(val issuer: String, val audience: String, secret: String) {
    internal val signingKey: SecretKey

    init {
        val bytes = secret.toByteArray(Charsets.UTF_8)
        require(bytes.size >= 32) { "AUTH_JWT_SECRET must be at least 32 bytes" }
        signingKey = SecretKeySpec(bytes, "HmacSHA256")
    }
}

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AuthProperties::class)
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "spring")
class SpringAuthSecurityConfiguration {
    @Bean
    fun authJwtEncoder(properties: AuthProperties): JwtEncoder =
        NimbusJwtEncoder.withSecretKey(properties.signingKey).algorithm(MacAlgorithm.HS256).build()

    @Bean
    fun authJwtDecoder(properties: AuthProperties): JwtDecoder =
        NimbusJwtDecoder.withSecretKey(properties.signingKey).macAlgorithm(MacAlgorithm.HS256).build().apply {
            setJwtValidator(
                DelegatingOAuth2TokenValidator(
                    JwtValidators.createDefaultWithIssuer(properties.issuer),
                    JwtAudienceValidator(properties.audience),
                ),
            )
        }
}

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AuthModeProperties::class)
internal class AuthSecurityConfiguration {
    @Bean
    fun passwordEncoder(): PasswordEncoder = BCryptPasswordEncoder()

    @Bean
    @Profile("local")
    fun corsConfigurationSource(): CorsConfigurationSource =
        UrlBasedCorsConfigurationSource().apply {
            val feedCors = localAccountCors("GET").apply {
                allowedMethods = listOf("GET", "POST", "PUT", "DELETE")
            }
            registerCorsConfiguration(PRAYER_FEED_PATH, feedCors)
            registerCorsConfiguration("$PRAYER_FEED_PATH/**", feedCors)
            registerCorsConfiguration(PRAYER_RECORDS_PATH, localAccountCors("GET").apply {
                addAllowedMethod("POST")
            })
            registerCorsConfiguration("$PRAYER_RECORDS_PATH/import", localAccountCors("POST"))
            registerCorsConfiguration("$PRAYER_RECORDS_PATH/*", localAccountCors("DELETE"))
            registerCorsConfiguration("/api/v1/world-prayers", localAccountCors("GET"))
            registerCorsConfiguration(CURRENT_ACCOUNT_PATH, localAccountCors("GET"))
            registerCorsConfiguration(CURRENT_NICKNAME_PATH, localAccountCors("PUT"))
            registerCorsConfiguration("$CONTACT_EMAIL_PATH/request", localAccountCors("POST"))
            registerCorsConfiguration("$CONTACT_EMAIL_PATH/verify", localAccountCors("POST"))
            registerCorsConfiguration(ACCOUNT_WITHDRAWAL_PATH, localAccountCors("GET", "POST"))
            registerCorsConfiguration("$ACCOUNT_WITHDRAWAL_PATH/restore", localAccountCors("POST"))
            registerCorsConfiguration("$CURRENT_ACCOUNT_PATH/profile", localAccountCors("PUT"))
            registerCorsConfiguration("$CURRENT_ACCOUNT_PATH/theme", localAccountCors("PUT"))
            registerCorsConfiguration("$CURRENT_ACCOUNT_PATH/language", localAccountCors("PUT"))
            registerCorsConfiguration(NICKNAME_AVAILABILITY_PATH, localAccountCors("POST"))
            registerCorsConfiguration(SPRING_PASSWORD_PATH, localAccountCors("PUT"))
            registerCorsConfiguration(SUPABASE_PASSWORD_LOGIN_PATH, localAccountCors("POST"))
            listOf("login", "refresh", "logout").forEach { action ->
                registerCorsConfiguration("$AUTH_PATH/$action", localAccountCors("POST"))
            }
            registerCorsConfiguration(EMAIL_AVAILABILITY_PATH, CorsConfiguration().apply {
                allowedOrigins = listOf("http://localhost:3000", "http://127.0.0.1:3000")
                allowedMethods = listOf("POST")
                allowedHeaders = listOf("Content-Type")
            })
        }

    private fun localAccountCors(vararg method: String) = CorsConfiguration().apply {
        allowedOrigins = listOf("http://localhost:3000", "http://127.0.0.1:3000")
        allowedMethods = method.toList()
        allowedHeaders = listOf("Authorization", "Content-Type", "X-Installation")
    }

    @Bean
    fun apiSecurity(http: HttpSecurity, decoder: JwtDecoder, auth: AuthModeProperties): SecurityFilterChain =
        http
            // 쿠키를 사용하지 않는 API이므로 보호 경로는 Authorization 헤더의 Bearer 토큰으로 인증합니다.
            .csrf { it.disable() }
            .cors(Customizer.withDefaults())
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests { requests ->
                requests.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                requests.requestMatchers(HttpMethod.GET, "/api/v1/pray/*", "/api/v1/world-prayers", "/api/v1/invite/*").permitAll()
                requests.requestMatchers(HttpMethod.POST, "/api/v1/pray/*/content", "/api/v1/pray/*/start", "/api/v1/pray/*/finish").permitAll()
                requests.requestMatchers(HttpMethod.POST, "/api/v1/discovery/event").permitAll()
                requests.requestMatchers(HttpMethod.POST, EMAIL_AVAILABILITY_PATH).permitAll()
                if (auth.mode == AuthMode.SPRING) {
                    requests.requestMatchers(
                        HttpMethod.POST,
                        NICKNAME_AVAILABILITY_PATH,
                        "$AUTH_PATH/signup",
                        "$AUTH_PATH/login",
                        "$AUTH_PATH/refresh",
                    ).permitAll()
                } else {
                    requests.requestMatchers(HttpMethod.POST, SUPABASE_PASSWORD_LOGIN_PATH).permitAll()
                    requests.requestMatchers("$AUTH_PATH/**").denyAll()
                }
                requests.requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                    .requestMatchers("/api/v1/**").authenticated()
                    .anyRequest().denyAll()
            }
            .oauth2ResourceServer { server -> server.jwt { it.decoder(decoder) } }
            .build()
}
