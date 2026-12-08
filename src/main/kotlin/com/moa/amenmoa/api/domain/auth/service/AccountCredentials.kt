package com.moa.amenmoa.api.domain.auth.service

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import jakarta.validation.Validator
import jakarta.validation.constraints.Email
import org.springframework.stereotype.Component
import java.util.Locale

@Component
class AccountCredentials(private val validator: Validator) {
    fun normalizeEmail(input: String): String {
        if (input.length > 512) throw AccountException(AccountFailure.INVALID_EMAIL)
        val email = input.trim().lowercase(Locale.ROOT)
        if (email.isEmpty() || email.length > 254 || validator.validate(EmailAddress(email)).isNotEmpty()) {
            throw AccountException(AccountFailure.INVALID_EMAIL)
        }
        return email
    }

    private data class EmailAddress(@field:Email val value: String)
}

internal fun requireNewPassword(password: String) {
    if (!hasValidPasswordLength(password) || password.codePointCount(0, password.length) < 12) {
        throw AccountException(AccountFailure.INVALID_PASSWORD)
    }
}

internal fun hasValidPasswordLength(password: String): Boolean =
    // BCrypt 입력 제한은 글자 수가 아닌 UTF-8 바이트 수다. 비밀번호 공백은 그대로 둔다.
    password.length in 1..72 && password.toByteArray(Charsets.UTF_8).size <= 72 && !password.isBlank()
