package com.moa.amenmoa.api

import com.moa.amenmoa.api.domain.feed.PRAYER_FEED_PATH
import com.moa.amenmoa.api.domain.feed.RoomStreams
import org.springframework.data.redis.core.StringRedisTemplate
import com.moa.amenmoa.api.domain.notification.PrayerAnswerReminders
import com.moa.amenmoa.api.domain.records.PRAYER_RECORDS_PATH
import com.moa.amenmoa.api.domain.records.PrayerRecord
import com.moa.amenmoa.api.global.security.AuthProperties
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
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

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("local", "room-stream-test")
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

    @Test
    fun `milestones require selected followers and mutual calendars expose only daily summaries`() {
        val (ownerId, owner) = testAccount()
        val (selectedId, selected) = testAccount()
        val (_, unselected) = testAccount()
        val (outsiderId, outsider) = testAccount()
        val calendarPath = "/members/$ownerId/prayer-calendar"
        val today = LocalDate.now(ZoneOffset.UTC)
        val todayRecord = PrayerRecord(
            "goal-first", "Private prayer title", 60,
            today.atStartOfDay().toInstant(ZoneOffset.UTC).toString(),
            "Private prayer note", "개인 기도",
        )

        request("PUT", 200, selected, "/members/$ownerId/follow", path = PRAYER_FEED_PATH)
        request("PUT", 200, unselected, "/members/$ownerId/follow", path = PRAYER_FEED_PATH)
        request("GET", 404, selected, calendarPath, path = PRAYER_FEED_PATH)
        request("PUT", 200, owner, "/members/$selectedId/follow", path = PRAYER_FEED_PATH)
        request("GET", 200, selected, calendarPath, path = PRAYER_FEED_PATH)
        request("PUT", 204, owner, "/activity/goal-history",
            mapOf(today.minusDays(1).toString() to 1), PRAYER_FEED_PATH)
        request("PUT", 204, owner, "/activity/goal", mapOf("minutes" to 1, "offsetMinutes" to 0), PRAYER_FEED_PATH)
        request("POST", 204, owner, body = todayRecord)
        fun milestones(token: String) =
            json.readTree(request("GET", 200, token, "/notifications", path = PRAYER_FEED_PATH).body())
                .path("items").filter { it.path("kind").stringValue() == "PRAYER_GOAL" }
        assertTrue(milestones(selected).isEmpty())

        val sharing = mapOf(
            "recipients" to listOf(selectedId.toString(), outsiderId.toString()),
            "shareCalendar" to true,
            "goal" to mapOf("minutes" to 2, "offsetMinutes" to 0),
        )
        val saved = request("PUT", 200, owner, "/activity/sharing", sharing, PRAYER_FEED_PATH)
        assertEquals(1, json.readTree(saved.body()).path("recipients").size())

        val secondRecord = todayRecord.copy(id = "goal-second")
        request("POST", 204, owner, body = secondRecord)
        request("POST", 204, owner, body = secondRecord)
        request("POST", 204, owner, body = todayRecord.copy(
            id = "goal-yesterday",
            date = today.minusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC).toString(),
        ))
        val items = milestones(selected)
        assertEquals(1, items.size)
        assertEquals("PRAYER_GOAL", items[0].path("kind").stringValue())
        assertEquals(ownerId.toString(), items[0].path("targetId").stringValue())
        assertEquals("2", items[0].path("preview").stringValue())
        assertTrue(json.readTree(request("GET", 200, unselected, "/notifications", path = PRAYER_FEED_PATH).body()).path("items").isEmpty)
        assertTrue(json.readTree(request("GET", 200, outsider, "/notifications", path = PRAYER_FEED_PATH).body()).path("items").isEmpty)

        val calendarResponse = request("GET", 200, selected, calendarPath, path = PRAYER_FEED_PATH)
        val calendar = json.readTree(calendarResponse.body())
        assertEquals(2, calendar.path("currentStreak").intValue())
        assertEquals(2, calendar.path("longestStreak").intValue())
        assertEquals(today.minusDays(1).toString(), calendar.path("days")[0].stringValue())
        val daily = calendar.path("daily")
        assertEquals(120, daily.path(today.toString()).path("seconds").intValue())
        assertEquals(2, daily.path(today.toString()).path("goalMinutes").intValue())
        assertEquals(1, daily.path(today.minusDays(1).toString()).path("goalMinutes").intValue())
        assertTrue(!calendarResponse.body().contains("Private prayer"))
        request("GET", 404, outsider, calendarPath, path = PRAYER_FEED_PATH)
        request("PUT", 200, owner, "/activity/sharing",
            sharing + ("shareCalendar" to false), PRAYER_FEED_PATH)
        request("GET", 404, selected, calendarPath, path = PRAYER_FEED_PATH)
        request("PUT", 200, owner, "/activity/sharing", sharing, PRAYER_FEED_PATH)
        request("DELETE", 200, selected, "/members/$ownerId/follow", path = PRAYER_FEED_PATH)
        request("GET", 404, selected, calendarPath, path = PRAYER_FEED_PATH)
        request("PUT", 200, selected, "/members/$ownerId/follow", path = PRAYER_FEED_PATH)
        val settings = json.readTree(request("GET", 200, owner, "/activity/sharing", path = PRAYER_FEED_PATH).body())
        assertTrue(settings.path("recipients").isEmpty)
    }

    @Test
    fun `profile posts expose only follower posts to other users`() {
        val (ownerId, owner) = testAccount()
        val (_, follower) = testAccount()
        val (_, outsider) = testAccount()
        for (visibility in listOf("FOLLOWERS", "PRIVATE", "PUBLIC")) {
            request("POST", 201, owner, body = mapOf(
                "requestId" to UUID.randomUUID().toString(),
                "title" to visibility,
                "visibility" to visibility,
            ), path = PRAYER_FEED_PATH)
        }
        val path = "/members/$ownerId/topics"
        request("PUT", 200, follower, "/members/$ownerId/follow", path = PRAYER_FEED_PATH)
        fun items(token: String) = json.readTree(request("GET", 200, token, path, path = PRAYER_FEED_PATH).body()).path("items")
        assertEquals(3, items(owner).size())
        assertEquals(1, items(follower).size())
        assertEquals("FOLLOWERS", items(follower)[0].path("title").stringValue())
        assertTrue(items(outsider).isEmpty)
    }

    @Test
    fun `restricted prayer requires owner consent and a guest session counts once`() {
        val owner = accountToken()
        val topic = json.readTree(request("POST", 201, owner, body = mapOf(
            "requestId" to UUID.randomUUID().toString(),
            "title" to "함께 기도해요",
            "body" to "<script>alert(1)</script>",
            "visibility" to "PRIVATE",
        ), path = PRAYER_FEED_PATH).body())
        val id = topic.path("id").stringValue()
        val share = "$PRAYER_FEED_PATH/$id/external-share"
        request("PUT", 404, accountToken(), path = share)
        val token = json.readTree(request("PUT", 200, owner, path = share).body()).path("token").stringValue()
        val page = "/api/v1/pray/$token"
        val preview = request("GET", 200, path = page)
        assertFalse(preview.body().contains("alert(1)"))
        assertTrue(preview.headers().firstValue("X-Robots-Tag").orElse("").contains("noindex"))
        val content = json.readTree(request("POST", 200, path = "$page/content").body())
        assertEquals("<script>alert(1)</script>", content.path("body").stringValue())
        val guest = UUID.randomUUID().toString()
        val visitor = UUID.randomUUID().toString()
        repeat(2) {
            val start = request("POST", 200, body = mapOf("guest" to guest), path = "$page/start")
            val session = json.readTree(start.body()).path("session").stringValue()
            val body = mapOf("guest" to guest, "session" to session, "seconds" to 30, "visitor" to visitor)
            request("POST", 409, body = body, path = "$page/finish")
            jdbc.update("UPDATE guest_prayers SET started_at = UTC_TIMESTAMP() - INTERVAL 1 MINUTE WHERE guest = ?", guest)
            repeat(2) { request("POST", 200, body = body, path = "$page/finish") }
        }
        val newAccount = testAccount()
        repeat(2) {
            request("POST", 204, newAccount.second, body = mapOf("visitor" to visitor), path = "/api/v1/discovery/conversion")
        }
        assertEquals(1, jdbc.queryForObject(
            "SELECT COUNT(converted) FROM growth_guest WHERE visitor=UNHEX(SHA2(?,256))", Int::class.java, visitor,
        ))
        val stats = jdbc.queryForMap("SELECT COUNT(*) AS people, SUM(total_seconds) AS duration FROM guest_prayers WHERE guest = ?", guest)
        assertEquals(1, (stats["people"] as Number).toInt())
        assertEquals(60, (stats["duration"] as Number).toInt())
        request("DELETE", 200, owner, path = share)
        request("GET", 404, path = page)
        request("POST", 404, body = mapOf("guest" to guest), path = "$page/start")
    }

    @Test
    fun topicPhotosRequireOwnershipAndFollowTopicVisibility() {
        val (account, owner) = testAccount()
        val stranger = accountToken()
        val ids = List(2) { UUID.randomUUID().toString() }
        ids.forEach {
            jdbc.update("INSERT INTO topic_photos(photo_id,owner_id,ready) VALUES (?,?,TRUE)", it, account)
        }
        fun post(token: String, photos: List<String>, status: Int) =
            request("POST", status, token, path = PRAYER_FEED_PATH, body = mapOf(
                "requestId" to UUID.randomUUID().toString(), "title" to "Photos",
                "visibility" to "PRIVATE", "photoIds" to photos))
        post(stranger, ids, 400)
        post(owner, ids + ids, 400)
        val topic = json.readTree(post(owner, ids, 201).body())
        val path = "$PRAYER_FEED_PATH/${topic.path("id").stringValue()}"
        assertEquals(ids.first(), topic.path("photoIds").get(0).stringValue())
        post(owner, ids, 400)
        val url = "$path/photos/${ids.first()}?size=FULL"
        request("GET", 404, stranger, path = url)
        request("PUT", 200, owner, path = path, body = mapOf("title" to "Edit", "photoIds" to ids.reversed()))
        val edited = json.readTree(request("GET", 200, owner, path = path).body())
        assertEquals(ids.last(), edited.path("photoIds").get(0).stringValue())
        request("PUT", 200, owner, path = path, body = mapOf("title" to "Remove", "photoIds" to emptyList<String>()))
        request("GET", 404, owner, path = url)
        post(owner, ids, 400)
    }

    @Test
    fun publicTopicRequiresExplicitShareAndRotationInvalidatesOldLinks() {
        val owner = accountToken()
        val topic = json.readTree(request("POST", 201, owner, body = mapOf(
            "requestId" to UUID.randomUUID().toString(), "title" to "TestPrivateTitle",
            "body" to "TestPrivateBody", "visibility" to "PUBLIC",
        ), path = PRAYER_FEED_PATH).body())
        val id = topic.path("id").stringValue()
        assertTrue(topic.path("shareToken").isNull || topic.path("shareToken").isMissingNode)
        val share = "$PRAYER_FEED_PATH/$id/external-share"
        val legacy = "F".repeat(32)
        jdbc.update("UPDATE prayer_feed_topics SET share_token=? WHERE id=?", legacy, id)
        request("GET", 404, path = "/api/v1/pray/$legacy")
        fun issue() = json.readTree(request("PUT", 200, owner, path = share).body()).path("token").stringValue()
        val first = issue()
        val html = request("GET", 200, path = "/api/v1/pray/$first").body()
        assertFalse(html.contains("TestPrivateTitle") || html.contains("TestPrivateBody"))
        val second = issue()
        request("POST", 404, path = "/api/v1/pray/$first/content")
        jdbc.update("UPDATE prayer_feed_topics SET shared_until=UTC_TIMESTAMP(6) WHERE id=?", id)
        request("POST", 404, path = "/api/v1/pray/$second/content")
        val third = issue()
        request("DELETE", 200, owner, path = share)
        request("POST", 404, path = "/api/v1/pray/$third/content")
    }

    @Test
    fun growthRequiresANewAccountAndDeduplicatesVisits() {
        val old = testAccount()
        val visitor = UUID.randomUUID().toString()
        val url = URI.create("http://127.0.0.1:$port/api/v1/discovery/event")
        fun event(value: String) = client.send(HttpRequest.newBuilder(url)
            .header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString(value)).build(),
            HttpResponse.BodyHandlers.discarding()).statusCode()
        assertEquals(400, event("visit:invalid"))
        repeat(2) { assertEquals(204, event("visit:$visitor")) }
        fun conversions() = jdbc.queryForObject(
            "SELECT COUNT(converted) FROM growth_visits WHERE visitor=UNHEX(SHA2(?,256))", Int::class.java, visitor,
        )
        fun login(token: String) = request("POST", 204, token, body = mapOf("visitor" to visitor),
            path = "/api/v1/discovery/conversion")
        login(old.second)
        assertEquals(0, conversions())
        val fresh = accountToken()
        repeat(2) { login(fresh) }
        assertEquals(1, conversions())
        assertEquals(1, jdbc.queryForObject(
            "SELECT COUNT(*) FROM growth_visits WHERE visitor=UNHEX(SHA2(?,256))", Int::class.java, visitor,
        ))
    }

    @Test
    fun returnWindowCountsOnlyDaysOneThroughSeven() {
        val today = LocalDate.now(ZoneOffset.ofHours(9))
        val growth = com.moa.amenmoa.api.domain.growth.GrowthRepository(jdbc)
        fun summary() = growth.summary(today.minusDays(6))
        val before = summary()
        val signup = today.minusDays(8).atStartOfDay().minusHours(9)
        val id = testAccount().first
        jdbc.update("UPDATE accounts SET created_at=? WHERE id=?", signup, id)
        fun login(day: Long) {
            jdbc.update("INSERT INTO auth_login_history(account_id,outcome,occurred_at) VALUES (?,'SUCCESS',?)", id, signup.plusDays(day))
        }
        login(0)
        login(8)
        assertEquals(before.getValue("eligible")+1, summary()["eligible"])
        assertEquals(before["returned"], summary()["returned"])
        login(1)
        login(7)
        assertEquals(before.getValue("returned")+1, summary()["returned"])
    }

    @Autowired
    private lateinit var reminders: PrayerAnswerReminders

    @Test
    fun `mobile registration rotates, changes owners and rejects another users deletion`() {
        val (owner, jwt) = testAccount()
        val (other, otherJwt) = testAccount()
        val device = UUID.randomUUID().toString()
        val input = mapOf("platform" to "IOS", "deviceId" to device, "token" to "token:$device")
        fun send(method: String, user: String?, body: Map<String, String>, status: Int = 204) =
            request(method, status, user, "/notifications/device-token", body, PRAYER_FEED_PATH)
        fun ids() = jdbc.query("SELECT account_id FROM mobile_push_tokens WHERE device_id=?", { r, _ -> r.getLong(1) }, device)
        send("PUT", null, input, 401)
        send("PUT", jwt, input + ("platform" to "WEB"), 400)
        send("PUT", jwt, input)
        send("PUT", jwt, input)
        val rotated = input + ("token" to "rotated:$device")
        send("PUT", jwt, rotated)
        send("DELETE", jwt, input)
        assertEquals(listOf(owner), ids())
        send("PUT", otherJwt, rotated)
        send("DELETE", jwt, rotated)
        assertEquals(listOf(other), ids())
        send("DELETE", otherJwt, rotated)
        assertTrue(ids().isEmpty())
    }

    @Test
    fun `reflection is opt in and weekly per author with independent mobile delivery`() {
        val (owner, jwt) = testAccount()
        val device = UUID.randomUUID().toString()
        request("PUT", 204, jwt, "/notifications/device-token",
            mapOf("platform" to "ANDROID", "token" to device, "deviceId" to device), PRAYER_FEED_PATH)
        fun topic(days: Int): Long {
            val key = UUID.randomUUID().toString()
            jdbc.update("""INSERT INTO prayer_feed_topics(author_id,request_id,title,body,visibility,created_at)
                VALUES (?, ?, '평안', '기도', 'PRIVATE', UTC_TIMESTAMP(6)-INTERVAL ? DAY)""", owner, key, days)
            return jdbc.queryForObject("SELECT id FROM prayer_feed_topics WHERE author_id=? AND request_id=?",
                Long::class.java, owner, key)!!
        }
        fun remindersSent() = jdbc.query(
            "SELECT topic_id FROM prayer_notifications WHERE account_id=? AND kind='ANSWER_REMINDER' ORDER BY id",
            { r, _ -> r.getLong(1) }, owner)
        topic(13)
        val answered = topic(18)
        jdbc.update("INSERT INTO prayer_topic_answers(topic_id,request_id,body,created_at) VALUES (?,?,'감사',UTC_TIMESTAMP(6))",
            answered, UUID.randomUUID().toString())
        val first = topic(14)
        val next = topic(15)
        reminders.scheduled()
        assertTrue(remindersSent().isEmpty())
        reminders.runBatch()
        reminders.runBatch()
        assertEquals(listOf(first), remindersSent())
        assertEquals(1, jdbc.queryForObject("""SELECT COUNT(*) FROM mobile_push_deliveries d
            JOIN mobile_push_tokens t ON t.id=d.token_id WHERE t.account_id=?""", Int::class.java, owner))
        jdbc.update("UPDATE prayer_reminder_schedule SET last_sent_at=UTC_TIMESTAMP(6)-INTERVAL 7 DAY WHERE account_id=?", owner)
        reminders.runBatch()
        assertEquals(listOf(first, next), remindersSent())
        val response = request("GET", 200, jwt, "/notifications", path = PRAYER_FEED_PATH)
        assertTrue(response.body().contains("ANSWER_REMINDER"))
    }

    @Autowired
    private lateinit var streams: RoomStreams

    @Autowired
    private lateinit var redisClient: StringRedisTemplate

    @Test
    fun `room stream rechecks snapshots after membership and remote Redis changes and disconnects on end`() {
        val token = accountToken()
        val peer = accountToken()
        val body = mapOf("requestId" to UUID.randomUUID().toString(), "title" to "함께 기도")
        val id = json.readTree(request("POST", 201, token, "/rooms", body, PRAYER_FEED_PATH).body()).path("id").asLong()
        val path = "/rooms/$id"
        val presence = "$path/presence/${UUID.randomUUID()}"
        request("GET", 401, suffix = "$path/stream", path = PRAYER_FEED_PATH)
        val req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$PRAYER_FEED_PATH$path/stream"))
            .header("Authorization", "Bearer $token").header("Accept", "text/event-stream")
            .timeout(java.time.Duration.ofSeconds(10)).build()
        val response = client.send(req, HttpResponse.BodyHandlers.ofLines())
        assertEquals(200, response.statusCode())
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream"))
        response.body().use { lines ->
            val it = lines.iterator()
            fun next() = java.util.concurrent.CompletableFuture.supplyAsync {
                json.readTree(it.asSequence().first { line -> line.startsWith("data:") }.removePrefix("data:"))
            }.get(8, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(0, next().path("activeCount").asInt())
            request("PUT", 204, token, presence, path = PRAYER_FEED_PATH)
            assertEquals(1, next().path("activeCount").asInt())
            request("PUT", 204, peer, presence, path = PRAYER_FEED_PATH)
            assertEquals(2, next().path("activeCount").asInt())
            request("DELETE", 204, peer, presence, path = PRAYER_FEED_PATH)
            assertEquals(1, next().path("activeCount").asInt())
            // Simulate another replica: no local Spring event for this mutation.
            jdbc.update("UPDATE prayer_rooms SET host_left=TRUE WHERE id=?", id)
            redisClient.convertAndSend("amenmoa:live-room:v1", id.toString())
            assertTrue(next().path("hostLeft").asBoolean())
            request("DELETE", 204, token, presence, path = PRAYER_FEED_PATH)
            val end = next()
            assertTrue(end.path("ended").asBoolean())
            assertFalse(end.path("open").asBoolean())
            assertEquals(0, end.path("activeCount").asInt())
            assertFalse(java.util.concurrent.CompletableFuture.supplyAsync {
                it.asSequence().any { line -> line.startsWith("data:") }
            }.get(5, java.util.concurrent.TimeUnit.SECONDS))
        }
        assertEquals(0, streams.connections(id))
    }

    private fun accountToken(): String = testAccount().second

    private fun testAccount(): Pair<Long, String> {
        val subject = UUID.randomUUID().toString()
        jdbc.update(
            """
            INSERT INTO accounts (supabase_user_id, nickname, created_at) VALUES (?, '기도회원', UTC_TIMESTAMP(6))
            """.trimIndent(),
            subject,
        )
        val account = checkNotNull(jdbc.queryForObject("SELECT id FROM accounts WHERE supabase_user_id = ?", Long::class.java, subject))
        val now = Instant.now()
        val claims = JwtClaimsSet.builder()
            .issuer(auth.issuer).audience(listOf(auth.audience)).subject(account.toString())
            .claim("sid", UUID.randomUUID().toString())
            .issuedAt(now).expiresAt(now.plusSeconds(60)).build()
        val header = JwsHeader.with(MacAlgorithm.HS256).build()
        return account to jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).tokenValue
    }

    private fun request(
        method: String,
        expectedStatus: Int,
        token: String? = null,
        suffix: String = "",
        body: Any? = null,
        path: String = PRAYER_RECORDS_PATH,
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path$suffix"))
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

    class RoomRedis : org.testcontainers.containers.GenericContainer<RoomRedis>(DockerImageName.parse("redis:7.4-alpine"))

    companion object {
        @JvmField
        @Container
        @ServiceConnection(name = "redis")
        val redis = RoomRedis().withExposedPorts(6379)


        @JvmField
        @Container
        @ServiceConnection
        val mysql = MySQLContainer(DockerImageName.parse("mysql:8.4"))
    }
}
