package com.moa.amenmoa.api.domain.guest.service

import com.moa.amenmoa.api.domain.guest.dto.GuestFinish
import com.moa.amenmoa.api.domain.guest.dto.GuestStart
import com.moa.amenmoa.api.domain.guest.repository.GuestPrayerRepository
import com.moa.amenmoa.api.domain.guest.repository.GuestTopic
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException

@Service
internal class GuestPrayerService(private val repository: GuestPrayerRepository) {
    fun topic(token: String, lock: Boolean = false): GuestTopic {
        if (!token.matches(Regex("[A-F0-9]{32}"))) throw ResponseStatusException(HttpStatus.NOT_FOUND)
        return repository.topic(token, lock)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
    }

    @Transactional
    fun start(token: String, input: GuestStart): Map<String, String> {
        val id = topic(token, true).id
        val session = UUID.randomUUID().toString()
        repository.start(id, input.guest, session)
        return mapOf("session" to session)
    }

    @Transactional
    fun finish(token: String, input: GuestFinish): Map<String, Int> {
        val id = topic(token, true).id
        if (input.seconds !in 1..14400) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val seconds = repository.finish(id, input.guest, input.session, input.seconds, input.visitor) ?: throw ResponseStatusException(HttpStatus.CONFLICT)
        return mapOf("seconds" to seconds.toInt())
    }
}
