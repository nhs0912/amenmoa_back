package com.moa.amenmoa.api.domain.profile.repository

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

@Repository
internal class SharedRegionRepository(private val jdbc: JdbcTemplate) {

    fun read(id: Long) =
        jdbc.queryForObject("SELECT admin_shared_region FROM accounts WHERE id = ?",
            String::class.java, id).orEmpty()

    fun save(id: Long, value: String) =
        jdbc.update("UPDATE accounts SET admin_shared_region = ? WHERE id = ?", value.ifEmpty { null }, id)
}
