package com.moa.amenmoa.api.domain.auth.service

import com.moa.amenmoa.api.domain.auth.dto.response.TokenResponse
import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import com.moa.amenmoa.api.domain.auth.repository.LoginHistoryRepository
import com.moa.amenmoa.api.domain.auth.repository.LoginOutcome
import com.moa.amenmoa.api.domain.user.entity.Account
import com.moa.amenmoa.api.domain.user.repository.AccountRepository
import jakarta.validation.Validator
import jakarta.validation.constraints.Email
import org.hibernate.exception.ConstraintViolationException
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.text.Normalizer
import java.util.Locale

@Service
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "spring")
class AccountService(
    private val accounts: AccountRepository,
    private val passwordEncoder: PasswordEncoder,
    private val validator: Validator,
    private val tokens: AuthTokens,
    private val loginHistory: LoginHistoryRepository,
) {
    // 존재하지 않는 계정도 BCrypt 비교를 한 번 수행해서 응답 시간 차이를 줄인다.
    private val unknownAccountHash = encodePassword("unused-account-password")

    fun isEmailAvailable(email: String): Boolean = !accounts.existsByEmail(normalizeEmail(email))

    fun isNicknameAvailable(nickname: String): Boolean =
        !accounts.existsByNicknameKey(normalizeNickname(nickname).key)

    @Transactional
    fun register(email: String, nickname: String, password: String): Account {
        val normalizedEmail = normalizeEmail(email)
        val normalizedNickname = normalizeNickname(nickname)
        if (!hasValidPasswordLength(password) || password.codePointCount(0, password.length) < 12) {
            throw AccountException(AccountFailure.INVALID_PASSWORD)
        }

        if (accounts.existsByEmail(normalizedEmail)) throw AccountException(AccountFailure.EMAIL_TAKEN)
        if (accounts.existsByNicknameKey(normalizedNickname.key)) {
            throw AccountException(AccountFailure.NICKNAME_TAKEN)
        }

        val account = Account(
            email = normalizedEmail,
            nickname = normalizedNickname.display,
            nicknameKey = normalizedNickname.key,
            passwordHash = encodePassword(password),
        )

        // 사전 조회 뒤 다른 요청이 가입할 수 있다. UNIQUE 제약이 마지막으로 중복을 막는다.
        // flush로 INSERT를 지금 실행하므로 트랜잭션 종료 전에 중복 응답으로 바꿀 수 있다.
        try {
            return accounts.saveAndFlush(account)
        } catch (exception: DataIntegrityViolationException) {
            val constraint = generateSequence(exception.cause) { it.cause }
                .filterIsInstance<ConstraintViolationException>()
                .firstOrNull()
                ?.constraintName
                ?.substringAfterLast('.')
            val failure = when (constraint) {
                "uk_auth_sample_users_email" -> AccountFailure.EMAIL_TAKEN
                "uk_auth_sample_users_nickname" -> AccountFailure.NICKNAME_TAKEN
                else -> throw exception
            }
            throw AccountException(failure)
        }
    }

    // 이력 INSERT는 자동 커밋되어 인증 실패 응답을 반환할 때도 유지된다.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun login(email: String, password: String): TokenResponse {
        val normalizedEmail = try {
            normalizeEmail(email)
        } catch (_: AccountException) {
            rejectLogin()
        }
        if (!hasValidPasswordLength(password)) rejectLogin()

        val account = accounts.findByEmail(normalizedEmail)
        val passwordHash = account?.passwordHash
        val matches = passwordEncoder.matches(password, passwordHash ?: unknownAccountHash)
        if (!matches || account == null || passwordHash == null) rejectLogin(account?.id)

        val response = tokens.start(account.id)
        loginHistory.record(account.id, LoginOutcome.SUCCESS)
        return response
    }

    fun findById(id: Long): Account =
        accounts.findById(id).orElseThrow { AccountException(AccountFailure.INVALID_CREDENTIALS) }

    private fun rejectLogin(accountId: Long? = null): Nothing {
        loginHistory.record(accountId, LoginOutcome.FAILURE)
        throw AccountException(AccountFailure.INVALID_CREDENTIALS)
    }

    private fun normalizeEmail(input: String): String {
        if (input.length > 512) throw AccountException(AccountFailure.INVALID_EMAIL)
        // 아멘모아는 이메일 전체의 대소문자를 구분하지 않는다.
        val email = input.trim().lowercase(Locale.ROOT)
        if (email.isEmpty() || email.length > 254 || validator.validate(EmailAddress(email)).isNotEmpty()) {
            throw AccountException(AccountFailure.INVALID_EMAIL)
        }
        return email
    }

    private fun normalizeNickname(input: String): NormalizedNickname {
        if (input.length > 255) throw AccountException(AccountFailure.INVALID_NICKNAME)
        val display = Normalizer.normalize(input.trim(), Normalizer.Form.NFC)
        val key = Normalizer.normalize(display.lowercase(Locale.ROOT), Normalizer.Form.NFC)
        if (
            display.length > 255 || key.length > 255 || hiddenNicknameCharacters.containsMatchIn(display) ||
            grapheme.findAll(display).count() !in 2..20
        ) {
            throw AccountException(AccountFailure.INVALID_NICKNAME)
        }
        return NormalizedNickname(display, key)
    }

    private fun encodePassword(password: String): String =
        checkNotNull(passwordEncoder.encode(password)) { "Password encoder returned no hash" }

    private fun hasValidPasswordLength(password: String): Boolean =
        // BCrypt 입력 제한은 글자 수가 아닌 UTF-8 바이트 수다. 비밀번호 공백은 그대로 둔다.
        password.length in 1..72 && password.toByteArray(Charsets.UTF_8).size <= 72 && !password.isBlank()

    private data class EmailAddress(@field:Email val value: String)

    private data class NormalizedNickname(val display: String, val key: String)

    private companion object {
        val grapheme = Regex("\\X")
        val hiddenNicknameCharacters = Regex("[\\x{0000}-\\x{001F}\\x{007F}-\\x{009F}\\x{200B}\\x{200E}-\\x{200F}\\x{202A}-\\x{202E}\\x{2060}-\\x{206F}\\x{FEFF}]")
    }
}
