package com.richjun.liftupai.domain.subscription.repository

import com.richjun.liftupai.domain.subscription.entity.RevenueCatEventLog
import org.springframework.data.jpa.repository.JpaRepository

interface RevenueCatEventLogRepository : JpaRepository<RevenueCatEventLog, Long> {
    fun existsByEventId(eventId: String): Boolean

    fun findByUserIdAndTypeInAndEventAtMsGreaterThan(userId: Long, types: Collection<String>, eventAtMs: Long): List<RevenueCatEventLog>
}
