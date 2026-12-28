package com.moa.amenmoa.api.domain.user.entity

import com.fasterxml.jackson.annotation.JsonIgnore
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

/** MySQL에 저장하는 회원 정보. API에서는 필요한 필드만 별도 DTO로 반환한다. */
@Entity
@Table(name = "accounts")
class Account(
    @Column(length = 254)
    val email: String?,

    @Column(nullable = false, length = 255)
    val nickname: String,

    @Column(name = "nickname_key", length = 255)
    val nicknameKey: String?,

    // @get:은 Jackson이 참조하는 getter에 애너테이션을 적용한다.
    @get:JsonIgnore
    @Column(name = "password_hash", length = 60)
    val passwordHash: String?,

    @Column(name = "supabase_user_id", length = 36)
    val supabaseUserId: String? = null,

    @Column(length = 80)
    val name: String? = null,

    @Column(name = "contact_email", length = 254)
    val contactEmail: String? = null,

    @Column(name = "preferred_theme", length = 8)
    val preferredTheme: String? = null,

    @Column(name = "preferred_language", length = 8)
    val preferredLanguage: String? = null,

    @Column(name = "withdrawal_requested_at")
    val withdrawalRequestedAt: Instant? = null,

    @get:JsonIgnore
    @Column(name = "member_status", length = 16, insertable = false, updatable = false)
    val memberStatus: String = "ACTIVE",

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long = 0
        // JPA가 생성한 ID를 사용하고 외부 코드에서는 읽기만 허용한다.
        protected set
}
