package com.moa.amenmoa.api

import com.moa.amenmoa.api.domain.records.PRAYER_RECORDS_PATH
import com.moa.amenmoa.api.domain.records.PrayerRecord
import com.moa.amenmoa.api.global.security.AuthProperties
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.test.context.ActiveProfiles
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
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("local")
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "amenmoa.auth.mode=spring",
        "amenmoa.auth.secret=integration-test-secret-32-bytes-or-longer",
    ],
)
class PrayerRecordsIntegrationTests {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var jwtEncoder: JwtEncoder

    @Autowired
    private lateinit var auth: AuthProperties

    @Autowired
    private lateinit var json: JsonMapper

    @Autowired
    private lateinit var jdbc: JdbcTemplate

    private val client = HttpClient.newHttpClient()

    @Test
    fun `records are private and legacy imports cannot restore deleted entries`() {
        val owner = accountToken()
        val other = accountToken()
        val record = PrayerRecord("1796790467123456", "오늘의 기도", 0, "2026-12-09T09:12:00.123456Z", "감사 🙏", "개인 기도")
        val next = record.copy(id = "1796790467987654", title = "감사의 기록", seconds = 90, date = "2026-12-10T01:00:00Z")
        val deletedBeforeImport = record.copy(id = "1796790467788990")

        request("GET", 401)
        request("POST", 204, owner, body = record)
        request("POST", 204, owner, "/import", listOf(record.copy(title = "오래된 기록"), next))
        request("POST", 400, owner, "/import", listOf(deletedBeforeImport, next.copy(seconds = -1)))

        val response = request("GET", 200, owner)
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow())
        val records = json.readTree(response.body())
        assertEquals(2, records.size())
        assertEquals(next.id, records[0].path("id").stringValue())
        assertEquals(record.title, records[1].path("title").stringValue())
        assertEquals(0, records[1].path("seconds").intValue())
        assertEquals(record.date, records[1].path("date").stringValue())
        assertEquals(record.note, records[1].path("note").stringValue())
        assertEquals(record.kind, records[1].path("kind").stringValue())
        assertTrue(json.readTree(request("GET", 200, other).body()).isEmpty)

        request("DELETE", 204, other, "/${record.id}")
        assertEquals(2, json.readTree(request("GET", 200, owner).body()).size())
        request("DELETE", 204, owner, "/${record.id}")
        request("DELETE", 204, owner, "/${record.id}")
        request("DELETE", 204, owner, "/${deletedBeforeImport.id}")
        request("POST", 204, owner, "/import", listOf(record, deletedBeforeImport))
        val remaining = json.readTree(request("GET", 200, owner).body())
        assertEquals(1, remaining.size())
        assertEquals(next.id, remaining[0].path("id").stringValue())
        assertEquals(
            3,
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM prayer_records WHERE deleted_at IS NOT NULL AND title IS NULL AND note IS NULL",
                Int::class.java,
            ),
        )
    }

    private fun accountToken(): String {
        val subject = UUID.randomUUID().toString()
        jdbc.update(
            """
            INSERT INTO accounts (supabase_user_id, nickname, created_at) VALUES (?, '기도회원', UTC_TIMESTAMP(6))
            """.trimIndent(),
            subject,
        )
        val account = jdbc.queryForObject("SELECT id FROM accounts WHERE supabase_user_id = ?", Long::class.java, subject)
        val now = Instant.now()
        val claims = JwtClaimsSet.builder()
            .issuer(auth.issuer).audience(listOf(auth.audience)).subject(account.toString())
            .issuedAt(now).expiresAt(now.plusSeconds(60)).build()
        val header = JwsHeader.with(MacAlgorithm.HS256).build()
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).tokenValue
    }

    private fun request(
        method: String,
        expectedStatus: Int,
        token: String? = null,
        suffix: String = "",
        body: Any? = null,
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$PRAYER_RECORDS_PATH$suffix"))
        if (token != null) builder.header("Authorization", "Bearer $token")
        val publisher = if (body == null) {
            HttpRequest.BodyPublishers.noBody()
        } else {
            builder.header("Content-Type", "application/json")
            HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))
        }
        val response = client.send(builder.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString())
        assertEquals(expectedStatus, response.statusCode(), "$method $suffix: ${response.body()}")
        return response
    }

    companion object {
        @JvmField
        @Container
        @ServiceConnection
        val mysql = MySQLContainer(DockerImageName.parse("mysql:8.4"))
    }
}
