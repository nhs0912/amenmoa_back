package com.moa.amenmoa.api.domain.auth.exception

enum class AccountFailure(val defaultMessage: String) {
    INVALID_EMAIL("이메일 주소를 확인해 주세요."),
    INVALID_CONTACT_EMAIL_CODE("인증번호가 올바르지 않거나 만료됐어요."),
    CONTACT_EMAIL_RATE_LIMITED("잠시 후 인증 메일을 다시 요청해 주세요."),
    CONTACT_EMAIL_DELIVERY_UNAVAILABLE("인증 메일을 발송하지 못했어요. 잠시 후 다시 시도해 주세요."),
    INVALID_NICKNAME("닉네임은 2~20자로 입력해 주세요."),
    INVALID_PASSWORD("비밀번호 형식을 확인해 주세요."),
    EMAIL_TAKEN("이미 사용 중인 이메일이에요."),
    ACCOUNT_WITHDRAWAL_PENDING("탈퇴 처리 대기 중인 계정이에요."),
    ACCOUNT_WITHDRAWAL_UNAVAILABLE("탈퇴 요청을 처리하지 못했어요. 잠시 후 다시 시도해 주세요."),
    NICKNAME_TAKEN("이미 사용 중인 닉네임이에요."),
    INVALID_CREDENTIALS("이메일 또는 비밀번호를 확인해 주세요."),
    EMAIL_NOT_CONFIRMED("이메일 인증을 먼저 완료해 주세요."),
    LOGIN_RATE_LIMITED("로그인 시도가 많아요. 잠시 후 다시 시도해 주세요."),
    SUPABASE_LOGIN_UNAVAILABLE("로그인 서버에 연결하지 못했어요. 잠시 후 다시 시도해 주세요."),
    USE_EMAIL_PASSWORD_SIGN_IN("이메일과 비밀번호로 로그인해 주세요."),
    SUPABASE_MFA_ENABLED("다단계 인증이 활성화된 계정이에요."),
    SUPABASE_REAUTHENTICATION_REQUIRED("다시 로그인한 뒤 진행해 주세요."),
    SUPABASE_VERIFIED_EMAIL_REQUIRED("인증된 이메일이 필요해요."),
    SPRING_PASSWORD_UNAVAILABLE("비밀번호를 저장하지 못했어요. 잠시 후 다시 시도해 주세요."),
}

class AccountException(val failure: AccountFailure) : RuntimeException(failure.name)
