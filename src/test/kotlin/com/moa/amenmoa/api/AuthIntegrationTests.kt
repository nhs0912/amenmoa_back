package com.moa.amenmoa.api

import com.moa.amenmoa.api.domain.notification.NotificationWebPush
import com.moa.amenmoa.api.domain.notification.PrayerMentions
import com.moa.amenmoa.api.domain.notification.PrayerNotifications
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.HexFormat
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ActiveProfiles
import org.testcontainers.containers.GenericContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.utility.DockerImageName
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("local")
@SpringBootTest(
	webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
	properties = [
		"amenmoa.auth.mode=spring",
		"amenmoa.auth.secret=integration-test-secret-32-bytes-or-longer",
	],
)
class AuthIntegrationTests {

	@LocalServerPort
	private var port: Int = 0

	@Autowired
	private lateinit var json: JsonMapper

	@Autowired
	private lateinit var jdbc: JdbcTemplate

	@Autowired
	private lateinit var passwords: PasswordEncoder

	@Autowired
	private lateinit var notifications: PrayerNotifications

	@Autowired
	private lateinit var webPush: NotificationWebPush

	@Autowired
	private lateinit var mentions: PrayerMentions

	private val client = HttpClient.newHttpClient()

	@Test
	fun `Spring 로그인은 연결된 Supabase 회원의 기존 MySQL ID와 UUID를 반환한다`() {
		val subject = UUID.randomUUID().toString()
		val email = "linked@example.com"
		val password = "fallback-password"
		jdbc.update(
			"INSERT INTO accounts (email, nickname, password_hash, supabase_user_id, created_at) " +
				"VALUES (?, '연결회원', ?, ?, UTC_TIMESTAMP(6))",
			email, passwords.encode(password), subject,
		)
		val accountId = jdbc.queryForObject("SELECT id FROM accounts WHERE email = ?", Long::class.java, email)
		val login = request("POST", "/auth/login", 200, mapOf("email" to email, "password" to password)).json()
		val profile = request("GET", "/me", 200, token = login.path("accessToken").stringValue()).json()
		assertEquals(accountId, profile.path("id").longValue())
		assertEquals(subject, profile.path("supabaseUserId").stringValue())
	}

	@Test
	fun `가입에서 로그아웃까지 MySQL과 Redis를 거쳐 처리한다`() {
		val email = "sam@example.com"
		val nickname = "기도하는모아"
		val password = "sample-password-2026"
		val signup = mapOf("email" to email, "nickname" to nickname, "password" to password)

		assertTrue(isAvailable("email", email))
		assertTrue(isAvailable("nickname", nickname))

		val created = request("POST", "/auth/signup", 201, signup).json()
		assertEquals(email, created.path("email").stringValue())
		assertEquals(nickname, created.path("nickname").stringValue())
		assertFalse(created.has("password"))
		assertFalse(created.has("passwordHash"))
		val storedHash = jdbc.queryForObject(
			"SELECT password_hash FROM accounts WHERE email = ?",
			String::class.java,
			email,
		)
		assertTrue(!storedHash.isNullOrBlank() && storedHash != password)
		assertFalse(isAvailable("email", email))
		assertFalse(isAvailable("nickname", nickname))
		val duplicateEmail = request("POST", "/auth/signup", 409, signup + ("nickname" to "다른닉네임")).json()
		assertEquals("EMAIL_TAKEN", duplicateEmail.path("code").stringValue())
		val duplicateNickname = request("POST", "/auth/signup", 409, signup + ("email" to "other@example.com")).json()
		assertEquals("NICKNAME_TAKEN", duplicateNickname.path("code").stringValue())

		request("GET", "/me", 401)
		val missingPassword = request("POST", "/auth/login", 400, mapOf("email" to email)).json()
		assertEquals("INVALID_REQUEST", missingPassword.path("code").stringValue())
		val wrongPassword = request("POST", "/auth/login", 401, mapOf("email" to email, "password" to "wrong-password-2026")).json()
		assertEquals("INVALID_CREDENTIALS", wrongPassword.path("code").stringValue())
		val unknownAccount = request("POST", "/auth/login", 401, mapOf("email" to "missing@example.com", "password" to password)).json()
		assertEquals("INVALID_CREDENTIALS", unknownAccount.path("code").stringValue())
		val loginResponse = request("POST", "/auth/login", 200, mapOf("email" to email, "password" to password))
		assertEquals("no-store", loginResponse.headers().firstValue("Cache-Control").orElseThrow())
		val login = loginResponse.json()
		assertEquals("Bearer", login.path("tokenType").stringValue())
		assertEquals(900L, login.path("expiresIn").longValue())
		val accessToken = login.path("accessToken").stringValue()
		val refreshToken = login.path("refreshToken").stringValue()
		assertTrue(accessToken.isNotBlank())
		assertTrue(refreshToken.isNotBlank())
		assertEquals(created.path("id"), request("GET", "/me", 200, token = accessToken).json().path("id"))
		request("GET", "/me", 401, token = refreshToken)

		val refreshResponse = request("POST", "/auth/refresh", 200, mapOf("refreshToken" to refreshToken))
		assertEquals("no-store", refreshResponse.headers().firstValue("Cache-Control").orElseThrow())
		val refreshed = refreshResponse.json()
		val nextAccessToken = refreshed.path("accessToken").stringValue()
		val nextRefreshToken = refreshed.path("refreshToken").stringValue()
		assertNotEquals(refreshToken, nextRefreshToken)
		request("GET", "/me", 200, token = nextAccessToken)
		val reusedToken = request("POST", "/auth/refresh", 401, mapOf("refreshToken" to refreshToken)).json()
		assertEquals("INVALID_REFRESH_TOKEN", reusedToken.path("code").stringValue())
		request("POST", "/auth/logout", 204, token = nextAccessToken)
		request("POST", "/auth/refresh", 401, mapOf("refreshToken" to nextRefreshToken))

		val accountId = created.path("id").longValue()
		val history = jdbc.query(
			"SELECT account_id, outcome, occurred_at FROM auth_login_history WHERE account_id = ? OR account_id IS NULL ORDER BY id",
			{ statement -> statement.setLong(1, accountId) },
		) { row, _ ->
			assertNotNull(row.getTimestamp("occurred_at"))
			row.getObject("account_id", Long::class.javaObjectType) to row.getString("outcome")
		}
		assertEquals(listOf(accountId to "FAILURE", null to "FAILURE", accountId to "SUCCESS"), history)
	}

	@Test
	fun memberStatusControlsVisibilityAndSessionsWithoutDeletingPosts() {
		fun user(nickname: String): Pair<String, String> {
			val credentials = mapOf("email" to "${UUID.randomUUID()}@example.com", "password" to "status-test-password")
			val id = request("POST", "/auth/signup", 201, credentials + ("nickname" to nickname)).json().path("id").longValue()
			val token = request("POST", "/auth/login", 200, credentials).json().path("accessToken").stringValue()
			return token to id.toString()
		}
		val (admin, adminId) = user("상태관리자")
		val (author, authorId) = user("상태작성자")
		val (reader, _) = user("상태독자")
		jdbc.update("UPDATE accounts SET role='ADMIN' WHERE id=?", adminId.toLong())
		val feed = "/prayer-feed"
		val topic = request("POST", feed, 201, mapOf("title" to "상태 테스트", "visibility" to "PUBLIC",
			"requestId" to UUID.randomUUID().toString()), author).json().path("id").stringValue()
		fun change(previous: String, status: String, expected: Int, token: String = admin, target: String = authorId) {
			request("POST", "/admin/users/$target/status", expected, mapOf("previous" to previous, "status" to status), token)
		}
		change("ACTIVE", "INACTIVE", 403, reader)
		change("ACTIVE", "INACTIVE", 409, target = adminId)
		change("ACTIVE", "INACTIVE", 204)
		change("ACTIVE", "LOCKED", 409)
		request("GET", "$feed/members/$authorId", 404, token = reader)
		request("GET", "$feed/$topic", 404, token = reader)
		request("PUT", "$feed/$topic/reaction", 404, mapOf("type" to "HEART"), reader)
		request("GET", feed, 401, token = author)
		change("INACTIVE", "LOCKED", 204)
		request("GET", "$feed/$topic", 200, token = reader)
		request("GET", feed, 401, token = author)
		change("LOCKED", "ACTIVE", 204)
		request("GET", "$feed/members/$authorId", 200, token = reader)
		request("GET", feed, 401, token = author)
	}

