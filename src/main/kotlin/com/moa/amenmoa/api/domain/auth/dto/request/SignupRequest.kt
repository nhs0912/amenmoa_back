package com.moa.amenmoa.api.domain.auth.dto.request

class SignupRequest(
    val email: String,
    val nickname: String,
    val password: String,
    val name: String? = null,
)
