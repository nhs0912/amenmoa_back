package com.moa.amenmoa.api.domain.feed

import jakarta.annotation.PreDestroy
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.data.redis.connection.RedisConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.listener.ChannelTopic
import org.springframework.data.redis.listener.RedisMessageListenerContainer
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Service
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

internal data class RoomChanged(val room: Long)
private const val channel = "amenmoa:live-room:v1"

@Configuration(proxyBeanMethods = false)
@Profile("dev", "prod", "room-stream-test")
internal class RoomSubscription {
    @Bean
    fun roomListener(connection: RedisConnectionFactory, streams: RoomStreams) =
        RedisMessageListenerContainer().apply {
            setConnectionFactory(connection)
            addMessageListener({ message, _ ->
                message.body.toString(Charsets.UTF_8).toLongOrNull()?.let(streams::refresh)
            }, ChannelTopic(channel))
        }
}

internal data class RoomState(
    val roomId: String, val open: Boolean, val activeCount: Int, val waitingCount: Int,
    val hostLeft: Boolean, val ended: Boolean, val liveStartedAt: String?,
)

@Service
internal class RoomStreams(private val db: JdbcTemplate, private val redis: StringRedisTemplate) {
    private val log = LoggerFactory.getLogger(javaClass)
    private class Client(val account: Long, val subject: String, val session: String, val emitter: SseEmitter) {
        var last: RoomState? = null
    }

    private val clients = ConcurrentHashMap<Long, MutableSet<Client>>()
    private val dirty = ConcurrentHashMap.newKeySet<Long>()
    private val workers = Executors.newFixedThreadPool(4)
    private val heartbeat = Executors.newSingleThreadScheduledExecutor()
    private val busy = ConcurrentHashMap.newKeySet<Long>()

    init {
        // Redis is an invalidation hint. A fresh snapshot repairs missed messages,
        // expired presence leases and scheduled starts/ends even after a Redis outage.
        heartbeat.scheduleWithFixedDelay({ clients.keys.forEach(::refresh) }, 15, 15, TimeUnit.SECONDS)
        heartbeat.scheduleWithFixedDelay({
            dirty.forEach { room ->
                if (busy.add(room)) {
                    dirty.remove(room)
                    workers.execute {
                        try {
                            sendState(room)
                        } catch (error: Exception) {
                            log.warn("Room refresh failed: {}", error.javaClass.simpleName)
                        } finally {
                            busy.remove(room)
                        }
                    }
                }
            }
        }, 0, 200, TimeUnit.MILLISECONDS)
    }

    @TransactionalEventListener
    fun committed(change: RoomChanged) {
        refresh(change.room)
        try {
            redis.convertAndSend(channel, change.room.toString())
        } catch (error: Exception) {
            log.warn("Room broadcast unavailable: {}", error.javaClass.simpleName)
        }
    }

    fun refresh(room: Long) {
        if (clients.containsKey(room)) dirty.add(room)
    }

    fun connections(room: Long) = clients[room]?.size ?: 0

    fun connect(room: Long, viewer: Long, jwt: Jwt): SseEmitter {
        val ttl = minOf(3_600_000L, (jwt.expiresAt ?: Instant.now()).toEpochMilli() - System.currentTimeMillis())
        if (ttl <= 0 || jwt.sessionKey() == null) throw FeedFailure(org.springframework.http.HttpStatus.UNAUTHORIZED, "다시 로그인해 주세요.")
        val emitter = SseEmitter(ttl)
        val client = Client(viewer, jwt.subject!!, jwt.sessionKey()!!, emitter)
        emitter.onCompletion { remove(room, client) }
        emitter.onError { remove(room, client) }
        emitter.onTimeout { remove(room, client) }
        clients.compute(room) { _, set -> (set ?: ConcurrentHashMap.newKeySet()).apply { add(client) } }
        refresh(room)
        return emitter
    }

    private fun remove(room: Long, client: Client) {
        clients.computeIfPresent(room) { _, set ->
            set.remove(client)
            set.takeUnless { it.isEmpty() }
        }
    }

    private fun sendState(room: Long) {
        val viewers = clients[room]?.toList() ?: return
        // One shared aggregate per room. Check room permissions and session revocation
        // in batches before writing; never publish participant names or prayer text.
        val state = db.query(
            """SELECT ${PrayerCommunity.roomOpen}, r.host_left, r.ends_at <= UTC_TIMESTAMP(6),
                (SELECT COUNT(DISTINCT p.account_id) FROM prayer_room_presence p JOIN visible_accounts a ON a.id=p.account_id
                    WHERE p.room_id=r.id AND ${PrayerCommunity.activePresence}),
                (SELECT COUNT(DISTINCT p.account_id) FROM prayer_room_waiting p JOIN visible_accounts a ON a.id=p.account_id
                    WHERE p.room_id=r.id AND r.starts_at>UTC_TIMESTAMP(6) AND ${PrayerCommunity.activePresence}),
                ${PrayerCommunity.liveStartedAtSelect}
               FROM prayer_rooms r WHERE r.id=? AND r.goal_minutes IS NULL""",
            { row, _ ->
                val open = row.getBoolean(1)
                RoomState(room.toString(), open, if (open) row.getInt(4) else 0, row.getInt(5),
                    row.getBoolean(2), row.getBoolean(3),
                    row.getObject(6, LocalDateTime::class.java)?.toInstant(ZoneOffset.UTC)?.toString())
            }, room,
        ).singleOrNull()
        for (batch in viewers.chunked(200)) {
            val allowed = db.query(
                """SELECT v.id, d.subject_id, d.session_id FROM accounts v
                   JOIN device_sessions d ON d.revoked IS NULL AND (d.subject_id=v.supabase_user_id OR d.subject_id=CAST(v.id AS CHAR))
                   JOIN prayer_rooms r ON r.id=?
                   WHERE v.member_status='ACTIVE' AND v.withdrawal_requested_at IS NULL
                     AND v.id IN (${batch.joinToString { "?" }}) AND ${PrayerCommunity.roomAccessFor("v.id")}""",
                { row, _ -> Triple(row.getLong(1), row.getString(2), row.getString(3)) },
                room, *batch.map { it.account }.toTypedArray(),
            ).toSet()
            for (client in batch) {
                try {
                    if (state == null || Triple(client.account, client.subject, client.session) !in allowed) {
                        remove(room, client)
                        client.emitter.complete()
                    } else if (state == client.last) {
                        client.emitter.send(SseEmitter.event().comment("keep-alive"))
                    } else {
                        client.emitter.send(SseEmitter.event().name("room").data(state))
                        client.last = state
                        if (state.ended) {
                            remove(room, client)
                            client.emitter.complete()
                        }
                    }
                } catch (_: Exception) {
                    remove(room, client)
                }
            }
        }
    }

    @PreDestroy
    fun close() {
        heartbeat.shutdownNow()
        workers.shutdownNow()
        clients.values.forEach { set -> set.forEach { it.emitter.complete() } }
        clients.clear()
    }
}