	@Test
	fun `기도 피드는 팔로우와 모임 가입 범위 안에서만 글을 보여준다`() {
		fun user(nickname: String): String {
			val credentials = mapOf("email" to "${UUID.randomUUID()}@example.com", "password" to "feed-test-password")
			request("POST", "/auth/signup", 201, credentials + ("nickname" to nickname))
			return request("POST", "/auth/login", 200, credentials).json().path("accessToken").stringValue()
		}
		val author = user("피드작성자")
		val follower = user("피드친구")
		val outsider = user("피드방문자")
		val path = "/prayer-feed"
		fun titles(token: String, query: String = ""): List<String> {
			val items = request("GET", path + query, 200, token = token).json().path("items")
			return (0 until items.size()).mapNotNull { index ->
				val item = items[index]
				item.path("title").stringValue().takeUnless { item.path("visibility").stringValue() == "PUBLIC" }
			}
		}

		request("GET", path, 401)
		val createGroup = mapOf("name" to "함께 기도", "requestId" to UUID.randomUUID().toString())
		val group = request("POST", "$path/groups", 201, createGroup, author).json()
		val groupId = group.path("id").stringValue()
		val invite = group.path("inviteCode").stringValue()
		assertTrue(invite.matches(Regex("[0-9A-V]{4}-[0-9A-V]{4}")))
		val retriedGroup = request("POST", "$path/groups", 201, createGroup, author).json()
		assertEquals(groupId, retriedGroup.path("id").stringValue())
		request("POST", "$path/following", 204, mapOf("nickname" to "피드작성자"), follower)
		request("POST", "$path/groups/join", 204, mapOf("inviteCode" to invite), follower)
		assertEquals(0, request("GET", "$path/groups", 200, token = follower).json().size())
		val pending = request("GET", "$path/group-requests?received=true", 200, token = author).json()[0]
		request("PUT", "$path/groups/$groupId/requests/${pending.path("id").stringValue()}", 204, mapOf("approve" to true), author)
		val memberGroups = request("GET", "$path/groups", 200, token = follower).json()
		assertTrue(memberGroups[0].path("inviteCode").isNull)

		val privatePost = mapOf("title" to "나의 기도", "visibility" to "PRIVATE", "requestId" to UUID.randomUUID().toString())
		val first = request("POST", path, 201, privatePost, author).json()
		val retry = request("POST", path, 201, privatePost, author).json()
		assertEquals(first.path("id").stringValue(), retry.path("id").stringValue())
		request("POST", path, 201, mapOf(
			"title" to "친구에게 공유", "visibility" to "FOLLOWERS", "requestId" to UUID.randomUUID().toString(),
		), author)
		val groupPost = mapOf(
			"title" to "모임에 공유", "visibility" to "GROUP", "groupId" to groupId, "requestId" to UUID.randomUUID().toString(),
		)
		val last = request("POST", path, 201, groupPost, author).json()
		request("POST", path, 403, groupPost, outsider)

		assertEquals(listOf("모임에 공유", "친구에게 공유", "나의 기도"), titles(author))
		assertEquals(listOf("모임에 공유", "친구에게 공유"), titles(follower))
		assertEquals(listOf("친구에게 공유"), titles(follower, "?source=FOLLOWING"))
		assertEquals(listOf("모임에 공유"), titles(follower, "?source=GROUPS"))
		val groupFeed = "$path/groups/$groupId/topics"
		val groupItems = request("GET", groupFeed, 200, token = follower).json().path("items")
		assertEquals(1, groupItems.size())
		assertEquals("모임에 공유", groupItems[0].path("title").stringValue())
		assertEquals(listOf("친구에게 공유", "나의 기도"), titles(author, "?before=${last.path("id").stringValue()}"))
		assertTrue(titles(outsider).isEmpty())
		val membersPath = "$path/groups/$groupId/members"
		request("GET", membersPath, 404, token = outsider)
		val members = request("GET", membersPath, 200, token = author).json()
		assertEquals(2, members.size())
		assertTrue(members[0].path("owner").asBoolean())
		val authorId = members[0].path("id").stringValue()
		val successor = members[1].path("id").stringValue()
		val moderated = request("POST", path, 201, groupPost + ("requestId" to UUID.randomUUID().toString()), author).json()
		val topicPath = "$path/${moderated.path("id").stringValue()}"
		request("DELETE", topicPath, 404, token = follower)
		request("PUT", "$path/groups/$groupId/owner/$authorId", 403, token = follower)
		request("PUT", "$path/groups/$groupId/owner/$successor", 204, token = author)
		assertTrue(request("GET", topicPath, 200, token = follower).json().path("canDelete").asBoolean())
		request("DELETE", topicPath, 204, token = follower)
		request("GET", topicPath, 404, token = author)
		request("PUT", "$path/groups/$groupId/owner/$authorId", 204, token = follower)
		request("DELETE", "$path/groups/$groupId/membership", 204, token = follower)
		request("GET", groupFeed, 404, token = follower)
		assertEquals(listOf("친구에게 공유"), titles(follower))
		val following = request("GET", "$path/following", 200, token = follower).json()
		request("DELETE", "$path/following/${following[0].path("id").stringValue()}", 204, token = follower)
		assertTrue(titles(follower).isEmpty())
		val target = "$path/${first.path("id").stringValue()}"
		val settings = "$target/settings"
		request("PUT", settings, 404, mapOf("visibility" to "PUBLIC"), outsider)
		request("PUT", settings, 400, mapOf("visibility" to "GROUP"), author)
		request("PUT", settings, 200, mapOf("visibility" to "PUBLIC"), author)
		request("GET", target, 200, token = outsider)
		val groupScope = mapOf("visibility" to "GROUP", "groupId" to groupId)
		val moved = request("PUT", settings, 200, groupScope, author).json()
		assertEquals(groupId, moved.path("groupId").stringValue())
		assertEquals(first.path("id"), moved.path("id"))
		request("GET", target, 404, token = outsider)
		assertEquals(2, request("GET", groupFeed, 200, token = author).json().path("items").size())
		val reverted = request("PUT", settings, 200, mapOf("visibility" to "PRIVATE"), author).json()
		assertTrue(reverted.path("groupId").isNull)
		val edit = mapOf("title" to "수정한 나의 기도", "tags" to listOf("함께"))
		request("PUT", target, 404, edit + groupScope, outsider)
		request("PUT", target, 400, edit + ("visibility" to "GROUP"), author)
		assertEquals("나의 기도", request("GET", target, 200, token = author).json().path("title").stringValue())
		val edited = request("PUT", target, 200, edit + groupScope, author).json()
		assertEquals("수정한 나의 기도", edited.path("title").stringValue())
		assertEquals("함께", edited.path("tags")[0].stringValue())
		assertEquals(groupId, edited.path("groupId").stringValue())
		val textOnly = request("PUT", target, 200, edit, author).json()
		assertEquals(groupId, textOnly.path("groupId").stringValue())
		val publicAgain = request("PUT", target, 200, edit + ("visibility" to "PUBLIC"), author).json()
		assertTrue(publicAgain.path("groupId").isNull)
		request("GET", target, 200, token = outsider)
		request("DELETE", "$path/groups/$groupId", 404, mapOf("confirmation" to "함께 기도"), follower)
		request("DELETE", target, 404, token = follower)
		request("GET", "/admin/users?identities=true", 403, token = follower)
		request("GET", "/admin/dashboard", 403, token = follower)
		request("GET", "/admin/errors?category=4", 403, token = follower)
		request("GET", "/admin/rankings?metric=time&days=7", 403, token = follower)
		jdbc.update("UPDATE accounts SET role = 'ADMIN' WHERE id = ?", successor.toLong())
		val memberPath = "/admin/users?identities=true"
		fun member() = request("GET", memberPath, 200, token = follower).json().first { it.path("id").stringValue() == authorId }
		assertTrue(member().path("email").stringValue().endsWith("@example.com"))
		assertEquals("[\"email\"]", member().path("providers").toString())
		jdbc.update("UPDATE accounts SET supabase_providers=JSON_ARRAY('email','kakao','custom:line') WHERE id=?", authorId.toLong())
		assertEquals("[\"email\",\"kakao\",\"custom:line\"]", member().path("providers").toString())
		assertFalse(member().has("password_hash"))
		val regionPath = "$path/me/admin-region"
		jdbc.update("UPDATE accounts SET name=? WHERE id=?", "MemberTest", authorId.toLong())
		assertEquals("MemberTest", member().path("name").stringValue())
		request("PUT", regionPath, 400, mapOf("region" to "a".repeat(41)), author)
		request("PUT", regionPath, 200, mapOf("region" to "서울"), author)
		assertEquals("서울", member().path("region").stringValue())
		assertEquals("", request("GET", regionPath, 200, token = follower).json().path("region").stringValue())
		request("PUT", regionPath, 200, mapOf("region" to ""), author)
		assertTrue(member().path("region").isNull)
		assertFalse(request("GET", "/admin/users", 200, token = follower).json()[0].has("email"))
		val dashboard = request("GET", "/admin/dashboard", 200, token = follower).json()
		val midnight = java.time.LocalDate.now(java.time.ZoneOffset.ofHours(9)).atStartOfDay().minusHours(9)
		val active = "SELECT COUNT(*) FROM accounts WHERE withdrawal_requested_at IS NULL"
		assertEquals(jdbc.queryForObject(active, Long::class.java), dashboard.path("users").longValue())
		assertEquals(
			jdbc.queryForObject("$active AND created_at >= ?", Long::class.java, midnight),
			dashboard.path("joined").longValue(),
		)
		val incidents = request("GET", "/admin/errors?category=4", 200, token = follower).body()
		assertTrue(incidents.contains("/api/v1/admin/dashboard"))
		assertFalse(incidents.contains(follower))
		assertTrue(request("GET", "/admin/rankings?metric=posts&days=0", 200, token = follower).body().contains("피드작성자"))
		request("GET", "/admin/rankings?metric=time&days=7", 200, token = follower)
		request("GET", "/admin/rankings?metric=time&days=2", 400, token = follower)
		for (section in listOf("dashboard", "users", "prayers", "groups", "logs")) {
			request("GET", "/admin/$section", 200, token = follower)
		}
		assertTrue(request("GET", target, 200, token = follower).json().path("canDelete").asBoolean())
		request("DELETE", target, 204, token = follower)
		request("DELETE", "$path/groups/$groupId", 404, mapOf("confirmation" to "다른 모임"), follower)
		request("POST", "/admin/groups/$groupId/delete", 204, mapOf("confirmation" to "함께 기도"), follower)
		assertTrue(request("GET", "/admin/logs", 200, token = follower).body().contains("groups #$groupId"))
	}

