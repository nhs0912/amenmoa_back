package com.moa.amenmoa.api.domain.auth.service

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import java.text.Normalizer
import java.util.Locale

internal data class NormalizedNickname(val display: String, val key: String)

internal fun normalizeNickname(input: String): NormalizedNickname {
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

private val grapheme = Regex("\\X")
private val hiddenNicknameCharacters = Regex("[\\x{0000}-\\x{001F}\\x{007F}-\\x{009F}\\x{200B}\\x{200E}-\\x{200F}\\x{202A}-\\x{202E}\\x{2060}-\\x{206F}\\x{FEFF}]")
