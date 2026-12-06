package com.moa.amenmoa.api.domain.auth.dto.response

// 기본 toString()에서 토큰 원문이 드러나지 않도록 일반 class로 선언한다.
class TokenResponse(
    val accessToken: String,
    val refreshToken: String,
    val expiresIn: Long,
) {
    val tokenType = "Bearer"
}
