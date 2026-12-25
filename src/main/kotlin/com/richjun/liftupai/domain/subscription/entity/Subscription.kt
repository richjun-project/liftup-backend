package com.richjun.liftupai.domain.subscription.entity

import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.global.time.AppTime
import jakarta.persistence.*
import java.time.LocalDateTime

@Entity
@Table(name = "subscriptions")
class Subscription(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    val user: User,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var plan: SubscriptionPlan = SubscriptionPlan.FREE,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: SubscriptionStatus = SubscriptionStatus.ACTIVE,

    @Column(nullable = false)
    var startDate: LocalDateTime = AppTime.utcNow(),

    @Column
    var expiryDate: LocalDateTime? = null,

    @Column
    var cancelledAt: LocalDateTime? = null,

    @Column
    var googlePlayOrderId: String? = null,

    @Column
    var appleTransactionId: String? = null,

    @Column
    var autoRenew: Boolean = false,

    /** 현재 이용 권한을 주는 구독의 출처(RevenueCat store). 예: APP_STORE, PLAY_STORE, PROMOTIONAL */
    @Column(length = 32)
    var store: String? = null,

    /** 결제 문제(BILLING_ISSUE) 유예 끝 — 만료일이 지나도 이때까지는 Pro */
    @Column(name = "grace_expires_at")
    var graceExpiresAt: LocalDateTime? = null,

    @Column(nullable = false)
    val createdAt: LocalDateTime = AppTime.utcNow(),

    @Column(nullable = false)
    var updatedAt: LocalDateTime = AppTime.utcNow()
) {
    /** 유예까지 친 끝 시각. null 이면 만료 없음(평생 이용권·무료) */
    fun accessEndsAt(): LocalDateTime? {
        val expiry = expiryDate ?: return null
        val grace = graceExpiresAt ?: return expiry
        return if (grace.isAfter(expiry)) grace else expiry
    }

    fun isExpired(now: LocalDateTime = AppTime.utcNow()): Boolean = accessEndsAt()?.isBefore(now) == true

    /** 지금 유료 권한이 있는가 — 만료 웹훅이 늦거나 안 와도 만료일이 지나면 아니다 */
    fun hasPaidAccess(now: LocalDateTime = AppTime.utcNow()): Boolean =
        status == SubscriptionStatus.ACTIVE && plan != SubscriptionPlan.FREE && !isExpired(now)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Subscription) return false
        return id != 0L && id == other.id
    }

    override fun hashCode(): Int = id.hashCode()
}
