package com.moa.amenmoa.api.domain.profile.repository

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

@Repository
internal class AccountProfileRepository(private val jdbc: JdbcTemplate) {

    fun update(id: Long, display: String, key: String, name: String) =
        jdbc.update(
                "UPDATE accounts SET nickname = ?, nickname_key = ?, name = ? WHERE id = ?",
                display, key, name, id,
            )

    fun updateTheme(id: Long, theme: String) =
        jdbc.update("UPDATE accounts SET preferred_theme = ? WHERE id = ?", theme, id)

    fun updateLanguage(id: Long, normalized: String) =
        jdbc.update(
            "UPDATE accounts SET preferred_language = ? WHERE id = ?",
            normalized, id,
        )

    fun exists(id: Long) = jdbc.queryForObject("SELECT COUNT(*) FROM accounts WHERE id = ?", Int::class.java, id) != 0
}
