package com.moa.amenmoa.api.domain.auth.exception

import com.moa.amenmoa.api.domain.feed.FeedFailure
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AuthExceptionHandlerTests {
    private val handler = AuthExceptionHandler()

    @Test
    fun `account exceptions include both error code and user message`() {
        val response = handler.accountError(AccountException(AccountFailure.NICKNAME_TAKEN))
        assertEquals(HttpStatus.CONFLICT, response.statusCode)
        val body = assertNotNull(response.body)
        assertEquals("NICKNAME_TAKEN", body.code)
        assertEquals("이미 사용 중인 닉네임이에요.", body.message)
    }

    @Test
    fun `feed failures include default or explicit error code alongside message`() {
        val notFound = handler.feedError(FeedFailure(HttpStatus.NOT_FOUND, "기도제목을 찾을 수 없어요."))
        assertEquals(HttpStatus.NOT_FOUND, notFound.statusCode)
        assertEquals("RESOURCE_NOT_FOUND", notFound.body?.code)
        assertEquals("기도제목을 찾을 수 없어요.", notFound.body?.message)

        val incomplete = handler.feedError(
            FeedFailure(HttpStatus.FORBIDDEN, "먼저 닉네임을 설정해 주세요.", code = "PROFILE_INCOMPLETE"),
        )
        assertEquals(HttpStatus.FORBIDDEN, incomplete.statusCode)
        assertEquals("PROFILE_INCOMPLETE", incomplete.body?.code)
        assertEquals("먼저 닉네임을 설정해 주세요.", incomplete.body?.message)
    }

    @Test
    fun `response status exceptions map to consistent code and optional reason`() {
        val badRequest = handler.responseStatus(ResponseStatusException(HttpStatus.BAD_REQUEST, "기도 제목을 확인해 주세요."))
        assertEquals(HttpStatus.BAD_REQUEST, badRequest.statusCode)
        assertEquals("INVALID_REQUEST", badRequest.body?.code)
        assertEquals("기도 제목을 확인해 주세요.", badRequest.body?.message)

        val unauthorized = handler.responseStatus(ResponseStatusException(HttpStatus.UNAUTHORIZED))
        assertEquals(HttpStatus.UNAUTHORIZED, unauthorized.statusCode)
        assertEquals("UNAUTHENTICATED", unauthorized.body?.code)
        assertNull(unauthorized.body?.message)
    }
}
