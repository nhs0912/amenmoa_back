package com.moa.amenmoa.api.domain.feed

import com.moa.amenmoa.api.domain.auth.service.ContactEmailDelivery
import com.moa.amenmoa.api.domain.notification.NotificationWebPush
import com.moa.amenmoa.api.domain.notification.PrayerNotifications
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

@Component
internal class LoginAlerts(
    private val db: JdbcTemplate,
    private val tx: TransactionTemplate,
    private val email: ObjectProvider<ContactEmailDelivery>,
    private val push: NotificationWebPush,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // Let the authenticated device watch supply its installation ID. Older clients
    // still trigger a warning after a grace period, even if they never open a watch.
    @Scheduled(fixedDelay = 5000)
    fun dispatch() {
        val now = System.currentTimeMillis()
        tx.executeWithoutResult {
            val ids = db.queryForList("""SELECT id FROM device_sessions WHERE alert_pending=1
                AND (installation IS NOT NULL OR registered < ?) ORDER BY id LIMIT 50 FOR UPDATE SKIP LOCKED""",
                Long::class.javaObjectType, now - 60000)
            for (id in ids) {
                db.update("UPDATE device_sessions SET alert_pending=0 WHERE id=?", id)
                val fresh = db.queryForObject("""SELECT COUNT(*) FROM device_sessions d
                    WHERE d.id=? AND d.revoked IS NULL
                    AND EXISTS (SELECT 1 FROM device_sessions o WHERE o.subject_id=d.subject_id AND o.id<d.id)
                    AND NOT EXISTS (SELECT 1 FROM device_sessions o WHERE o.subject_id=d.subject_id
                        AND o.id<d.id AND o.installation=d.installation)""", Long::class.java, id)
                if (fresh != 1L) continue
                db.update("UPDATE device_sessions SET new_login=1 WHERE id=?", id)
                db.update("INSERT INTO login_alert_delivery(device_id,target) VALUES (?, 'email')", id)
                db.update("""INSERT INTO login_alert_delivery(device_id,target)
                    SELECT d.id,s.endpoint_hash FROM device_sessions d
                    JOIN accounts a ON a.supabase_user_id=d.subject_id OR (a.supabase_user_id IS NULL AND CAST(a.id AS CHAR)=d.subject_id)
                    JOIN web_push_subscriptions s ON s.account_id=a.id
                    JOIN device_sessions o ON o.subject_id=d.subject_id AND o.session_id=s.session_id
                    WHERE d.id=? AND o.id<d.id AND o.revoked IS NULL""", id)
            }
        }
        db.query("""SELECT device_id,target,attempts FROM login_alert_delivery
            WHERE next_at<=? ORDER BY next_at LIMIT 20""",
            { r, _ -> Triple(r.getLong(1),r.getString(2),r.getInt(3)) }, now).forEach { (id,target,attempt) ->
            if (db.update("""UPDATE login_alert_delivery SET next_at=?,attempts=attempts+1
                WHERE device_id=? AND target=? AND next_at<=?""", now+60000,id,target,now) == 0) return@forEach
            try {
                send(id,target)
            } catch (_: Exception) {
                log.warn("Login alert failed for {} on attempt {}", if (target=="email") "email" else "push", attempt+1)
                if (attempt < 3) return@forEach
            }
            db.update("DELETE FROM login_alert_delivery WHERE device_id=? AND target=?",id,target)
        }
    }

    private fun send(id: Long, target: String) {
        val row = db.queryForList("""SELECT d.device,d.registered,a.preferred_language,
            COALESCE(NULLIF(TRIM(a.contact_email),''),NULLIF(TRIM(a.supabase_email),''),NULLIF(TRIM(a.email),'')) AS recipient,
            s.endpoint,s.p256dh,s.auth_secret,${PrayerNotifications.previewMode} AS preview_mode
            FROM device_sessions d JOIN accounts a ON a.supabase_user_id=d.subject_id
                OR (a.supabase_user_id IS NULL AND CAST(a.id AS CHAR)=d.subject_id)
            LEFT JOIN prayer_notification_preferences p ON p.account_id=a.id
            LEFT JOIN web_push_subscriptions s ON s.account_id=a.id AND s.endpoint_hash=?
            LEFT JOIN device_sessions o ON o.subject_id=d.subject_id AND o.session_id=s.session_id
            WHERE d.id=? AND d.revoked IS NULL AND a.withdrawal_requested_at IS NULL
            AND (?='email' OR (o.id<d.id AND o.revoked IS NULL
                AND (o.installation IS NULL OR d.installation IS NULL OR o.installation<>d.installation)))""",
            target,id,target).singleOrNull() ?: return
        val label = row["device"].toString()
        if (target == "email") {
            val address = row["recipient"] as? String ?: return
            email.getIfAvailable()?.loginAlert(address,id,label,(row["registered"] as Number).toLong(),
                row["preferred_language"] as? String)
        } else {
            push.loginAlert(row["endpoint"].toString(),row["p256dh"] as? String ?: return,
                row["auth_secret"] as? String ?: return,id,row["preview_mode"].toString(),label)
        }
    }
}
