package com.moa.amenmoa.api.domain.auth.controller

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import com.moa.amenmoa.api.domain.auth.service.SupabaseAccountService
import com.moa.amenmoa.api.domain.auth.service.normalizeNickname
import com.moa.amenmoa.api.domain.auth.service.normalizeProfileName
import com.moa.amenmoa.api.global.security.AuthMode
import com.moa.amenmoa.api.global.security.AuthModeProperties
import com.moa.amenmoa.api.global.security.CURRENT_ACCOUNT_PATH
import org.springframework.beans.factory.ObjectProvider
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

internal data class ProfileRequest(val userName: String, val name: String)
internal data class ThemeRequest(val theme: String)
internal data class LanguageRequest(val language: String)

@RestController
internal class AccountProfileController(
    private val jdbc: JdbcTemplate,
    private val auth: AuthModeProperties,
    private val supabaseAccounts: ObjectProvider<SupabaseAccountService>,
) {
    @PutMapping("$CURRENT_ACCOUNT_PATH/profile")
    fun update(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: ProfileRequest): ProfileRequest {
        val userName = normalizeNickname(request.userName)
        val name = normalizeProfileName(request.name)
        val id = resolveAccountId(jwt)
        val changed = try {
            jdbc.update(
                "UPDATE accounts SET nickname = ?, nickname_key = ?, name = ? WHERE id = ?",
                userName.display, userName.key, name, id,
            )
        } catch (_: DuplicateKeyException) {
            throw AccountException(AccountFailure.NICKNAME_TAKEN)
        }
        if (changed == 0 && jdbc.queryForObject("SELECT COUNT(*) FROM accounts WHERE id = ?", Int::class.java, id) == 0) {
            throw ResponseStatusException(HttpStatus.UNAUTHORIZED)
        }
        return ProfileRequest(userName.display, name)
    }

    @PutMapping("$CURRENT_ACCOUNT_PATH/theme")
    fun updateTheme(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: ThemeRequest): ThemeRequest {
        if (request.theme !in setOf("system", "dark", "light")) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported theme")
        }
        jdbc.update("UPDATE accounts SET preferred_theme = ? WHERE id = ?", request.theme, resolveAccountId(jwt))
        return request
    }

    @PutMapping("$CURRENT_ACCOUNT_PATH/language")
    fun updateLanguage(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: LanguageRequest): LanguageRequest {
        val normalized = request.language.trim().lowercase()
        if (normalized !in SUPPORTED_LANGUAGES) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported language")
        }
        val id = resolveAccountId(jwt)
        val changed = jdbc.update(
            "UPDATE accounts SET preferred_language = ? WHERE id = ?",
            normalized, id,
        )
        if (changed == 0 && jdbc.queryForObject("SELECT COUNT(*) FROM accounts WHERE id = ?", Int::class.java, id) == 0) {
            throw ResponseStatusException(HttpStatus.UNAUTHORIZED)
        }
        return LanguageRequest(normalized)
    }

    private fun resolveAccountId(jwt: Jwt): Long = when (auth.mode) {
        AuthMode.SUPABASE -> supabaseAccounts.getObject().resolve(jwt).id
        AuthMode.SPRING -> jwt.subject?.toLongOrNull()
            ?: throw ResponseStatusException(HttpStatus.UNAUTHORIZED)
    }

    private companion object {
        val SUPPORTED_LANGUAGES = setOf("ko", "en", "ja")
    }
}
