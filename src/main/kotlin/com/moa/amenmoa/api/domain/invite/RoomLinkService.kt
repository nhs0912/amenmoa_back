package com.moa.amenmoa.api.domain.invite

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException

@Service
internal class RoomLinkService(private val links: RoomLinkRepository) {
    private val random = SecureRandom()
    private val format = Regex("[A-Za-z0-9_-]{43}")

    private fun missing(): Nothing = throw ResponseStatusException(HttpStatus.NOT_FOUND)

    private fun hash(token: String): ByteArray {
        if (!format.matches(token)) missing()
        return MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
    }

    @Transactional
    fun issue(room: Long, owner: Long): String {
        if (links.lockPublicRoom(room) != owner) missing()
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        links.revoke(room)
        links.issue(room, hash(token))
        return "https://www.amenmoa.com/invite/$token"
    }

    @Transactional
    fun revoke(room: Long, owner: Long) {
        if (links.lockPublicRoom(room) != owner) missing()
        links.revoke(room)
    }

    fun preview(token: String) = links.preview(hash(token)) ?: missing()

    @Transactional
    fun accept(token: String, viewer: Long): Long {
        val digest = hash(token)
        val room = links.find(digest) ?: missing()
        // Follow the same lock order as rotation and room edits, then recheck the token.
        links.lockPublicRoom(room) ?: missing()
        if (links.find(digest, lock = true) != room) missing()
        val visitors = links.visitors(room)
        if (viewer !in visitors) {
            if (visitors.size >= 100) missing()
            links.record(room, viewer)
        }
        return room
    }
}
