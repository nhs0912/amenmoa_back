package com.moa.amenmoa.api.domain.user.repository

import com.moa.amenmoa.api.domain.user.entity.Account
import org.springframework.data.jpa.repository.JpaRepository

interface AccountRepository : JpaRepository<Account, Long> {
    // Spring Data JPA가 메서드 이름을 보고 쿼리를 생성한다.
    fun existsByEmail(email: String): Boolean
    fun existsByNicknameKey(nicknameKey: String): Boolean

    // Account?는 해당 이메일로 조회된 계정이 없을 때 null을 반환할 수 있다는 뜻이다.
    fun findByEmail(email: String): Account?
    fun findByNicknameKey(nicknameKey: String): Account?
    fun findBySupabaseUserId(supabaseUserId: String): Account?
}
