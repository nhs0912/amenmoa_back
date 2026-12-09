package com.moa.amenmoa.api.domain.auth.service

import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException

internal fun normalizeProfileName(value: String): String {
    val name = value.trim()
    if (name.isEmpty() || name.length > 80 || name.any(Char::isISOControl)) {
        throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Name은 1~80자로 입력해 주세요.")
    }
    return name
}
