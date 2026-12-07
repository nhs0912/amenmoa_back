package com.moa.amenmoa.api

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
import org.springframework.security.oauth2.jwt.JwtDecoder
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
        assertEquals(200, secondResponse.statusCode())
        val second = json.readTree(secondResponse.body())
        assertEquals(firstId, second.path("id").longValue())
        assertEquals("changed@example.test", second.path("email").stringValue())
        assertEquals("legacy-hash", jdbc.queryForObject("SELECT password_hash FROM accounts WHERE id = 100", String::class.java))
    }

    private fun request(method: String, path: String, token: String? = null): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1$path"))
            .method(method, HttpRequest.BodyPublishers.noBody())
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

        private fun accessToken(subject: UUID, email: String): String = SignedJWT(
            JWSHeader.Builder(JWSAlgorithm.ES256).keyID(key.keyID).type(JOSEObjectType.JWT).build(),
            JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience("authenticated")
                .subject(subject.toString())
                .issueTime(Date.from(Instant.now()))
                .expirationTime(Date.from(Instant.now().plusSeconds(600)))
                .claim("role", "authenticated")
                .claim("session_id", UUID.randomUUID().toString())
                .claim("is_anonymous", false)
                .claim("email", email)
                .claim("user_metadata", mapOf("nickname" to "기도하는모아"))
                .build(),
        ).apply { sign(ECDSASigner(key)) }.serialize()
    }
}
