package com.moa.amenmoa.api.domain.auth.dto.response

data class AccountResponse(
    val id: Long,
    val email: String?,
    val nickname: String,
    val supabaseUserId: String? = null,
    val nicknameRegistered: Boolean = true,
    val name: String? = null,
    val contactEmail: String? = null,
    val preferredTheme: String? = null,
    val preferredLanguage: String? = null,
)
