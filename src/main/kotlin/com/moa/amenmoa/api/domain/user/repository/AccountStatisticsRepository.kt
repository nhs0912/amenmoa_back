package com.moa.amenmoa.api.domain.user.repository

import com.moa.amenmoa.api.domain.user.entity.QAccount
import com.querydsl.jpa.impl.JPAQueryFactory
import jakarta.persistence.EntityManager
import java.time.Instant
import org.springframework.stereotype.Repository

@Repository
internal class AccountStatisticsRepository(entityManager: EntityManager) {
    private val queries = JPAQueryFactory(entityManager)

    fun activeCount(createdSince: Instant? = null): Long {
        val account = QAccount.account
        return queries.select(account.id.count())
            .from(account)
            .where(account.withdrawalRequestedAt.isNull, createdSince?.let { account.createdAt.goe(it) })
            .fetchOne() ?: 0L
    }
}
