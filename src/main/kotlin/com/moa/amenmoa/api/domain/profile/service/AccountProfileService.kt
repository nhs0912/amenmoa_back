package com.moa.amenmoa.api.domain.profile.service

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import com.moa.amenmoa.api.domain.auth.service.SupabaseAccountService
import com.moa.amenmoa.api.domain.auth.service.normalizeNickname
import com.moa.amenmoa.api.domain.auth.service.normalizeProfileName
import com.moa.amenmoa.api.domain.profile.dto.LanguageRequest
import com.moa.amenmoa.api.domain.profile.dto.ProfileRequest
import com.moa.amenmoa.api.domain.profile.dto.ThemeRequest
import com.moa.amenmoa.api.domain.profile.repository.AccountProfileRepository
import com.moa.amenmoa.api.global.security.AuthMode
import com.moa.amenmoa.api.global.security.AuthModeProperties
import org.springframework.beans.factory.ObjectProvider
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException

@Service
internal class AccountProfileService(
    private val repository: AccountProfileRepository,
    private val auth: AuthModeProperties,
    private val supabaseAccounts: ObjectProvider<SupabaseAccountService>,
) {
    fun update(jwt: Jwt, request: ProfileRequest): ProfileRequest {
        val userName = normalizeNickname(request.userName)
        val name = normalizeProfileName(request.name)
        val id = resolveAccountId(jwt)
        val changed = try {
            repository.update(id, userName.display, userName.key, name)
        } catch (_: DuplicateKeyException) {
            throw AccountException(AccountFailure.NICKNAME_TAKEN)
        }
        if (changed == 0 && !repository.exists(id)) {
            throw ResponseStatusException(HttpStatus.UNAUTHORIZED)
        }
        return ProfileRequest(userName.display, name)
    }

    fun updateTheme(jwt: Jwt, request: ThemeRequest): ThemeRequest {
        if (request.theme !in setOf("system", "dark", "light")) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported theme")
        }
        repository.updateTheme(resolveAccountId(jwt), request.theme)
        return request
    }

    fun updateLanguage(jwt: Jwt, request: LanguageRequest): LanguageRequest {
        val normalized = request.language.trim().lowercase()
        if (normalized !in SUPPORTED_LANGUAGES) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported language")
        }
        val id = resolveAccountId(jwt)
        val changed = repository.updateLanguage(id, normalized)
        if (changed == 0 && !repository.exists(id)) {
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
