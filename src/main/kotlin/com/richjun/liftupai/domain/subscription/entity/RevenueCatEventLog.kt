package com.richjun.liftupai.domain.subscription.entity

import jakarta.persistence.*

/**
 * 처리한 RevenueCat 웹훅 — 재전송(같은 id)을 건너뛰고, 환불·만료보다 먼저 만들어진 구매가 늦게 와도 Pro 를 되살리지 않는다.
 * TRANSFER 처럼 두 사용자에게 걸리는 이벤트는 사용자마다 한 줄.
 */
@Entity
@Table(name = "revenuecat_events", uniqueConstraints = [UniqueConstraint(name = "uk_revenuecat_events", columnNames = ["event_id", "user_id"])])
class RevenueCatEventLog(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,

    @Column(name = "event_id", nullable = false, length = 100)
    val eventId: String,

    @Column(name = "user_id", nullable = false)
    val userId: Long,

    /** 이벤트 타입. 권한을 거둔 것은 REFUND · EXPIRATION · TRANSFER_OUT */
    @Column(nullable = false, length = 40)
    val type: String,

    /** 어느 결제분인가(transaction_id → original_transaction_id → product_id) */
    @Column(name = "purchase_key", length = 255)
    val purchaseKey: String? = null,

    @Column(name = "event_at_ms", nullable = false)
    val eventAtMs: Long,
)