	@Test
	fun `모임 초대와 공지 및 기도방 참여는 해당 계정에게만 보인다`() {
		fun user(nickname: String): Pair<String, String> {
			val credentials = mapOf("email" to "${UUID.randomUUID()}@example.com", "password" to "community-test-password")
			request("POST", "/auth/signup", 201, credentials + ("nickname" to nickname))
			val token = request("POST", "/auth/login", 200, credentials).json().path("accessToken").stringValue()
			val id = request("GET", "/prayer-feed/members/me", 200, token = token).json().path("id").stringValue()
			return token to id
		}

		val (owner, _) = user("새모임장")
		val (invited, inviteeId) = user("새모임초대")
		val (outsider, outsiderId) = user("새모임손님")
		val path = "/prayer-feed"
		val create = mapOf(
			"requestId" to UUID.randomUUID().toString(), "name" to "기도 공동체",
			"inviteeIds" to listOf(inviteeId, outsiderId),
		)
		val group = request("POST", "$path/groups", 201, create, owner).json()
		val id = group.path("id").stringValue()
		assertFalse(group.path("public").asBoolean())
		assertEquals(0, request("GET", "$path/groups/discover", 200, token = outsider).json().size())
		val invite = "$path/group-invitations/$id"
		request("PUT", invite, 404, mapOf("accept" to true), owner)
		assertEquals(id, request("GET", "$path/group-invitations", 200, token = invited).json()[0].path("id").stringValue())
		request("PUT", invite, 204, mapOf("accept" to false), outsider)
		request("PUT", invite, 409, mapOf("accept" to true), outsider)
		request("PUT", invite, 204, mapOf("accept" to true), invited)
		request("PUT", invite, 204, mapOf("accept" to true), invited)
		assertEquals(0, request("GET", "$path/group-invitations", 200, token = invited).json().size())
		val requests = "$path/group-requests"
		fun received() = request("GET", "$requests?received=true", 200, token = owner).json()
		assertEquals(1, received().size())
		val decision = "$path/groups/$id/requests/${received()[0].path("id").stringValue()}"
		request("GET", "$path/groups/$id/topics", 404, token = invited)
		request("PUT", decision, 404, mapOf("approve" to true), invited)
		request("PUT", decision, 204, mapOf("approve" to true), owner)
		request("PUT", decision, 409, mapOf("approve" to false), owner)
		assertEquals(id, request("GET", "$path/groups", 200, token = invited).json()[0].path("id").stringValue())

		val announcementPath = "$path/groups/$id/announcements"
		val announcement = mapOf("requestId" to UUID.randomUUID().toString(), "body" to "오늘 모임 공지")
		request("POST", announcementPath, 404, announcement, invited)
		request("POST", announcementPath, 204, announcement, owner)
		assertEquals("오늘 모임 공지", request("GET", announcementPath, 200, token = invited).json()[0].path("body").stringValue())
		request("GET", announcementPath, 404, token = outsider)
		request("PUT", "$path/groups/$id/visibility", 404, mapOf("public" to true), invited)
		request("PUT", "$path/groups/$id/visibility", 204, mapOf("public" to true), owner)

		val rooms = "$path/rooms"
		val room = request("POST", rooms, 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "title" to "조용한 기도",
			"groupIds" to listOf(id), "goalMinutes" to 30,
		), owner).json()
		val roomId = room.path("id").stringValue()
		assertEquals(30, room.path("goalMinutes").intValue())
		assertEquals(0, request("GET", rooms, 200, token = outsider).json().size())
		val presence = "$rooms/$roomId/presence/${UUID.randomUUID()}"
		request("PUT", presence, 404, token = outsider)
		request("PUT", presence, 204, token = invited)
		request("PUT", presence, 204, token = invited)
		assertEquals(1, request("GET", rooms, 200, token = owner).json()[0].path("activeCount").intValue())
		request("DELETE", presence, 204, token = invited)
		assertEquals(0, request("GET", rooms, 200, token = owner).json()[0].path("activeCount").intValue())
		assertEquals(id, request("GET", "$path/groups/discover", 200, token = outsider).json()[0].path("id").stringValue())
		request("POST", "$path/groups/$id/membership", 204, token = outsider)
		val join = "$path/groups/$id/membership"
		fun myStatus() = request("GET", requests, 200, token = outsider).json()[0].path("status").stringValue()
		fun latestAlert() = request("GET", "$path/notifications", 200, token = outsider).json().path("items")[0].path("kind").stringValue()
		request("POST", join, 204, token = outsider)
		assertEquals("PENDING", myStatus())
		assertEquals(2, received().size())
		assertEquals(0, request("GET", "$requests?received=true", 200, token = outsider).json().size())
		val card = request("POST", path, 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "title" to "Members only", "visibility" to "GROUP", "groupId" to id,
		), owner).json().path("id").stringValue()
		request("GET", "$path/$card", 404, token = outsider)
		request("GET", "$path/groups/$id/topics", 404, token = outsider)
		request("PUT", "$path/groups/$id/requests/${received()[0].path("id").stringValue()}", 204, mapOf("approve" to false), owner)
		assertEquals("REJECTED", myStatus())
		assertEquals("GROUP_REJECTED", latestAlert())
		request("POST", join, 204, token = outsider)
		request("PUT", "$path/groups/$id/requests/${received()[0].path("id").stringValue()}", 204, mapOf("approve" to true), owner)
		assertEquals("APPROVED", myStatus())
		assertEquals("GROUP_APPROVED", latestAlert())
		request("GET", "$path/$card", 200, token = outsider)
		assertEquals(roomId, request("GET", rooms, 200, token = outsider).json()[0].path("id").stringValue())
		val remove = "$path/groups/$id/members/$outsiderId"
		request("DELETE", remove, 404, token = invited)
		request("DELETE", remove, 204, token = owner)
		assertEquals("REMOVED", myStatus())
		assertEquals("GROUP_REMOVED", latestAlert())
		request("GET", "$path/$card", 404, token = outsider)
		request("GET", "$rooms/$roomId", 404, token = outsider)
		val roomPath = "$rooms/$roomId"
		val edit = mapOf("requestId" to UUID.randomUUID().toString(), "title" to "수정한 기도방", "goalMinutes" to 45)
		request("GET", "$roomPath/audience", 404, token = invited)
		assertEquals(id, request("GET", "$roomPath/audience", 200, token = owner).json().path("groupIds")[0].stringValue())
		request("PUT", roomPath, 404, edit, invited)
		request("DELETE", roomPath, 404, token = invited)
		val edited = request("PUT", roomPath, 200, edit, owner).json()
		assertEquals("수정한 기도방", edited.path("title").stringValue())
		assertEquals(45, edited.path("goalMinutes").intValue())
		assertTrue(edited.path("mine").asBoolean())
		request("DELETE", roomPath, 204, token = owner)
		request("PUT", presence, 404, token = invited)
		assertEquals(0, request("GET", rooms, 200, token = owner).json().size())
	}

	@Test
	fun roomLinksAreRevocableAndPrivateRoomsStayPrivate() {
		fun member(name: String): Pair<String, String> {
			val credentials = mapOf("email" to "${UUID.randomUUID()}@example.com", "password" to "live-prayer-password")
			request("POST", "/auth/signup", 201, credentials + ("nickname" to name))
			val token = request("POST", "/auth/login", 200, credentials).json().path("accessToken").stringValue()
			return token to request("GET", "/prayer-feed/members/me", 200, token = token).json().path("id").stringValue()
		}
		val owner = member("linkowner").first
		val (friend, friendId) = member("linkvisitor")
		val base = "/prayer-feed"
		val id = request("POST", "$base/rooms", 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "title" to "Together",
		), owner).json().path("id").stringValue()
		val room = "$base/rooms/$id"
		fun issue() = request("POST", "$room/link", 200, token = owner).json()
			.path("url").stringValue().substringAfterLast("/")
		request("POST", "$room/link", 404, token = friend)
		val first = issue()
		val preview = request("GET", "/invite/$first", 200).body()
		assertTrue(preview.contains("Together"))
		assertFalse(preview.contains("linkowner") || preview.contains("@example.com"))
		val second = issue()
		request("GET", "/invite/$first", 404)
		repeat(2) {
			assertEquals(id, request("POST", "$base/accept-link", 200, mapOf("token" to second), friend)
				.json().path("roomId").stringValue())
		}
		assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM prayer_room_link_visitors WHERE room_id=?", Int::class.java, id))
		request("DELETE", "$room/link", 204, token = owner)
		request("POST", "$base/accept-link", 404, mapOf("token" to second), friend)
		val expired = issue()
		jdbc.update("UPDATE prayer_room_links SET expires_at=UTC_TIMESTAMP(6) WHERE room_id=?", id)
		request("GET", "/invite/$expired", 404)
		request("POST", "$base/accept-link", 404, mapOf("token" to expired), friend)
		val third = issue()
		request("PUT", room, 200, mapOf("requestId" to UUID.randomUUID().toString(), "title" to "Private", "guestIds" to listOf(friendId)), owner)
		request("GET", "/invite/$third", 404)
		request("POST", "$room/link", 404, token = owner)
	}

	@Test
	fun liveRoomRosterAndInvitesRespectCurrentMembershipAndRoomPrivacy() {
		fun member(name: String): Pair<String, String> {
			val credentials = mapOf("email" to "${UUID.randomUUID()}@example.com", "password" to "live-prayer-password")
			request("POST", "/auth/signup", 201, credentials + ("nickname" to name))
			val token = request("POST", "/auth/login", 200, credentials).json().path("accessToken").stringValue()
			return token to request("GET", "/prayer-feed/members/me", 200, token = token).json().path("id").stringValue()
		}
		val (host, hostId) = member("live-room-host")
		val (guest, guestId) = member("live-room-guest")
		val (friend, friendId) = member("live-room-friend")
		val base = "/prayer-feed"
		val id = request("POST", "$base/rooms", 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "title" to "라이브 기도", "guestIds" to listOf(guestId),
		), host).json().path("id").stringValue()
		val scheduled = request("POST", "$base/rooms", 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "title" to "대기 명단", "guestIds" to listOf(guestId),
			"startsAt" to Instant.now().plusSeconds(300).toString(),
		), host).json().path("id").stringValue()
		val waiting = "$base/rooms/$scheduled/waiting"
		val hostWait = "$waiting/${UUID.randomUUID()}"
		val guestWait = "$waiting/${UUID.randomUUID()}"
		val hello = mapOf("greeting" to "WAVE")
		request("PUT", "$waiting/${UUID.randomUUID()}", 404, hello, friend)
		request("PUT", hostWait, 200, hello, host)
		val waitingPeople = request("PUT", guestWait, 200, emptyMap<String,String>(), guest).json()
		assertEquals(2, waitingPeople.size())
		assertEquals("WAVE", waitingPeople.single { it.path("id").stringValue()==hostId }.path("greeting").stringValue())
		assertEquals(0, request("GET", "$base/rooms/$scheduled/participants", 200, token = host).json().path("activeCount").intValue())
		request("DELETE", hostWait, 204, token = host)
		assertEquals(1, request("PUT", guestWait, 200, hello, guest).json().size())
		request("DELETE", guestWait, 204, token = guest)
		val room = "$base/rooms/$id"
		val recipient = mapOf("accountIds" to listOf(friendId))
		val preferencePath = "$base/notifications/preferences"
		assertTrue(request("GET", preferencePath, 200, token = friend).json().path("roomInvite").asBoolean())
		val saved = request("PUT", preferencePath, 200, mapOf(
			"groupInvite" to true, "comments" to true, "roomStart" to true, "roomInvite" to false,
		), friend).json()
		assertFalse(saved.path("roomInvite").asBoolean())
		assertTrue(saved.path("roomStart").asBoolean())
		request("PUT", "$base/members/$friendId/follow", 200, token = host)
		request("GET", "$room/participants", 404, token = friend)
		request("POST", "$room/live-invites", 403, recipient, host)
		val heartbeats = List(2) { "$room/presence/${UUID.randomUUID()}" }
		for (heartbeat in heartbeats) request("PUT", heartbeat, 204, token = host)
		val guestSession = "$room/presence/${UUID.randomUUID()}"
		request("PUT", guestSession, 204, token = guest)
		val roster = request("GET", "$room/participants", 200, token = guest).json()
		assertEquals(2, roster.path("activeCount").intValue())
		assertEquals(2, roster.path("people").size())
		assertTrue(roster.path("people").any { it.path("id").stringValue() == hostId })
		assertEquals(guestId, roster.path("people").single { it.path("mine").asBoolean() }.path("id").stringValue())
		request("POST", "$room/live-invites", 403, recipient, guest)
		assertEquals(1, request("POST", "$room/live-invites", 200, recipient, host).json().path("invited").intValue())
		assertEquals(0, request("POST", "$room/live-invites", 200, recipient, host).json().path("invited").intValue())
		request("GET", room, 200, token = friend)
		val invite = request("GET", "$base/notifications", 200, token = friend).json().path("items")
			.single { it.path("kind").stringValue() == "ROOM_INVITE" }
		assertEquals(id, invite.path("targetId").stringValue())
		assertEquals("@live-room-host", invite.path("preview").stringValue())
		for (heartbeat in heartbeats) request("DELETE", heartbeat, 204, token = host)
		assertEquals(1, request("GET", "$room/participants", 200, token = guest).json().path("activeCount").intValue())
		request("DELETE", guestSession, 204, token = guest)
		assertFalse(request("GET", "$base/rooms", 200, token = host).json().any { it.path("id").stringValue() == id })
		request("PUT", guestSession, 404, token = guest)
	}

	@Test
	fun prayerMentionsRespectVisibilityAndDigestCountsPeopleOnce() {
		fun user(nickname: String): Pair<String, Long> {
			val credentials = mapOf("email" to "${UUID.randomUUID()}@example.com", "password" to "mention-test-password")
			request("POST", "/auth/signup", 201, credentials + ("nickname" to nickname))
			val token = request("POST", "/auth/login", 200, credentials).json().path("accessToken").stringValue()
			return token to request("GET", "/prayer-feed/members/me", 200, token = token).json().path("id").stringValue().toLong()
		}
		val (author, authorId) = user("prayer_author")
		val (reader, readerId) = user("prayer_reader")
		val (outsider, outsiderId) = user("prayer_outsider")
		val feed = "/prayer-feed"
		val inbox = "$feed/notifications"
		fun items(token: String) = request("GET", inbox, 200, token = token).json().path("items")
		val post = mapOf(
			"requestId" to UUID.randomUUID().toString(), "title" to "For @prayer_reader",
			"body" to "@PRAYER_READER. Contact me@prayer_outsider for details.",
			"tags" to listOf("@prayer_reader"), "visibility" to "PUBLIC",
		)
		val id = request("POST", feed, 201, post, author).json().path("id").stringValue()
		request("POST", feed, 201, post, author)
		request("POST", feed, 201, post + ("requestId" to UUID.randomUUID().toString()) + ("visibility" to "PRIVATE"), author)
		assertEquals(1, items(reader).size())
		assertEquals("MENTION", items(reader)[0].path("kind").stringValue())
		assertEquals(id, items(reader)[0].path("targetId").stringValue())
		assertEquals(0, items(outsider).size())

		val day = LocalDate.of(2000, 1, 2)
		jdbc.update("UPDATE prayer_topic_mentions SET mentioned_at = '2000-01-02 00:00:00' WHERE topic_id = ?", id.toLong())
		for ((index, prayer) in listOf(authorId to 65, authorId to 35, outsiderId to 70, readerId to 999).withIndex()) {
			jdbc.update(
				"""
				INSERT INTO prayer_records (account_id, entry_id, title, seconds, prayed_at, note, kind, topic_id)
				VALUES (?, ?, 'Prayer', ?, '2000-01-02 00:00:00', '', 'Prayer', ?)
				""".trimIndent(), prayer.first, "mention-test-$index", prayer.second, id.toLong(),
			)
		}
		mentions.publishDigests(day)
		mentions.publishDigests(day)
		val readerItems = items(reader)
		assertEquals(2, readerItems.size())
		assertEquals("MENTION_DIGEST", readerItems[0].path("kind").stringValue())
		val digestUrl = "$inbox/mention-digests/${readerItems[0].path("targetId").stringValue()}"
		request("GET", digestUrl, 404, token = outsider)
		val digest = request("GET", digestUrl, 200, token = reader).json()
		assertEquals(day.toString(), digest.path("day").stringValue())
		val topic = digest.path("topics")[0]
		assertEquals(id, topic.path("topicId").stringValue())
		assertEquals(2, topic.path("participants").intValue())
		assertEquals(170, topic.path("seconds").intValue())
		val comment = request("POST", "$feed/$id/comments", 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "body" to "Praying",
		), outsider).json().path("id").stringValue()
		assertEquals("TAG_COMMENT", items(reader)[0].path("kind").stringValue())
		assertEquals(comment, items(reader)[0].path("commentId").stringValue())
		for (code in listOf("PRAY", "PRAISE", "HEART")) {
			request("PUT", "$feed/$id/reaction", 200, mapOf("type" to code), outsider)
		}
		assertEquals(4, items(reader).size())
		assertEquals("TAG_REACTION", items(reader)[0].path("kind").stringValue())
		assertEquals("TOPIC_HEART", items(author)[0].path("kind").stringValue())
		assertEquals(0, items(outsider).size())
		request("PUT", "$feed/$id/settings", 200, mapOf("visibility" to "PRIVATE"), author)
		assertEquals(0, request("GET", digestUrl, 200, token = reader).json().path("topics").size())
		assertEquals(1, items(reader).size())
		assertEquals(readerId, jdbc.queryForObject("SELECT account_id FROM prayer_mention_digests WHERE prayer_day = ?", Long::class.java, day))
	}

	@Test
	fun followAndPrayerStartAlertsHonorAccountChoices() {
		fun user(nickname: String): Pair<String, String> {
			val credentials = mapOf("email" to "${UUID.randomUUID()}@example.com", "password" to "activity-alert-test")
			request("POST", "/auth/signup", 201, credentials + ("nickname" to nickname))
			val token = request("POST", "/auth/login", 200, credentials).json().path("accessToken").stringValue()
			val id = request("GET", "/prayer-feed/members/me", 200, token = token).json().path("id").stringValue()
			return token to id
		}
		val (author, authorId) = user("activity_author")
		val (reader, readerId) = user("activity_reader")
		val (other, _) = user("activity_other")
		val feed = "/prayer-feed"
		val inbox = "$feed/notifications"
		fun items(token: String) = request("GET", inbox, 200, token = token).json().path("items")
		fun preferences(token: String, vararg flags: Pair<String, Boolean>) =
			request("PUT", "$inbox/preferences", 200,
				mapOf("groupInvite" to true, "comments" to false, "roomStart" to false) + flags.toMap(), token)

		repeat(2) { request("PUT", "$feed/members/$authorId/follow", 200, token = reader) }
		assertEquals(1, items(author).size())
		assertEquals("FOLLOW", items(author)[0].path("kind").stringValue())
		assertEquals(readerId, items(author)[0].path("targetId").stringValue())
		val followerNotification = items(author)[0].path("id").stringValue().toLong()
		request("GET", "$inbox/$followerNotification", 200, token = author)
		request("GET", "$inbox/$followerNotification", 404, token = other)
		val endpoint = "https://web.push.apple.com/amenmoa-test-${UUID.randomUUID()}"
		val subscription = "$inbox/subscription"
		val keys = mapOf(
			"endpoint" to endpoint,
			"p256dh" to "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4",
			"auth" to "BTBZMqHH6r4Tts7J_aSIgg",
		)
		val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(endpoint.toByteArray()))
		val pending = NotificationWebPush.Pending(followerNotification, hash, endpoint, authorId.toLong())
		request("PUT", subscription, 204, mapOf("endpoint" to endpoint), author)
		preferences(author, "notificationPreviews" to false, "pushPreviews" to true)
		request("PUT", "$subscription/keys", 204, keys, reader)
		assertEquals(null, webPush.deliveryContent(pending)?.encrypted)
		request("PUT", "$subscription/keys", 204, keys, author)
		assertNotNull(webPush.deliveryContent(pending)?.encrypted)
		val titleMode = request("PUT", "$inbox/preferences", 200, mapOf(
			"groupInvite" to true, "comments" to true, "roomStart" to true, "pushPreviewMode" to "TITLE",
		), author).json()
		assertEquals("TITLE", titleMode.path("pushPreviewMode").stringValue())
		assertNotNull(webPush.deliveryContent(pending)?.encrypted)
		preferences(author, "pushPreviews" to false, "notificationPreviews" to true)
		assertNotNull(webPush.deliveryContent(pending)?.encrypted)
		request("DELETE", subscription, 204, mapOf("endpoint" to endpoint), author)

		preferences(author, "followAlerts" to false)
		request("PUT", "$feed/members/$authorId/follow", 200, token = other)
		assertEquals(1, items(author).size())

		fun post(visibility: String) = request("POST", feed, 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "title" to "기도 시작 테스트",
			"body" to "기도 내용", "visibility" to visibility,
		), author).json().path("id").stringValue()
		val topic = post("PUBLIC")
		val privateTopic = post("PRIVATE")
		val session = UUID.randomUUID()
		request("PUT", "$feed/$privateTopic/timer-starts/$session", 404, token = reader)
		preferences(reader, "sharePrayerStart" to false)
		request("PUT", "$feed/$topic/timer-starts/$session", 204, token = reader)
		assertEquals(1, items(author).size())
		preferences(reader, "sharePrayerStart" to true)
		repeat(2) { request("PUT", "$feed/$topic/timer-starts/$session", 204, token = reader) }
		request("PUT", "$feed/$topic/timer-starts/$session", 204, token = author)
		assertEquals(2, items(author).size())
		assertEquals("TOPIC_TIMER_START", items(author)[0].path("kind").stringValue())
		assertEquals(topic, items(author)[0].path("targetId").stringValue())

		assertEquals("@activity_reader", items(author)[0].path("preview").stringValue())
		val finishRecord = mapOf(
			"id" to "topic-finish-1",
			"title" to "기도 시작 테스트",
			"seconds" to 185,
			"date" to "2026-12-16T10:00:00Z",
			"note" to "",
			"kind" to "기도제목",
			"topicId" to topic.toLong(),
		)
		repeat(2) { request("POST", "/prayer-records", 204, finishRecord, reader) }
		request("POST", "/prayer-records", 204, finishRecord + ("id" to "topic-finish-self"), author)
		assertEquals(3, items(author).size())
		assertEquals("TOPIC_TIMER_FINISH", items(author)[0].path("kind").stringValue())
		assertEquals(topic, items(author)[0].path("targetId").stringValue())
		assertEquals("@activity_reader", items(author)[0].path("preview").stringValue())
		assertEquals(185, items(author)[0].path("durationSeconds").intValue())
		preferences(author, "timerStartAlerts" to false)
		request("PUT", "$feed/$topic/timer-starts/${UUID.randomUUID()}", 204, token = reader)
		assertEquals(3, items(author).size())

		val heart = mapOf("type" to "HEART")
		val reaction = "$feed/$topic/reaction"
		request("PUT", reaction, 200, heart, author)
		repeat(2) { request("PUT", reaction, 200, heart, reader) }
		request("DELETE", reaction, 200, token = reader)
		request("PUT", reaction, 200, heart, reader)
		assertEquals(4, items(author).size())
		val heartAlert = items(author)[0]
		assertEquals("TOPIC_HEART", heartAlert.path("kind").stringValue())
		assertEquals(topic, heartAlert.path("targetId").stringValue())
		assertEquals("@activity_reader", heartAlert.path("preview").stringValue())

		request("PUT", subscription, 204, keys, author)
		val status = request("POST", "$subscription/status", 200, mapOf("endpoint" to endpoint), author).json()
		assertTrue(status.path("previewReady").asBoolean())
		val pendingHeart = pending.copy(notification = heartAlert.path("id").stringValue().toLong())
		assertNotNull(webPush.deliveryContent(pendingHeart)?.encrypted)
		preferences(author, "pushPreviews" to true)
		assertNotNull(webPush.deliveryContent(pendingHeart)?.encrypted)
		preferences(author, "heartAlerts" to false)
		assertEquals(null, webPush.deliveryContent(pendingHeart)?.encrypted)
		request("DELETE", subscription, 204, mapOf("endpoint" to endpoint), author)
		request("PUT", reaction, 200, heart, other)
		assertEquals(4, items(author).size())

		val comment = request("POST", "$feed/$topic/comments", 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "body" to "기도 댓글 미리보기",
		), reader).json().path("id").stringValue()
		assertEquals(comment, items(author)[0].path("commentId").stringValue())
		assertEquals("기도 댓글 미리보기", items(author)[0].path("preview").stringValue())
		preferences(author, "notificationPreviews" to false)
		assertFalse(items(author)[0].path("previewEnabled").asBoolean())
		assertTrue(items(author)[0].path("preview").isNull)
	}

	@Test
	fun notificationsAreReadableOnlyByTheRecipientAndPublishedOnce() {
		fun user(nickname: String): Pair<String, String> {
			val credentials = mapOf("email" to "${UUID.randomUUID()}@example.com", "password" to "notification-test-password")
			request("POST", "/auth/signup", 201, credentials + ("nickname" to nickname))
			val token = request("POST", "/auth/login", 200, credentials).json().path("accessToken").stringValue()
			val id = request("GET", "/prayer-feed/members/me", 200, token = token).json().path("id").stringValue()
			return token to id
		}

		val (owner, _) = user("알림모임장")
		val (reader, readerId) = user("알림수신자")
		val (outsider, _) = user("알림다른사람")
		val feed = "/prayer-feed"
		val inbox = "$feed/notifications"
		fun items(token: String) = request("GET", inbox, 200, token = token).json().path("items")
		fun unread(token: String) =
			request("GET", "$inbox/unread", 200, token = token).json().path("unreadCount").intValue()

		val subscription = mapOf("endpoint" to "https://web.push.apple.com/amenmoa-test-${UUID.randomUUID()}")
		val subscriptionPath = "$inbox/subscription"
		fun registered(token: String) = request("POST", "$subscriptionPath/status", 200, subscription, token)
			.json().path("registered").asBoolean()
		assertFalse(registered(reader))
		request("PUT", subscriptionPath, 204, subscription, reader)
		assertTrue(registered(reader))
		assertFalse(registered(outsider))
		request("DELETE", subscriptionPath, 204, subscription, reader)
		assertFalse(registered(reader))

		val group = request("POST", "$feed/groups", 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "name" to "알림 모임",
			"inviteeIds" to listOf(readerId),
		), owner).json().path("id").stringValue()
		val invite = items(reader)[0]
		assertEquals("GROUP_INVITE", invite.path("kind").stringValue())
		assertEquals(group, invite.path("targetId").stringValue())
		assertEquals(group, request("GET", "$feed/group-invitations?group=$group", 200, token = reader)
			.json()[0].path("id").stringValue())
		val read = "$inbox/${invite.path("id").stringValue()}/read"
		request("PUT", read, 404, token = outsider)
		request("PUT", read, 204, token = reader)
		request("PUT", read, 204, token = reader)
		assertEquals(0, unread(reader))
		request("PUT", "$feed/group-invitations/$group", 204, mapOf("accept" to true), reader)
		assertEquals("GROUP_REQUEST", items(owner)[0].path("kind").stringValue())
		val entry = request("GET", "$feed/group-requests?received=true", 200, token = owner).json()[0]
		request("PUT", "$feed/groups/$group/requests/${entry.path("id").stringValue()}", 204, mapOf("approve" to true), owner)
		assertEquals("GROUP_APPROVED", items(reader)[0].path("kind").stringValue())
		request("PUT", "$inbox/read", 204, token = reader)

		val defaults = request("GET", "$inbox/preferences", 200, token = reader).json()
		assertTrue(defaults.path("groupInvite").asBoolean())
		assertTrue(defaults.path("comments").asBoolean())
		assertTrue(defaults.path("roomStart").asBoolean())
		assertTrue(defaults.path("pushPreviews").asBoolean())
		request("PUT", "$inbox/preferences", 200, mapOf(
			"groupInvite" to false, "comments" to true, "roomStart" to true,
		), reader)
		assertTrue(request("GET", "$inbox/preferences", 200, token = reader).json().path("roomStart").asBoolean())

		val topic = request("POST", feed, 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "title" to "알림 기도제목",
			"body" to "기도 내용", "visibility" to "GROUP", "groupId" to group,
		), owner).json().path("id").stringValue()
		val commentPath = "$feed/$topic/comments"
		val commentRequest = mapOf("requestId" to UUID.randomUUID().toString(), "body" to "같이 기도해요")
		val comment = request("POST", commentPath, 201, commentRequest, reader).json().path("id").stringValue()
		request("POST", commentPath, 201, commentRequest, reader)
		assertEquals(1, unread(owner))
		assertEquals("COMMENT", items(owner)[0].path("kind").stringValue())
		request("POST", commentPath, 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "parentId" to comment, "body" to "고마워요",
		), owner)
		assertEquals("REPLY", items(reader)[0].path("kind").stringValue())
		assertEquals(0, unread(outsider))

		val room = request("POST", "$feed/rooms", 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "title" to "예약된 알림 기도방",
			"groupIds" to listOf(group), "guestIds" to listOf(readerId),
			"startsAt" to Instant.now().plusSeconds(3600).toString(),
		), owner).json().path("id").stringValue()
		notifications.publishStartedRooms()
		assertEquals(1, unread(reader))
		jdbc.update("UPDATE prayer_rooms SET starts_at = UTC_TIMESTAMP(6), notification_due_at = UTC_TIMESTAMP(6) WHERE id = ?", room.toLong())
		notifications.publishStartedRooms()
		notifications.publishStartedRooms()
		assertEquals(2, unread(reader))
		assertEquals("ROOM_START", items(reader)[0].path("kind").stringValue())
		request("GET", "$feed/rooms/$room", 404, token = outsider)
		request("GET", "$feed/rooms/$room", 200, token = reader)
		request("PUT", "$inbox/read", 204, token = reader)
		assertEquals(0, unread(reader))
	}

	@Test
	fun `기도제목의 반응 댓글 리포스트 저장 태그는 공개 범위를 지킨다`() {
		fun user(nickname: String): String {
			val credentials = mapOf("email" to "${UUID.randomUUID()}@example.com", "password" to "interactions-password")
			request("POST", "/auth/signup", 201, credentials + ("nickname" to nickname))
			return request("POST", "/auth/login", 200, credentials).json().path("accessToken").stringValue()
		}
		val author = user("기도제목주인")
		val reader = user("기도제목친구")
		val outsider = user("기도제목방문자")
		val feed = "/prayer-feed"
		request("POST", "$feed/following", 204, mapOf("nickname" to "기도제목주인"), reader)
		request("POST", "$feed/following", 204, mapOf("nickname" to "기도제목친구"), outsider)
		request("POST", "$feed/following", 204, mapOf("nickname" to "기도제목친구"), author)

		val post = mapOf(
			"requestId" to UUID.randomUUID().toString(),
			"title" to "감사와 평안",
			"visibility" to "FOLLOWERS",
			"tags" to listOf("#감사", "Peace", "#peace"),
		)
		val topic = request("POST", feed, 201, post, author).json()
		val topicId = topic.path("id").stringValue()
		val target = "$feed/$topicId"
		assertEquals(listOf("감사", "Peace"), List(topic.path("tags").size()) { topic.path("tags")[it].stringValue() })
		val retry = request("POST", feed, 201, post + ("tags" to listOf("새태그")), author).json()
		assertEquals(topic.path("tags"), retry.path("tags"))

		val reaction = mapOf("type" to "HEART")
		request("PUT", "$target/reaction", 401, reaction)
		request("PUT", "$target/reaction", 404, reaction, outsider)
		request("PUT", "$target/reaction", 400, mapOf("type" to "ANGRY"), reader)
		for (code in listOf("PRAY", "PRAISE")) {
			val result = request("PUT", "$target/reaction", 200, mapOf("type" to code), reader).json()
			assertEquals(code, result.path("myReaction").stringValue())
			assertEquals(1L, result.path("reactionCounts").path(code).longValue())
		}
		repeat(2) {
			val liked = request("PUT", "$target/reaction", 200, reaction, reader).json()
			assertEquals("HEART", liked.path("myReaction").stringValue())
			assertEquals(1L, liked.path("reactionCounts").path("HEART").longValue())
		}
		request("GET", "$target/hearts", 404, token = outsider)
		assertEquals("기도제목친구", request("GET", "$target/hearts", 200, token = author)
			.json().path("items")[0].path("nickname").stringValue())
		val searched = request("GET", "$target/hearts?q=기도제목친구", 200, token = author).json().path("items")
		assertEquals(1, searched.size())
		assertTrue(searched[0].path("followed").asBoolean())
		assertTrue(request("GET", "$target/hearts", 200, token = reader).json().path("items")[0].path("mine").asBoolean())
		assertEquals(0, request("GET", "$target/hearts?q=absolutely-no-match", 200, token = author).json().path("items").size())
		assertEquals("기도제목친구", request("GET", target, 200, token = author)
			.json().path("followedHearts")[0].path("nickname").stringValue())
		request("PUT", "$target/settings", 200, mapOf("hideLikeCount" to true), author)
		request("GET", "$target/hearts", 404, token = reader)
		assertEquals(0, request("GET", target, 200, token = author).json().path("followedHearts").size())
		request("PUT", "$target/settings", 200, mapOf("hideLikeCount" to false), author)
		assertTrue(request("DELETE", "$target/reaction", 200, token = reader).json().path("myReaction").isNull)

		val comment = mapOf("requestId" to UUID.randomUUID().toString(), "body" to "함께 기도할게요")
		request("GET", "$target/comments", 404, token = outsider)
		val first = request("POST", "$target/comments", 201, comment, reader).json()
		assertEquals(first, request("POST", "$target/comments", 201, comment, reader).json())
		val commentId = first.path("id").stringValue()
		val reply = mapOf("requestId" to UUID.randomUUID().toString(), "body" to "고마워요", "parentId" to commentId)
		request("POST", "$target/comments", 404, reply, outsider)
		val addedReply = request("POST", "$target/comments", 201, reply, author).json()
		assertEquals(commentId, addedReply.path("parentId").stringValue())
		assertEquals("기도제목친구", addedReply.path("parentAuthor").stringValue())
		assertEquals(addedReply, request("POST", "$target/comments", 201, reply, author).json())
		request("DELETE", "$target/comments/${addedReply.path("id").stringValue()}", 204, token = author)
		val react = "$target/comments/$commentId/reaction"
		request("PUT", "$react/PRAY", 404, token = outsider)
		repeat(2) {
			val prayed = request("PUT", "$react/PRAY", 200, token = author).json()
			assertEquals(1L, prayed.path("reactionCounts").path("PRAY").longValue())
			assertEquals(0L, prayed.path("heartCount").longValue())
		}
		assertTrue(request("GET", "$target/hearts?comment=$commentId", 200, token = reader).json().path("items").isEmpty)
		assertEquals("PRAISE", request("PUT", "$react/PRAISE", 200, token = author).json().path("myReaction").stringValue())
		assertTrue(request("DELETE", react, 200, token = author).json().path("myReaction").isNull)
		val heart = "$target/comments/$commentId/heart"
		request("PUT", heart, 404, token = outsider)
		repeat(2) {
			assertEquals(1L, request("PUT", heart, 200, token = author).json().path("heartCount").longValue())
		}
		val seen = request("GET", "$target/comments", 200, token = reader).json().path("items")[0]
		assertEquals("기도제목주인", request("GET", "$target/hearts?comment=$commentId", 200, token = reader)
			.json().path("items")[0].path("nickname").stringValue())
		assertEquals(1L, seen.path("heartCount").longValue())
		assertFalse(seen.path("hearted").asBoolean())
		assertEquals(0L, request("DELETE", heart, 200, token = author).json().path("heartCount").longValue())
		request("DELETE", "$target/comments/$commentId", 404, token = author)
		assertEquals(1, request("GET", "$target/comments", 200, token = author).json().path("items").size())
		request("DELETE", "$target/comments/$commentId", 204, token = reader)

		request("PUT", "$target/bookmark", 404, token = outsider)
		assertTrue(request("PUT", "$target/bookmark", 200, token = reader).json().path("saved").asBoolean())
		val repost = request("PUT", "$target/repost", 200, token = reader).json()
		assertTrue(repost.path("reposted").asBoolean())
		assertEquals(1L, repost.path("repostCount").longValue())
		val authorView = request("GET", "$feed?source=MINE", 200, token = author).json().path("items")[0]
		assertEquals("기도제목친구", authorView.path("repostedBy").stringValue())
		assertFalse(authorView.path("saved").asBoolean())
		val outsiderFeed = request("GET", feed, 200, token = outsider).json().path("items")
		assertTrue((0 until outsiderFeed.size()).none { outsiderFeed[it].path("id").stringValue() == topicId })
		request("PUT", "$target/repost", 404, token = outsider)
		for (source in listOf("SAVED", "REPOSTED")) {
			val page = request("GET", "$feed?source=$source", 200, token = reader).json().path("items")
			assertEquals(topicId, page[0].path("id").stringValue())
		}
		val edit = mapOf("title" to "수정된 기도제목", "body" to "새 내용", "tags" to listOf("#평안"))
		val settings = mapOf("hideLikeCount" to true, "hideShareCount" to true, "commentsEnabled" to false)
		request("PUT", target, 404, edit, reader)
		request("PUT", "$target/settings", 404, settings, reader)
		request("DELETE", target, 404, token = reader)
		request("PUT", "$target/reaction", 200, reaction, reader)
		val existingComment = comment + ("requestId" to UUID.randomUUID().toString())
		request("POST", "$target/comments", 201, existingComment, reader)
		val edited = request("PUT", target, 200, edit, author).json()
		assertEquals(topicId, edited.path("id").stringValue())
		assertEquals("FOLLOWERS", edited.path("visibility").stringValue())
		assertEquals("수정된 기도제목", edited.path("title").stringValue())
		assertEquals("평안", edited.path("tags")[0].stringValue())
		request("PUT", "$target/settings", 200, settings, author)
		val masked = request("GET", target, 200, token = reader).json()
		assertEquals(0, masked.path("reactionCounts").size())
		assertEquals(0L, masked.path("repostCount").longValue())
		assertTrue(masked.path("saved").asBoolean())
		assertEquals("HEART", masked.path("myReaction").stringValue())
		assertEquals(topicId, request("GET", "$feed?source=LIKED", 200, token = reader).json()
			.path("items")[0].path("id").stringValue())
		assertEquals(1, request("GET", "$target/comments", 200, token = reader).json().path("items").size())
		val nextComment = comment + ("requestId" to UUID.randomUUID().toString())
		request("POST", "$target/comments", 409, nextComment, reader)
		request("PUT", "$target/settings", 200, mapOf("commentsEnabled" to true), author)
		request("POST", "$target/comments", 201, nextComment, reader)
		val following = request("GET", "$feed/following", 200, token = reader).json()
		request("DELETE", "$feed/following/${following[0].path("id").stringValue()}", 204, token = reader)
		for (source in listOf("SAVED", "REPOSTED", "LIKED")) {
			assertEquals(0, request("GET", "$feed?source=$source", 200, token = reader).json().path("items").size())
		}
		request("DELETE", target, 204, token = author)
		request("GET", target, 404, token = author)
	}

	@Test
	fun `기도 참여는 계정별로 집계하고 기도제목 공개 범위를 지킨다`() {
		fun user(nickname: String): String {
			val credentials = mapOf("email" to "${UUID.randomUUID()}@example.com", "password" to "participation-password")
			request("POST", "/auth/signup", 201, credentials + ("nickname" to nickname))
			return request("POST", "/auth/login", 200, credentials).json().path("accessToken").stringValue()
		}
		val author = user("참여기도제목주인")
		val participant = user("함께기도친구")
		val other = user("참여외부회원")
		val topic = request("POST", "/prayer-feed", 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "title" to "감사 기도", "visibility" to "FOLLOWERS",
		), author).json()
		val id = topic.path("id").stringValue()
		val target = "/prayer-feed/$id"
		val records = "/prayer-records"
		fun entry(key: String, seconds: Int) = mapOf(
			"id" to key, "title" to "감사 기도", "seconds" to seconds, "topicId" to id,
			"date" to "2026-12-09T02:00:00Z", "note" to "개인 메모", "kind" to "개인 기도",
		)

		request("GET", "$target/prayer-participants", 401)
		request("GET", "$target/prayer-participants", 404, token = other)
		request("POST", records, 404, entry("hidden-topic", 60), other)
		request("POST", "/prayer-feed/following", 204, mapOf("nickname" to "참여기도제목주인"), participant)
		request("PUT", "$target/read", 404, token = other)
		assertEquals(1L, request("PUT", "$target/open", 200, token = author).json().path("readerCount").longValue())
		repeat(2) {
			assertEquals(2L, request("PUT", "$target/open", 200, token = participant).json().path("readerCount").longValue())
		}
		val startedAt = "2026-12-09T01:57:23Z"
		repeat(2) { request("POST", records, 204, entry("linked-first", 75) + ("startedAt" to startedAt), participant) }
		val ownRecords = request("GET", records, 200, token = participant).json()
		assertEquals("참여기도제목주인", ownRecords[0].path("topicAuthor").stringValue())
		assertEquals(startedAt, ownRecords[0].path("startedAt").stringValue())
		request("POST", records, 204, entry("linked-second", 45), participant)
		request("POST", records, 204, entry("linked-author", 60), author)
		request("POST", records, 204, entry("instant-finish", 0), author)
		request("POST", records, 204, entry("unlinked", 30) - "topicId", participant)

		val answers = "$target/answers"
		val answerPhotos = List(2) { UUID.randomUUID().toString() }
		for (photo in answerPhotos) {
			jdbc.update("INSERT INTO topic_photos(photo_id,owner_id,ready) SELECT ?,author_id,TRUE FROM prayer_feed_topics WHERE id=?", photo, id)
		}
		val first = mapOf("requestId" to UUID.randomUUID().toString(), "body" to "첫 응답", "photoIds" to answerPhotos)
		request("POST", answers, 404, first, participant)
		request("POST", answers, 400, first + ("body" to " "), author)
		repeat(2) { request("POST", answers, 201, first, author) }
		request("POST", answers, 201, mapOf("requestId" to UUID.randomUUID().toString(), "body" to "두 번째 응답"), author)
		request("GET", answers, 404, token = other)
		val history = request("GET", answers, 200, token = participant).json()
		assertEquals(2, history.size())
		assertEquals("두 번째 응답", history[0].path("body").stringValue())
		fun receipts(token: String) = request("GET", "/prayer-feed/notifications", 200, token = token)
			.json().path("items").filter { it.path("kind").stringValue() == "PRAYER_ANSWER" }
		assertTrue(receipts(author).isEmpty())
		assertTrue(receipts(other).isEmpty())
		val notices = receipts(participant)
		assertEquals(2, notices.size)
		val focus = notices.last().path("answerId").stringValue()
		assertEquals(id, notices.last().path("targetId").stringValue())
		val editPath = "$answers/$focus"
		assertEquals(answerPhotos, List(2) { history[1].path("photoIds")[it].stringValue()!! })
		request("POST", answers, 400, first + ("requestId" to UUID.randomUUID().toString()), author)
		val reordered = request("PUT", editPath, 200, first + ("photoIds" to answerPhotos.reversed()), author).json()
		assertEquals(answerPhotos.reversed(), List(2) { reordered.path("photoIds")[it].stringValue()!! })
		val preserved = request("PUT", editPath, 200, mapOf("body" to "첫 응답"), author).json()
		assertEquals(answerPhotos.reversed(), List(2) { preserved.path("photoIds")[it].stringValue()!! })
		val removed = request("PUT", editPath, 200, first + ("photoIds" to emptyList<String>()), author).json()
		assertEquals(0, removed.path("photoIds").size())
		val reaction = "$answers/$focus/reaction"
		request("PUT", "$reaction/HEART", 404, token = other)
		repeat(2) {
			val heart = request("PUT", "$reaction/HEART", 200, token = participant).json()
			assertEquals(1L, heart.path("reactionCounts").path("HEART").longValue())
		}
		val changed = request("PUT", "$reaction/PRAY", 200, token = participant).json()
		assertEquals(0L, changed.path("reactionCounts").path("HEART").longValue())
		assertEquals("PRAY", changed.path("myReaction").stringValue())
		request("DELETE", reaction, 200, token = participant)
		val thread = "$target/comments?answerId=$focus"
		val message = mapOf("requestId" to UUID.randomUUID().toString(), "body" to "아멘!")
		request("POST", thread, 404, message, other)
		val comment = request("POST", thread, 201, message, participant).json()
		assertEquals(1, request("GET", thread, 200, token = author).json().path("items").size())
		assertEquals(0, request("GET", "$target/comments", 200, token = author).json().path("items").size())
		request("POST", "$target/comments", 404, mapOf(
			"requestId" to UUID.randomUUID().toString(), "body" to "답글", "parentId" to comment.path("id").stringValue(),
		), author)
		assertEquals(1L, request("GET", "$answers?focus=$focus", 200, token = author)
			.json()[0].path("commentCount").longValue())
		assertEquals("첫 응답", request("GET", "$answers?focus=$focus", 200, token = participant)
			.json()[0].path("body").stringValue())


		val feed = request("GET", "/prayer-feed?source=MINE", 200, token = author).json().path("items")[0]
		assertEquals(2L, feed.path("readerCount").longValue())
		assertEquals(2L, feed.path("prayerParticipantCount").longValue())
		assertEquals(180L, feed.path("prayerSeconds").longValue())
		val people = request("GET", "$target/prayer-participants", 200, token = author).json().path("items")
		assertEquals(2, people.size())
		val nicknames = List(people.size()) { people[it].path("nickname").stringValue() }
		assertTrue("참여기도제목주인" in nicknames && "함께기도친구" in nicknames)

		request("DELETE", "$records/linked-author", 204, token = author)
		request("POST", records, 204, entry("linked-author", 60), author)
		val updated = request("GET", target, 200, token = author).json()
		assertEquals(1L, updated.path("prayerParticipantCount").longValue())
		assertEquals(120L, updated.path("prayerSeconds").longValue())
	}

	@Test
	fun `전체 공개와 회원 프로필 팔로우는 고유 User name을 유지한다`() {
		fun user(userName: String): String {
			val credentials = mapOf("email" to "${UUID.randomUUID()}@example.com", "password" to "profile-password")
			request("POST", "/auth/signup", 201, credentials + mapOf("nickname" to userName, "name" to "공통 이름"))
			return request("POST", "/auth/login", 200, credentials).json().path("accessToken").stringValue()
		}
		val author = user("public-author")
		val reader = user("public-reader")
		val feed = "/prayer-feed"
		request("PUT", "/me/profile", 409, mapOf("userName" to "PUBLIC-AUTHOR", "name" to "공통 이름"), reader)
		request("PUT", "/me/profile", 200, mapOf("userName" to "updated-author", "name" to "공통 이름"), author)
		assertEquals("공통 이름", request("GET", "/me", 200, token = author).json().path("name").stringValue())
		val topic = request("POST", feed, 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "title" to "함께하는 기도", "visibility" to "PUBLIC",
		), author).json()
		val id = topic.path("authorId").stringValue()
		val profile = "$feed/members/$id"
		fun recommendations() = request("GET", "$feed/members/recommended", 200, token = reader).json()
		assertTrue(recommendations().any { it.path("id").stringValue() == id })
		assertFalse(recommendations().any { it.path("mine").asBoolean() })
		request("POST", feed, 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "title" to "나의 비공개 기도", "visibility" to "PRIVATE",
		), author)
		val profileTopics = request("GET", "$profile/topics", 200, token = reader).json().path("items")
		assertTrue(profileTopics.isEmpty)
		assertEquals(2, request("GET", "$profile/topics", 200, token = author).json().path("items").size())
		val image = java.io.ByteArrayOutputStream().also {
			javax.imageio.ImageIO.write(java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "PNG", it)
		}
		val update = request("PUT", "$feed/members/me/avatar", 200, mapOf(
			"png" to java.util.Base64.getEncoder().encodeToString(image.toByteArray()),
		), author).json()
		val avatar = "$profile/avatar?version=${update.path("avatarVersion").stringValue()}"
		request("GET", avatar, 401)
		assertEquals("image/png", request("GET", avatar, 200, token = reader).headers().firstValue("Content-Type").orElseThrow())
		request("DELETE", "$feed/members/me/avatar", 200, token = author)
		request("GET", avatar, 404, token = reader)
		assertEquals("updated-author", request("GET", profile, 200, token = reader).json().path("userName").stringValue())
		assertEquals(401, request("GET", profile, 401).statusCode())
		assertEquals("PUBLIC", request("GET", "$feed/${topic.path("id").stringValue()}", 200, token = reader)
			.json().path("visibility").stringValue())
		repeat(2) {
			val updated = request("PUT", "$profile/follow", 200, token = reader).json()
			assertTrue(updated.path("followed").asBoolean())
			assertEquals(1L, updated.path("followers").longValue())
		}
		val followers = request("GET", "$profile/connections?list=FOLLOWERS", 200, token = reader).json().path("items")
		assertEquals("public-reader", followers[0].path("userName").stringValue())
		val mine = request("GET", "$feed/members/me", 200, token = reader).json()
		assertEquals(1L, mine.path("following").longValue())
		assertFalse(recommendations().any { it.path("id").stringValue() == id })
		assertEquals(0L, request("DELETE", "$profile/follow", 200, token = reader).json().path("followers").longValue())
		request("PUT", "$feed/members/me/privacy", 200, mapOf("privateProfile" to true), author)
		assertFalse(recommendations().any { it.path("id").stringValue() == id })
	}

	@Test
	fun selectedFriendsVisibilityRestrictsTopicToChosenRecipients() {
		fun user(nickname: String): Pair<String, Long> {
			val credentials = mapOf("email" to "${UUID.randomUUID()}@example.com", "password" to "friends-visibility-pass")
			request("POST", "/auth/signup", 201, credentials + ("nickname" to nickname))
			val token = request("POST", "/auth/login", 200, credentials).json().path("accessToken").stringValue()
			val id = request("GET", "/prayer-feed/members/me", 200, token = token).json().path("id").stringValue().toLong()
			return token to id
		}

		val (author, authorId) = user("friends-author")
		val (chosen, chosenId) = user("friends-chosen")
		val (otherFollower, _) = user("friends-other")
		val feed = "/prayer-feed"
		request("PUT", "$feed/members/$authorId/follow", 200, token = otherFollower)

		request("POST", feed, 400, mapOf(
			"requestId" to UUID.randomUUID().toString(),
			"title" to "빈 친구 목록",
			"visibility" to "FRIENDS",
			"recipientIds" to emptyList<Long>(),
		), author)

		val created = request("POST", feed, 201, mapOf(
			"requestId" to UUID.randomUUID().toString(),
			"title" to "지정 친구 기도제목",
			"body" to "가까운 친구에게만 나누는 기도",
			"visibility" to "FRIENDS",
			"recipientIds" to listOf(chosenId),
		), author).json()
		val topicId = created.path("id").stringValue()
		assertEquals("FRIENDS", created.path("visibility").stringValue())
		assertEquals("friends-chosen", created.path("recipients").path(chosenId.toString()).stringValue())

		val chosenView = request("GET", "$feed/$topicId", 200, token = chosen).json()
		assertEquals("지정 친구 기도제목", chosenView.path("title").stringValue())
		assertTrue(chosenView.path("recipients").isEmpty)
		assertTrue(request("GET", "$feed?source=ALL", 200, token = chosen).json().path("items")
			.any { it.path("id").stringValue() == topicId })
		request("PUT", "$feed/$topicId/repost", 403, token = chosen)

		request("GET", "$feed/$topicId", 404, token = otherFollower)
		assertFalse(request("GET", "$feed?source=ALL", 200, token = otherFollower).json().path("items")
			.any { it.path("id").stringValue() == topicId })

		request("POST", "/prayer-records", 204, mapOf(
			"id" to "chosen-record", "topicId" to topicId, "seconds" to 45, "title" to "함께 기도",
			"date" to "2026-12-09T02:00:00Z", "note" to "", "kind" to "개인 기도",
		), chosen)
		request("POST", "$feed/$topicId/answers", 201, mapOf(
			"requestId" to UUID.randomUUID().toString(), "body" to "응답 소식",
		), author)
		fun hasAnswer() = request("GET", "$feed/notifications", 200, token = chosen).json().path("items")
			.any { it.path("kind").stringValue() == "PRAYER_ANSWER" }
		assertTrue(hasAnswer())
		request("PUT", "$feed/$topicId/settings", 200, mapOf("visibility" to "PRIVATE"), author)
		request("GET", "$feed/$topicId", 404, token = chosen)
		request("GET", "$feed/$topicId/answers", 404, token = chosen)
		assertFalse(hasAnswer())
	}

	private fun isAvailable(field: String, value: String): Boolean =
		request("POST", if (field == "email") "/auth/email-availability" else "/users/nickname-availability",
			200, mapOf(field to value)).json().path("available").asBoolean()

	private fun request(
		method: String,
		path: String,
		expectedStatus: Int,
		body: Map<String, Any>? = null,
		token: String? = null,
	): HttpResponse<String> {
		val builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1$path"))
		val publisher = if (body == null) {
			HttpRequest.BodyPublishers.noBody()
		} else {
			builder.header("Content-Type", "application/json")
			HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))
		}
		if (token != null) builder.header("Authorization", "Bearer $token")
		val response = client.send(builder.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString())
		assertEquals(expectedStatus, response.statusCode(), "$method $path")
		return response
	}

	private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

	companion object {
		@JvmField
		@Container
		@ServiceConnection
		val mysql = MySQLContainer(DockerImageName.parse("mysql:8.4"))

		@JvmField
		@Container
		@ServiceConnection(name = "redis")
		val redis = RedisContainer().withExposedPorts(6379)
	}

	class RedisContainer : GenericContainer<RedisContainer>(DockerImageName.parse("redis:7.4-alpine"))
}
