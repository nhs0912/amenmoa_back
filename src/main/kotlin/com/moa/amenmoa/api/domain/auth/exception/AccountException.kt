package com.moa.amenmoa.api.domain.auth.exception

enum class AccountFailure {
    INVALID_EMAIL,
    INVALID_NICKNAME,
    INVALID_PASSWORD,
    EMAIL_TAKEN,
    NICKNAME_TAKEN,
    INVALID_CREDENTIALS,
}

class AccountException(val failure: AccountFailure) : RuntimeException(failure.name)
