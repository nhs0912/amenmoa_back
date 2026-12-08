package com.moa.amenmoa.api

import com.moa.amenmoa.api.domain.auth.service.SupabaseVerifiedEmail
import com.moa.amenmoa.api.global.security.createSupabaseJwtDecoder
import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.ECKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.mockito.Mockito
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestTemplate
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.utility.DockerImageName
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.Date
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Testcontainers(disabledWithoutDocker = true)
@Import(SupabaseAuthIntegrationTests.TestJwks::class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "amenmoa.auth.mode=supabase",
        "amenmoa.auth.supabase-url=https://auth.example.test",
        "amenmoa.auth.secret=",
    ],
)
class SupabaseAuthIntegrationTests {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var jdbc: JdbcTemplate

    @Autowired
    private lateinit var json: JsonMapper

    @Autowired
    private lateinit var passwords: PasswordEncoder

    @MockitoBean
    private lateinit var supabaseEmail: SupabaseVerifiedEmail

    private val client = HttpClient.newHttpClient()

    @Test
    fun `Supabase 사용자 ID로 회원을 만들고 같은 이메일의 기존 계정은 그대로 둔다`() {
        jdbc.update(
            """
            INSERT INTO accounts (id, email, nickname, nickname_key, password_hash, created_at)
            VALUES (100, 'same@example.test', '기존회원', '기존회원', 'legacy-hash', UTC_TIMESTAMP(6))
            """.trimIndent(),
        )
        val subject = UUID.randomUUID()
        val token = accessToken(subject, "same@example.test")
        assertEquals(401, request("GET", "/me").statusCode())
        assertEquals(403, request("POST", "/auth/login", token).statusCode())

        val firstResponse = request("GET", "/me", token)
        assertEquals(200, firstResponse.statusCode())
        val first = json.readTree(firstResponse.body())
        val firstId = first.path("id").longValue()
        assertNotEquals(100L, firstId)
        assertEquals("same@example.test", first.path("email").stringValue())
        assertEquals("기도하는모아", first.path("nickname").stringValue())
        assertEquals(
            firstId,
            jdbc.queryForObject(
                "SELECT id FROM accounts WHERE supabase_user_id = ?",
                Long::class.javaObjectType,
                subject.toString(),
            ),
        )

        val secondResponse = request("GET", "/me", accessToken(subject, "changed@example.test"))
        assertEquals(200, request("GET", "/me", accessToken(subject, "old@example.test", issuedSecondsAgo = 60)).statusCode())
        assertEquals(200, secondResponse.statusCode())
        val second = json.readTree(secondResponse.body())
        assertEquals(firstId, second.path("id").longValue())
        assertEquals("changed@example.test", second.path("email").stringValue())
        assertEquals(subject.toString(), second.path("supabaseUserId").stringValue())
        val profile = jdbc.queryForMap(
            "SELECT supabase_email, supabase_providers, email, password_hash FROM accounts WHERE id = ?",
            firstId,
        )
        assertEquals("changed@example.test", profile["supabase_email"] as String?)
        val providers = json.readTree(profile["supabase_providers"] as String)
        assertEquals(2, providers.size())
        assertEquals("email", providers.path(0).stringValue())
        assertEquals("google", providers.path(1).stringValue())
        assertNull(profile["email"])
        assertNull(profile["password_hash"])
        assertEquals("legacy-hash", jdbc.queryForObject("SELECT password_hash FROM accounts WHERE id = 100", String::class.java))
    }

    @Test
    fun `최근 인증과 확인된 이메일로 같은 행에 전환용 비밀번호를 등록한다`() {
        val subject = UUID.randomUUID()
        val verifiedEmail = "fallback@example.test"
        val token = accessToken(subject, "outdated@example.test")
        val initial = request("GET", "/me", token)
        assertEquals(200, initial.statusCode())
        val originalId = json.readTree(initial.body()).path("id").longValue()
        val password = "my-fallback-password"
        val path = "/me/spring-password"
        val body = json.writeValueAsString(mapOf("password" to password))
        assertEquals(401, request("PUT", path, body = body).statusCode())
        val stale = accessToken(subject, "outdated@example.test", authenticationSecondsAgo = 601)
        assertEquals(403, request("PUT", path, stale, body).statusCode())
        Mockito.verifyNoInteractions(supabaseEmail)

        Mockito.doAnswer { verifiedEmail }.`when`(supabaseEmail)
            .requireConfirmedEmail(Mockito.any(Jwt::class.java) ?: Jwt.withTokenValue("mock")
                .header("alg", "none").subject(subject.toString()).build())
        assertEquals(204, request("PUT", path, token, body).statusCode())
        val account = jdbc.queryForMap(
            "SELECT id, supabase_user_id, password_hash FROM accounts WHERE email = ?",
            verifiedEmail,
        )
        assertEquals(originalId, (account["id"] as Number).toLong())
        assertEquals(subject.toString(), account["supabase_user_id"])
        assertTrue(passwords.matches(password, account["password_hash"] as String))

        val otherToken = accessToken(UUID.randomUUID(), verifiedEmail)
        val conflict = request("PUT", path, otherToken, body)
        assertEquals(409, conflict.statusCode())
        assertEquals("EMAIL_TAKEN", json.readTree(conflict.body()).path("code").stringValue())
    }

    private fun request(
        method: String,
        path: String,
        token: String? = null,
        body: String? = null,
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1$path"))
        if (body != null) request.header("Content-Type", "application/json")
        request.method(method, body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody())
        if (token != null) request.header("Authorization", "Bearer $token")
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    @TestConfiguration(proxyBeanMethods = false)
    class TestJwks {
        @Bean
        @Primary
        fun testJwtDecoder(): JwtDecoder {
            val rest = RestTemplate()
            MockRestServiceServer.bindTo(rest).build()
                .expect(requestTo("$issuer/.well-known/jwks.json"))
                .andRespond(withSuccess(JWKSet(key.toPublicJWK()).toString(), MediaType.APPLICATION_JSON))
            return createSupabaseJwtDecoder(issuer, rest)
        }
    }

    companion object {
        @JvmField
        @Container
        @ServiceConnection
        val mysql = MySQLContainer(DockerImageName.parse("mysql:8.4"))

        private const val issuer = "https://auth.example.test/auth/v1"
        private val key = ECKeyGenerator(Curve.P_256).keyID("test-es256").generate()

        private fun accessToken(
            subject: UUID,
            email: String,
            issuedSecondsAgo: Long = 0,
            authenticationSecondsAgo: Long = 0,
        ): String = SignedJWT(
            JWSHeader.Builder(JWSAlgorithm.ES256).keyID(key.keyID).type(JOSEObjectType.JWT).build(),
            JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience("authenticated")
                .subject(subject.toString())
                .issueTime(Date.from(Instant.now().minusSeconds(issuedSecondsAgo)))
                .expirationTime(Date.from(Instant.now().plusSeconds(600)))
                .claim("role", "authenticated")
                .claim("session_id", UUID.randomUUID().toString())
                .claim("is_anonymous", false)
                .claim("email", email)
                .claim("amr", listOf(mapOf("method" to "oauth", "timestamp" to Instant.now().epochSecond - authenticationSecondsAgo)))
                .claim("app_metadata", mapOf("providers" to listOf("email", "google")))
                .claim("user_metadata", mapOf("nickname" to "기도하는모아"))
                .build(),
        ).apply { sign(ECDSASigner(key)) }.serialize()
    }
}
