package com.moa.amenmoa.api

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import com.moa.amenmoa.api.domain.auth.service.AccountWithdrawalBatch
import com.moa.amenmoa.api.domain.auth.service.SupabaseAccountAdmin
import com.moa.amenmoa.api.domain.auth.service.SupabaseAuthServer
import com.moa.amenmoa.api.domain.auth.service.SupabaseEmailAvailability
import com.moa.amenmoa.api.domain.auth.service.ContactEmailDelivery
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
import com.nimbusds.jwt.JWTParser
import com.nimbusds.jwt.SignedJWT
import org.junit.jupiter.api.BeforeEach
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

    @MockitoBean
    private lateinit var auth: SupabaseAuthServer

    @MockitoBean
    private lateinit var admin: SupabaseAccountAdmin

    @MockitoBean
    private lateinit var emailAvailability: SupabaseEmailAvailability

    @MockitoBean
    private lateinit var contactEmailDelivery: ContactEmailDelivery

    @Autowired
    private lateinit var withdrawalBatch: AccountWithdrawalBatch

    private val client = HttpClient.newHttpClient()

    @BeforeEach
    fun mockSupabaseUserLookup() {
        Mockito.doAnswer { invocation ->
            val subject = JWTParser.parse(invocation.getArgument<String>(0)).jwtClaimsSet.subject
            json.createObjectNode().put("id", subject)
        }.`when`(auth).user(Mockito.anyString())
    }

    @Test
    fun `private accounts only appear for exact username searches`() {
        val viewer = accessToken(UUID.randomUUID(), "privacy-viewer@example.test")
        val owner = accessToken(UUID.randomUUID(), "privacy-owner@example.test")
        assertEquals(200, request("PUT", "/me/nickname", viewer, """{"nickname":"PrivacyViewer"}""").statusCode())
        assertEquals(200, request("PUT", "/me/nickname", owner, """{"nickname":"QuietPrayer"}""").statusCode())
        val privacy = "/prayer-feed/members/me/privacy"
        assertEquals(200, request("PUT", privacy, owner, """{"privateProfile":true}""").statusCode())

        fun matches(query: String): List<String> {
            val result = request("GET", "/prayer-feed/members/search?query=$query", viewer)
            assertEquals(200, result.statusCode())
            val items = json.readTree(result.body())
            return (0 until items.size()).map { items.path(it).path("userName").stringValue() }
        }
        assertTrue(matches("QuietPrayer").isEmpty())
        assertTrue(matches("@Quiet").isEmpty())
        assertEquals(listOf("QuietPrayer"), matches("@quietprayer"))
        assertEquals(200, request("PUT", privacy, owner, """{"privateProfile":false}""").statusCode())
        assertEquals(listOf("QuietPrayer"), matches("Quiet"))
    }

    @Test
    fun `contact email rejects a registered address and leaves the saved address intact`() {
        val subject = UUID.randomUUID()
        val token = accessToken(subject, "", providers = listOf("kakao"))
        val path = "/me/contact-email"
        fun body(email: String) = json.writeValueAsString(mapOf("email" to email))

        Mockito.`when`(emailAvailability.isAvailable("contact@example.test")).thenReturn(true)
        assertEquals(204, request("POST", "$path/request", token, body("Contact@Example.test")).statusCode())
        val code = Mockito.mockingDetails(contactEmailDelivery).invocations.single().getArgument<String>(1)
        val unchanged = json.readTree(request("GET", "/me", token).body()).path("contactEmail")
        assertTrue(unchanged.isNull || unchanged.isMissingNode)
        val wrong = if (code == "00000000") "11111111" else "00000000"
        fun verify(value: String) = request("POST", "$path/verify", token,
            json.writeValueAsString(mapOf("email" to "contact@example.test", "code" to value)))
        assertEquals(400, verify(wrong).statusCode())
        assertEquals(204, verify(code).statusCode())
        assertEquals(400, verify(code).statusCode())

        Mockito.`when`(emailAvailability.isAvailable("existing@example.test")).thenReturn(false)
        val duplicate = request("POST", "$path/request", token, body("existing@example.test"))
        assertEquals(409, duplicate.statusCode())
        assertEquals("EMAIL_TAKEN", json.readTree(duplicate.body()).path("code").stringValue())
        assertEquals(
            "contact@example.test",
            json.readTree(request("GET", "/me", token).body()).path("contactEmail").stringValue(),
        )
    }

    @Test
    fun `preferred language is saved per account and rejects unsupported codes`() {
        val subject = UUID.randomUUID()
        val token = accessToken(subject, "lang@example.test", providers = listOf("google"))

        val initial = json.readTree(request("GET", "/me", token).body()).path("preferredLanguage")
        assertTrue(initial.isNull || initial.isMissingNode)

        val invalid = request("PUT", "/me/language", token, """{"language":"fr"}""")
        assertEquals(400, invalid.statusCode())

        val updated = request("PUT", "/me/language", token, """{"language":"JA"}""")
        assertEquals(200, updated.statusCode())
        assertEquals("ja", json.readTree(updated.body()).path("language").stringValue())

        val reloaded = json.readTree(request("GET", "/me", token).body()).path("preferredLanguage")
        assertEquals("ja", reloaded.stringValue())
        assertEquals(400, request("PUT", "/me/theme", token, """{"theme":"invalid"}""").statusCode())
        for (theme in listOf("dark", "light", "system")) {
            assertEquals(200, request("PUT", "/me/theme", token, """{"theme":"$theme"}""").statusCode())
            assertEquals(theme, json.readTree(request("GET", "/me", token).body()).path("preferredTheme").stringValue())
        }
    }

    @Test
    fun `expired contact proofs fail and only the replacement link works after resend`() {
        val subject = UUID.randomUUID()
        val owner = accessToken(subject, "", providers = listOf("kakao"))
        val email = "expired-contact@example.test"
        val path = "/me/contact-email"
        Mockito.`when`(emailAvailability.isAvailable(email)).thenReturn(true)
        fun send() = request("POST", "$path/request", owner, json.writeValueAsString(mapOf("email" to email)))
        fun verify(proof: Map<String, String>) = request("POST", "$path/verify", owner, json.writeValueAsString(proof))
        assertEquals(204, send().statusCode())
        val original = Mockito.mockingDetails(contactEmailDelivery).invocations.single()
        val code = original.getArgument<String>(1)
        val oldLink = mapOf("linkToken" to original.getArgument<String>(2))
        jdbc.update("UPDATE accounts SET contact_email_code_sent_at=UTC_TIMESTAMP(6)-INTERVAL 11 MINUTE WHERE supabase_user_id=?", subject.toString())
        assertEquals(400, verify(oldLink).statusCode())
        assertEquals(400, verify(mapOf("email" to email, "code" to code)).statusCode())
        assertEquals(204, send().statusCode())
        assertEquals(400, verify(oldLink).statusCode())
        val replacement = Mockito.mockingDetails(contactEmailDelivery).invocations.last().getArgument<String>(2)
        assertEquals(204, verify(mapOf("linkToken" to replacement)).statusCode())
        assertEquals(email, json.readTree(request("GET", "/me", owner).body()).path("contactEmail").stringValue())
    }

    @Test
    fun `contact link only verifies for its owner once`() {
        val owner = accessToken(UUID.randomUUID(), "", providers = listOf("kakao"))
        val other = accessToken(UUID.randomUUID(), "", providers = listOf("kakao"))
        val path = "/me/contact-email"
        val email = "link-contact@example.test"
        Mockito.`when`(emailAvailability.isAvailable(email)).thenReturn(true)
        assertEquals(204, request("POST", "$path/request", owner,
            json.writeValueAsString(mapOf("email" to email))).statusCode())
        val linkToken = Mockito.mockingDetails(contactEmailDelivery).invocations.single().getArgument<String>(2)
        fun verify(token: String) = request("POST", "$path/verify", token,
            json.writeValueAsString(mapOf("linkToken" to linkToken)))
        assertEquals(400, verify(other).statusCode())
        assertEquals(204, verify(owner).statusCode())
        assertEquals(400, verify(owner).statusCode())
        assertEquals(email, json.readTree(request("GET", "/me", owner).body()).path("contactEmail").stringValue())
    }

    @Test
    fun `withdrawal requires fresh login and is reversible only before expiry`() {
        val subject = UUID.randomUUID()
        val token = accessToken(subject, "restore@example.test")
        val id = json.readTree(request("GET", "/me", token).body()).path("id").longValue()
        assertEquals(204, request("POST", "/me/withdrawal", token).statusCode())
        val status = json.readTree(request("GET", "/me/withdrawal", token).body())
        assertTrue(status.path("pending").booleanValue())
        assertTrue(status.path("deadline").longValue() - status.path("now").longValue() in 604740000L..604800000L)
        assertEquals(410, request("POST", "/me/withdrawal/restore", token).statusCode())
        jdbc.update("UPDATE accounts SET withdrawal_requested_at=UTC_TIMESTAMP(6)-INTERVAL 6 DAY WHERE id=?", id)
        val fresh = accessToken(subject, "restore@example.test")
        assertEquals(204, request("POST", "/me/withdrawal/restore", fresh).statusCode())
        assertEquals(200, request("GET", "/me", fresh).statusCode())
        jdbc.update("UPDATE accounts SET withdrawal_requested_at=UTC_TIMESTAMP(6)-INTERVAL 7 DAY WHERE id=?", id)
        assertEquals(410, request("POST", "/me/withdrawal/restore", fresh).statusCode())
        jdbc.update("DELETE FROM accounts WHERE id=?", id)
    }

    @Test
    fun `withdrawal blocks access and purges only after seven days`() {
        val subject = UUID.randomUUID()
        val token = accessToken(subject, "withdrawal@example.test")
        val account = request("GET", "/me", token)
        val id = json.readTree(account.body()).path("id").longValue()
        val other = json.readTree(request("GET", "/me", accessToken(UUID.randomUUID(), "other-owner@example.test")).body()).path("id").longValue()
        jdbc.update("""INSERT INTO prayer_feed_topics(author_id,request_id,visibility,title,body,created_at)
            VALUES (?,UUID(),'PRIVATE','title','body',UTC_TIMESTAMP(6))""", other)
        val commentKey = UUID.randomUUID().toString()
        jdbc.update("""INSERT INTO prayer_topic_comments(topic_id,author_id,request_id,body)
            SELECT id,?,?,'private comment' FROM prayer_feed_topics WHERE author_id=?""", id, commentKey, other)
        val commentId = jdbc.queryForObject("SELECT id FROM prayer_topic_comments WHERE request_id=?", Long::class.javaObjectType, commentKey)
        jdbc.update("INSERT INTO auth_login_history (account_id, outcome) VALUES (?, 'SUCCESS')", id)
        val historyId = jdbc.queryForObject("SELECT id FROM auth_login_history WHERE account_id = ?", Long::class.javaObjectType, id)

        assertEquals(204, request("POST", "/me/withdrawal", token).statusCode())
        assertEquals(204, request("POST", "/me/withdrawal", token).statusCode())
        assertEquals(410, request("GET", "/me", token).statusCode())
        withdrawalBatch.purgeDueAccounts()
        Mockito.verify(admin, Mockito.never()).deleteUser(subject.toString())

        jdbc.update("UPDATE accounts SET withdrawal_requested_at = UTC_TIMESTAMP(6) - INTERVAL 7 DAY WHERE id = ?", id)
        withdrawalBatch.purgeDueAccounts()
        assertEquals("탈퇴한 회원입니다", jdbc.queryForObject(
            "SELECT body FROM prayer_topic_comments WHERE id=? AND author_id IS NULL", String::class.java, commentId))
        jdbc.update("DELETE FROM accounts WHERE id=?", other)
        Mockito.verify(admin).deleteUser(subject.toString())
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM accounts WHERE id = ?", Int::class.javaObjectType, id))
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM auth_login_history WHERE id = ?", Int::class.javaObjectType, historyId))

        Mockito.`when`(auth.user(token)).thenReturn(json.createObjectNode())
        assertEquals(401, request("GET", "/me", token).statusCode())
    }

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

    @Test
    fun `Supabase 이메일 로그인과 비밀번호 갱신이 기존 MySQL 계정에 연결된다`() {
        val subject = UUID.randomUUID()
        val email = "mirror@example.test"
        val oldPassword = "original-supabase-password"
        val newPassword = "updated-supabase-password"
        val me = request("GET", "/me", accessToken(subject, email))
        val originalId = json.readTree(me.body()).path("id").longValue()
        val loginPath = "/auth/supabase/login"

        Mockito.`when`(auth.passwordGrant(email, oldPassword))
            .thenReturn(grantResponse(subject, email, confirmed = false))
        assertEquals(403, request("POST", loginPath, body = loginBody(email, oldPassword)).statusCode())
        assertNull(jdbc.queryForObject("SELECT password_hash FROM accounts WHERE id = ?", String::class.java, originalId))

        Mockito.`when`(auth.passwordGrant(email, oldPassword)).thenReturn(grantResponse(subject, email))
        val original = request("POST", loginPath, body = loginBody(email, oldPassword))
        assertEquals(200, original.statusCode())
        assertEquals("no-store", original.headers().firstValue("Cache-Control").orElseThrow())
        assertEquals("ready", json.readTree(original.body()).path("spring_credential_status").stringValue())
        val originalHash = jdbc.queryForObject("SELECT password_hash FROM accounts WHERE id = ?", String::class.java, originalId)
        assertTrue(passwords.matches(oldPassword, originalHash))

        Mockito.`when`(auth.passwordGrant(email, oldPassword))
            .thenThrow(AccountException(AccountFailure.INVALID_CREDENTIALS))
        assertEquals(401, request("POST", loginPath, body = loginBody(email, oldPassword)).statusCode())
        Mockito.`when`(auth.passwordGrant(email, newPassword)).thenReturn(grantResponse(subject, email))
        assertEquals(200, request("POST", loginPath, body = loginBody(email, newPassword)).statusCode())
        val updatedHash = jdbc.queryForObject("SELECT password_hash FROM accounts WHERE id = ?", String::class.java, originalId)
        assertTrue(passwords.matches(newPassword, updatedHash))
        assertTrue(!passwords.matches(oldPassword, updatedHash))

        Mockito.`when`(auth.passwordGrant(email, newPassword)).thenReturn(grantResponse(subject, email, mfa = true))
        val withMfa = request("POST", loginPath, body = loginBody(email, newPassword))
        assertEquals(200, withMfa.statusCode())
        assertEquals("mfa_enabled", json.readTree(withMfa.body()).path("spring_credential_status").stringValue())
        assertNull(jdbc.queryForObject("SELECT password_hash FROM accounts WHERE id = ?", String::class.java, originalId))
    }

    @Test
    fun `다른 Spring 계정의 이메일이 겹쳐도 Supabase 로그인과 기존 해시를 보존한다`() {
        val subject = UUID.randomUUID()
        val email = "collision@example.test"
        val password = "valid-supabase-password"
        jdbc.update(
            "INSERT INTO accounts (email, nickname, nickname_key, password_hash, created_at) " +
                "VALUES (?, '별도회원', '별도회원', 'original-hash', UTC_TIMESTAMP(6))",
            email,
        )
        val previousEmail = "previous@example.test"
        Mockito.`when`(auth.passwordGrant(previousEmail, password)).thenReturn(grantResponse(subject, previousEmail))
        val initial = request("POST", "/auth/supabase/login", body = loginBody(previousEmail, password))
        assertEquals(200, initial.statusCode())
        assertEquals("ready", json.readTree(initial.body()).path("spring_credential_status").stringValue())

        Mockito.`when`(auth.passwordGrant(email, password)).thenReturn(grantResponse(subject, email))
        val response = request("POST", "/auth/supabase/login", body = loginBody(email, password))
        assertEquals(200, response.statusCode())
        assertEquals("email_conflict", json.readTree(response.body()).path("spring_credential_status").stringValue())
        assertEquals("original-hash", jdbc.queryForObject("SELECT password_hash FROM accounts WHERE email = ?", String::class.java, email))
        assertNull(jdbc.queryForObject("SELECT password_hash FROM accounts WHERE supabase_user_id = ?", String::class.java, subject.toString()))
    }

    @Test
    fun `Supabase 닉네임은 인증이 필요하며 같은 정규화 값은 한 회원만 저장할 수 있다`() {
        val firstSubject = UUID.randomUUID()
        val firstEmail = "nickname-first@example.test"
        val firstToken = accessToken(firstSubject, firstEmail, nickname = null)
        val secondToken = accessToken(UUID.randomUUID(), "nickname-second@example.test", nickname = null)
        val checkPath = "/users/nickname-availability"
        val savePath = "/me/nickname"
        val first = json.writeValueAsString(mapOf("nickname" to "  함께Moa  "))
        val same = json.writeValueAsString(mapOf("nickname" to "함께MOA"))

        assertEquals(401, request("POST", checkPath, body = first).statusCode())
        assertEquals(401, request("PUT", savePath, body = first).statusCode())
        assertEquals(400, request("PUT", savePath, firstToken, """{"nickname":"z"}""").statusCode())

        val before = request("GET", "/me", firstToken)
        assertEquals(false, json.readTree(before.body()).path("nicknameRegistered").asBoolean())
        val free = request("POST", checkPath, firstToken, first)
        assertEquals(200, free.statusCode())
        assertTrue(json.readTree(free.body()).path("available").asBoolean())

        val saved = request("PUT", savePath, firstToken, first)
        assertEquals(200, saved.statusCode())
        val profile = json.readTree(saved.body())
        assertEquals("함께Moa", profile.path("nickname").stringValue())
        assertTrue(profile.path("nicknameRegistered").asBoolean())
        assertEquals("함께moa", jdbc.queryForObject(
            "SELECT nickname_key FROM accounts WHERE supabase_user_id = ?", String::class.java, firstSubject.toString(),
        ))

        val mine = request("POST", checkPath, firstToken, same)
        assertTrue(json.readTree(mine.body()).path("available").asBoolean())
        val taken = request("POST", checkPath, secondToken, same)
        assertEquals(false, json.readTree(taken.body()).path("available").asBoolean())
        val rejected = request("PUT", savePath, secondToken, same)
        assertEquals(409, rejected.statusCode())
        assertEquals("NICKNAME_TAKEN", json.readTree(rejected.body()).path("code").stringValue())

        val refreshedJwt = accessToken(firstSubject, firstEmail, nickname = "기존메타데이터")
        val refreshed = json.readTree(request("GET", "/me", refreshedJwt).body())
        assertEquals("함께Moa", refreshed.path("nickname").stringValue())
        assertEquals(profile.path("id"), refreshed.path("id"))
    }

    @Test
    fun `기존 Supabase 닉네임은 사용 가능하면 기존 회원에게 연결한다`() {
        val email = "legacy-name@example.test"
        val subject = UUID.randomUUID()
        val response = request("GET", "/me", accessToken(subject, email, nickname = "기존이름"))
        assertEquals(200, response.statusCode())
        val profile = json.readTree(response.body())
        assertEquals("기존이름", profile.path("nickname").stringValue())
        assertTrue(profile.path("nicknameRegistered").asBoolean())
        assertEquals("기존이름", jdbc.queryForObject(
            "SELECT nickname_key FROM accounts WHERE supabase_user_id = ?", String::class.java, subject.toString(),
        ))
    }

    private fun grantResponse(subject: UUID, email: String, confirmed: Boolean = true, mfa: Boolean = false) =
        json.readTree(json.writeValueAsString(
            mapOf<String, Any?>(
                "access_token" to accessToken(subject, email),
                "refresh_token" to "synthetic-refresh-token",
                "token_type" to "bearer",
                "expires_in" to 600,
                "user" to mapOf<String, Any?>(
                    "id" to subject.toString(),
                    "email" to email,
                    "email_confirmed_at" to Instant.now().toString().takeIf { confirmed },
                    "factors" to if (mfa) listOf(mapOf("status" to "verified")) else emptyList(),
                ),
            ),
        ))

    private fun loginBody(email: String, password: String) =
        json.writeValueAsString(mapOf("email" to email, "password" to password))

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
            nickname: String? = "기도하는모아",
            providers: List<String> = listOf("email", "google"),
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
                .claim("app_metadata", mapOf("providers" to providers))
                .claim("user_metadata", nickname?.let { mapOf("nickname" to it) } ?: emptyMap<String, String>())
                .build(),
        ).apply { sign(ECDSASigner(key)) }.serialize()
    }
}
