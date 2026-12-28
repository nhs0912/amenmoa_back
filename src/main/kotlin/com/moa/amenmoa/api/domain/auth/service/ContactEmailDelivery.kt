package com.moa.amenmoa.api.domain.auth.service

import com.moa.amenmoa.api.domain.auth.exception.AccountException
import com.moa.amenmoa.api.domain.auth.exception.AccountFailure
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import java.net.http.HttpClient
import java.time.Duration

@Component
@ConditionalOnProperty(name = ["amenmoa.auth.mode"], havingValue = "supabase", matchIfMissing = true)
internal class ContactEmailDelivery(
    @Value("\${AMENMOA_RESEND_API_KEY:}") private val key: String,
    @Value("\${AMENMOA_CONTACT_EMAIL_FROM:AmenMoa <backup@notify.amenmoa.com>}") private val from: String,
) {
    private val http = RestClient.builder()
        .baseUrl("https://api.resend.com")
        .requestFactory(
            JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build())
                .apply { setReadTimeout(Duration.ofSeconds(4)) },
        ).build()

    fun loginAlert(email: String, id: Long, device: String, registered: Long, language: String?) {
        if (key.isBlank()) unavailable()
        val (title, action) = when (language?.take(2)) {
            "ko" -> "새 기기에서 로그인했어요" to "본인이 아닌가요? 기기 확인 후 로그아웃"
            "ja" -> "新しい端末からログインがありました" to "心当たりがない場合は端末を確認してログアウト"
            else -> "New device sign-in" to "Not you? Review and sign out this device"
        }
        val time = java.time.Instant.ofEpochMilli(registered)
        val link = "https://app.amenmoa.com/?loginDevice=$id"
        http.post().uri("/emails")
            .headers { it.setBearerAuth(key); it.set("Idempotency-Key", "login-$id-$registered") }
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("from" to from, "to" to listOf(email), "subject" to "AmenMoa · $title",
                "html" to """<h2>$title</h2><p>$device · $time</p><a href="$link">$action</a>"""))
            .retrieve().toBodilessEntity()
    }

    fun withdrawal(email: String, language: String?, deadline: Long, complete: Boolean, keyId: String) {
        if (key.isBlank()) unavailable()
        val time = java.time.Instant.ofEpochMilli(deadline)
        val local = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(java.time.ZoneId.of("Asia/Seoul")).format(time)
        val (title, message) = when (language?.take(2)) {
            "ko" -> if (complete) "회원 탈퇴가 완료됐어요" to "계정과 기도 데이터를 영구 삭제했어요. 이제 복구할 수 없어요."
                else "회원 탈퇴를 신청했어요" to "삭제 예정 시각은 $local (한국 시간)입니다. 그 전에 로그인해 ‘계정 살리기’를 선택하면 복구할 수 있어요. 이후에는 복구할 수 없어요."
            "ja" -> if (complete) "退会が完了しました" to "アカウントと祈りのデータを完全に削除しました。復元できません。"
                else "退会申請を受け付けました" to "$local（日本時間）までにログインし、アカウントを復元できます。期限後は復元できません。"
            else -> if (complete) "Account deleted" to "Your account and prayer data have been permanently deleted and cannot be recovered."
                else "Account deletion requested" to "Sign in and select Restore account before ${time.toString().take(16).replace('T',' ')} UTC. Deletion is permanent after this deadline."
        }
        val link = if (complete) "" else """<a href="https://app.amenmoa.com/" style="color:#166455">app.amenmoa.com →</a>"""
        http.post().uri("/emails")
            .headers { it.setBearerAuth(key); it.set("Idempotency-Key", keyId) }
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("from" to from, "to" to listOf(email), "subject" to "AmenMoa · $title",
                "html" to """<div style="background:#faf8f3;padding:24px;font:16px/1.6 sans-serif;color:#173f35">
                <div style="max-width:500px;margin:auto;background:white;border-radius:18px;padding:24px">
                <strong>AmenMoa</strong><h2>$title</h2><p>$message</p>$link</div></div>"""))
            .retrieve().toBodilessEntity()
    }

    fun send(email: String, code: String, linkToken: String) {
        if (key.isBlank()) unavailable()
        try {
            http.post().uri("/emails")
                .headers { it.setBearerAuth(key) }
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf(
                    "from" to from,
                    "to" to listOf(email),
                    "subject" to "[아멘모아 AmenMoa] 새 연락처 이메일 인증 | Confirm your new contact email",
                    "html" to """
                        <div style="padding:24px;background:#f5f7f2;font-family:Arial,sans-serif;color:#243b32">
                          <div style="max-width:520px;margin:auto;padding:28px;background:#fff;border-radius:16px">
                            <p style="font-weight:bold;color:#174c3b">아멘모아 AmenMoa</p>
                            <h2>새 연락처 이메일을 인증해 주세요</h2>
                            <p>Confirm your new contact email address</p>
                            <p><a href="https://app.amenmoa.com/#contact_email_token=$linkToken"
                              style="display:inline-block;padding:14px 24px;background:#174c3b;border-radius:10px;color:#fff;text-decoration:none;font-weight:bold">
                              이메일 인증하기 · Confirm email</a></p>
                            <p>아멘모아에 로그인한 브라우저에서 이 버튼을 눌러 주세요. 인증번호로도 완료할 수 있습니다.</p>
                            <p>Open this link in a browser where you are signed in to AmenMoa, or enter the code below.</p>
                            <p>링크와 인증번호는 10분 동안 유효합니다. Both expire in 10 minutes.</p>
                            <p style="font-size:26px;font-weight:bold;color:#174c3b;letter-spacing:4px">$code</p>
                            <p>직접 요청하지 않았다면 이 메일을 무시해 주세요.</p>
                            <p>If you did not request this change, you can ignore this email.</p>
                          </div>
                        </div>
                    """.trimIndent(),
                ))
                .retrieve().toBodilessEntity()
        } catch (_: RestClientException) {
            unavailable()
        }
    }

    private fun unavailable(): Nothing = throw AccountException(AccountFailure.CONTACT_EMAIL_DELIVERY_UNAVAILABLE)
}
