package com.moa.amenmoa.api.domain.feed

import com.moa.amenmoa.api.domain.prayer.PrayerTopics
import java.io.InputStream
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.*

internal enum class PhotoVariant(val side: Int) { THUMB(320), FEED(1080), FULL(2048) }

// Called inside the topic or answer write transaction. Detached objects are never reusable.
internal fun JdbcTemplate.attachPhotos(owner: Long, target: Long, photos: List<UUID>, answer: Boolean = false) {
    val column = if (answer) "answer_id" else "topic_id"
    fun invalid(): Nothing = throw FeedFailure(HttpStatus.BAD_REQUEST, "사진을 다시 선택해 주세요.")
    if (photos.size > 10 || photos.distinct().size != photos.size) invalid()
    update("UPDATE topic_photos SET position=NULL WHERE $column=?", target)
    photos.forEachIndexed { i, photo ->
        val count = update(
            """UPDATE topic_photos SET $column=?, position=?
               WHERE photo_id=? AND owner_id=? AND ready AND
               ($column=? OR (topic_id IS NULL AND answer_id IS NULL AND position IS NULL AND created_at > NOW() - INTERVAL 24 HOUR))""",
            target, i, photo.toString(), owner, target)
        if (count != 1) invalid()
    }
    update("UPDATE topic_photos SET $column=NULL,position=-1 WHERE $column=? AND position IS NULL", target)
}

@RestController
@RequestMapping(PRAYER_FEED_PATH)
internal class TopicPhotos(
    private val accounts: PrayerFeedAccountResolver,
    private val topics: PrayerTopics,
    private val jdbc: JdbcTemplate,
    private val objects: AvatarObjects?,
) {
    private fun storage() = objects ?: throw FeedFailure(HttpStatus.SERVICE_UNAVAILABLE, "사진을 저장하지 못했어요.")

    @PostMapping("/photos", consumes = [MediaType.IMAGE_PNG_VALUE])
    fun upload(@AuthenticationPrincipal jwt: Jwt, input: InputStream): Map<String,String> {
        val owner = accounts.resolve(jwt)
        val bytes = input.readNBytes(10485761)
        if (bytes.size > 10485760) throw FeedFailure(HttpStatus.PAYLOAD_TOO_LARGE, "10MB 이하의 사진을 선택해 주세요.")
        return mapOf("id" to storage().stage(owner, bytes))
    }

    @GetMapping("/{topic}/photos/{photo}")
    fun read(@AuthenticationPrincipal jwt: Jwt, @PathVariable topic: Long, @PathVariable photo: UUID,
             @RequestParam size: PhotoVariant): ResponseEntity<ByteArray> {
        val viewer = accounts.resolve(jwt)
        topics.requireReadable(viewer, topic)
        val found = jdbc.queryForList(
            """SELECT p.photo_id FROM topic_photos p
               LEFT JOIN prayer_topic_answers a ON a.id=p.answer_id
               JOIN prayer_feed_topics t ON t.id=COALESCE(p.topic_id,a.topic_id)
               WHERE t.id=? AND p.photo_id=? AND p.ready AND t.reported_at IS NULL
               AND NOT EXISTS (SELECT 1 FROM hidden_topics WHERE viewer_id=? AND topic_id=t.id)""",
            topic, photo.toString(), viewer)
        if (found.isEmpty()) throw FeedFailure(HttpStatus.NOT_FOUND, "사진을 읽지 못했어요.")
        return ResponseEntity.ok().header("Cache-Control", "private, no-store")
            .header("X-Robots-Tag", "noindex, noimageindex")
            .contentType(MediaType.IMAGE_JPEG).body(storage().photo(photo.toString(), size))
    }
}
