package com.richjun.liftupai.domain.subscription.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.richjun.liftupai.domain.analytics.AppEvent
import com.richjun.liftupai.domain.analytics.AppEventRepository
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.auth.repository.UserRepository
import com.richjun.liftupai.domain.subscription.dto.RevenueCatEvent
import com.richjun.liftupai.domain.subscription.dto.RevenueCatWebhookEvent
import com.richjun.liftupai.domain.subscription.entity.*
import com.richjun.liftupai.domain.subscription.repository.PaymentHistoryRepository
import com.richjun.liftupai.domain.subscription.repository.RevenueCatEventLogRepository
import com.richjun.liftupai.domain.subscription.repository.SubscriptionRepository
import com.richjun.liftupai.global.time.AppTime
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

@Service
@Transactional
class RevenueCatWebhookService(
    private val userRepository: UserRepository,
    private val subscriptionRepository: SubscriptionRepository,
    private val paymentHistoryRepository: PaymentHistoryRepository,
    private val appEventRepository: AppEventRepository,
    private val eventLogRepository: RevenueCatEventLogRepository,
    @Value("\${revenuecat.webhook-secret:}")
    private val webhookSecret: String
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun validateAuthorization(authHeader: String?): Boolean {
        if (webhookSecret.isBlank()) {
            log.warn("[RevenueCat] Webhook secret not configured — rejecting request for security")
            return false
        }
        return authHeader == "Bearer $webhookSecret"
    }

    fun handleWebhookEvent(webhookEvent: RevenueCatWebhookEvent) {
        val event = webhookEvent.event ?: run {
            log.warn("[RevenueCat] Webhook received with null event")
            return
        }

        log.info("[RevenueCat] Webhook event: type=${event.type}, appUserId=${event.appUserId}, product=${event.productId}")

        if (event.id != null && eventLogRepository.existsByEventId(event.id)) {
            log.info("[RevenueCat] Event ${event.id} already handled — skipping")
            return
        }
        if (event.type in GRANT_TYPES && isStaleGrant(event)) {
            log.warn("[RevenueCat] Ignoring ${event.type} for user ${event.appUserId} — access was revoked after this event was created")
            return
        }

        when (event.type) {
            "INITIAL_PURCHASE", "NON_RENEWING_PURCHASE" -> handlePurchase(event)
            "RENEWAL" -> handleRenewal(event)
            "CANCELLATION" -> handleCancellation(event)
            "UNCANCELLATION" -> handleUncancellation(event)
            "EXPIRATION" -> handleExpiration(event)
            "BILLING_ISSUE" -> handleBillingIssue(event)
            "PRODUCT_CHANGE" -> handleProductChange(event)
            "TRANSFER" -> handleTransfer(event)
            "TEST" -> log.info("[RevenueCat] ✅ TEST webhook received — appUserId=${event.appUserId}, product=${event.productId}")
            else -> log.info("[RevenueCat] Unhandled event type: ${event.type}")
        }
        recordEvent(event)
        recordAdAttribution(event)
    }

    /** 이 구매/갱신이 만들어진 뒤에 환불·만료(같은 결제분)나 양도(그 사용자 전부)가 있었나 */
    private fun isStaleGrant(event: RevenueCatEvent): Boolean {
        val userId = event.appUserId?.toLongOrNull() ?: return false
        val createdAt = event.eventTimestampMs ?: return false
        return eventLogRepository.findByUserIdAndTypeInAndEventAtMsGreaterThan(userId, REVOKE_TYPES, createdAt)
            .any { it.type == TRANSFER_OUT || it.purchaseKey == purchaseKey(event) }
    }

    private fun purchaseKey(event: RevenueCatEvent): String? =
        (event.transactionId ?: event.originalTransactionId ?: event.productId)?.take(255)

    private fun recordEvent(event: RevenueCatEvent) {
        val eventId = event.id?.take(100) ?: return
        val rows = if (event.type == "TRANSFER") {
            val from = userIds(event.transferredFrom)
            from.map { it to TRANSFER_OUT } + (userIds(event.transferredTo) - from.toSet()).map { it to "TRANSFER" }
        } else {
            listOfNotNull(event.appUserId?.toLongOrNull()?.let { it to if (isRefund(event)) REFUND else event.type.take(40) })
        }
        rows.forEach { (userId, type) ->
            eventLogRepository.save(
                RevenueCatEventLog(
                    eventId = eventId,
                    userId = userId,
                    type = type,
                    purchaseKey = purchaseKey(event),
                    eventAtMs = event.eventTimestampMs ?: System.currentTimeMillis(),
                )
            )
        }
    }

    private fun userIds(appUserIds: List<String>?): List<Long> =
        appUserIds.orEmpty().mapNotNull { it.toLongOrNull() }.distinct()

    /** RevenueCat에는 REFUND 이벤트 타입이 없다. 환불은 CANCELLATION + cancel_reason=CUSTOMER_SUPPORT로 온다. */
    private fun isRefund(event: RevenueCatEvent): Boolean =
        event.type == "CANCELLATION" && event.cancelReason?.uppercase() in setOf("CUSTOMER_SUPPORT", "REFUND")

    /**
     * 광고 귀속(2026-11-07): 앱 1.1.38 부터 RevenueCat 이 AdServices 토큰으로 Apple Search Ads 귀속을 받아
     * 예약 속성($mediaSource·$campaign·$adGroup·$keyword)으로 웹훅에 싣는다. 이걸 버리면 광고 테스트에서
     * "어느 체험·결제가 광고에서 왔나"를 우리 DB 로 볼 수 없다 → 귀속이 있는 이벤트마다 app_events 에
     * store_ad_attribution 한 줄(event_type 포함). 귀속 없는 이벤트는 남기지 않는다.
     * 구독 처리를 막으면 안 되므로 값은 컬럼 한도 안으로 자르고 예외는 삼킨다.
     */
    private fun recordAdAttribution(event: RevenueCatEvent) {
        try {
            val row = adAttribution(event) ?: return
            appEventRepository.save(row)
            log.info("[RevenueCat] Ad attribution user=${row.userId} type=${event.type} params=${row.params}")
        } catch (e: Exception) {
            log.warn("[RevenueCat] Failed to record ad attribution: ${e.message}")
        }
    }

    internal fun adAttribution(event: RevenueCatEvent): AppEvent? {
        val attrs = event.subscriberAttributes ?: return null
        fun attr(key: String) = attrs[key]?.value?.trim()?.takeIf { it.isNotEmpty() }?.take(ATTR_MAX)
        val media = attr("\$mediaSource") ?: return null
        val userId = event.appUserId?.toLongOrNull() ?: return null
        val params = linkedMapOf(
            "media_source" to media,
            "campaign" to attr("\$campaign"),
            "ad_group" to attr("\$adGroup"),
            "keyword" to attr("\$keyword"),
            "event_type" to event.type.take(40),
            "period_type" to event.periodType?.take(20),
            "product_id" to event.productId?.take(ATTR_MAX),
            "store" to event.store?.take(20),
            "event_id" to event.id?.take(ATTR_MAX),
        ).filterValues { it != null }
        return AppEvent(
            userId = userId,
            name = AD_ATTRIBUTION_EVENT,
            params = JSON.writeValueAsString(params),
            platform = when (event.store) {
                "APP_STORE", "MAC_APP_STORE" -> "ios"
                "PLAY_STORE" -> "android"
                else -> null
            },
            occurredAt = msToLocalDateTime(event.eventTimestampMs),
        )
    }

    // === 이벤트 핸들러 ===

    private fun handlePurchase(event: RevenueCatEvent) {
        val userId = parseUserId(event.appUserId) ?: return
        val user = findUser(userId) ?: return
        val subscription = findOrCreateSubscription(user)

        // 여러 구독이 겹칠 수 있다(스토어 구독 + promotional 평생 이용권).
        // 이용 기간이 더 긴(같거나) 쪽이 "대표 구독"이 되고, 만료일·출처·자동갱신은 대표 구독을 따른다.
        // 짧은 구독 이벤트가 긴 구독의 만료일/출처/자동갱신을 덮어쓰면 안 된다.
        val takesOver = takesOverAccess(subscription, event)
        subscription.plan = SubscriptionPlan.PRO
        subscription.status = SubscriptionStatus.ACTIVE
        if (takesOver) {
            subscription.startDate = msToLocalDateTime(event.purchasedAtMs) ?: AppTime.utcNow()
            subscription.expiryDate = if (isLifetime(event)) null else msToLocalDateTime(event.expirationAtMs)
            subscription.store = storeLabel(event) ?: subscription.store
            subscription.autoRenew = !isNonRenewing(event) && !isPrepaid(event)
            subscription.graceExpiresAt = null
        }
        subscription.updatedAt = AppTime.utcNow()

        subscriptionRepository.save(subscription)
        savePaymentHistory(user, subscription, event, PaymentStatus.SUCCESS)
        log.info("[RevenueCat] Purchase activated for user $userId, product=${event.productId}")
    }

    private fun handleRenewal(event: RevenueCatEvent) {
        val userId = parseUserId(event.appUserId) ?: return

        // 양도(TRANSFER)로 받은 사용자처럼 행이 아직 없어도 갱신 결제는 권한을 연다
        val subscription = subscriptionRepository.findByUser_Id(userId).orElse(null)
            ?: findUser(userId)?.let { findOrCreateSubscription(it) }
            ?: return

        // handlePurchase 와 같은 대표 구독 규칙
        val takesOver = takesOverAccess(subscription, event)
        subscription.plan = SubscriptionPlan.PRO
        subscription.status = SubscriptionStatus.ACTIVE
        if (takesOver) {
            subscription.expiryDate = msToLocalDateTime(event.expirationAtMs) ?: subscription.expiryDate
            subscription.store = storeLabel(event) ?: subscription.store
            subscription.autoRenew = !isPrepaid(event)
            subscription.graceExpiresAt = null
        }
        subscription.updatedAt = AppTime.utcNow()
        subscriptionRepository.save(subscription)

        findUser(userId)?.let { user ->
            savePaymentHistory(user, subscription, event, PaymentStatus.SUCCESS)
        }
        log.info("[RevenueCat] Renewal for user $userId, newExpiry=${subscription.expiryDate}")
    }

    private fun handleCancellation(event: RevenueCatEvent) {
        val userId = parseUserId(event.appUserId) ?: return

        // 환불을 구분하지 않으면 환불된 사용자가 원래 만료일까지 PRO를 그대로 쓰게 된다.
        val isRefund = isRefund(event)

        subscriptionRepository.findByUser_Id(userId).ifPresent { subscription ->
            // 해지·환불 이벤트는 개별 구독 단위로 온다. 더 긴 다른 구독(예: promotional 평생 이용권)이
            // 대표 구독이면 그 권한은 그대로 둔다 — 예전엔 월간 구독 환불이 평생 이용권까지 즉시 회수했다.
            if (longerAccessRemains(subscription, event)) {
                log.info(
                    "[RevenueCat] Ignoring ${if (isRefund) "refund" else "cancellation"} for user $userId — " +
                        "a longer subscription remains (store=${subscription.store}, expiry=${subscription.expiryDate})"
                )
                return@ifPresent
            }
            subscription.autoRenew = false
            subscription.cancelledAt = AppTime.utcNow()
            subscription.updatedAt = AppTime.utcNow()
            if (isRefund) {
                subscription.status = SubscriptionStatus.EXPIRED
                subscription.plan = SubscriptionPlan.FREE
                subscription.expiryDate = AppTime.utcNow()
                subscription.graceExpiresAt = null
            }
            subscriptionRepository.save(subscription)
            if (isRefund) {
                log.info("[RevenueCat] Refund for user $userId — access revoked immediately")
            } else {
                log.info("[RevenueCat] Cancellation for user $userId, access until ${subscription.expiryDate}")
            }
        }
    }

    private fun handleUncancellation(event: RevenueCatEvent) {
        val userId = parseUserId(event.appUserId) ?: return

        subscriptionRepository.findByUser_Id(userId).ifPresent { subscription ->
            // 더 긴 다른 구독이 대표면 그 구독의 자동갱신 상태를 이 이벤트로 바꾸지 않는다
            if (longerAccessRemains(subscription, event)) {
                log.info("[RevenueCat] Uncancellation for user $userId ignored for representative subscription (store=${subscription.store})")
                return@ifPresent
            }
            subscription.autoRenew = true
            subscription.cancelledAt = null
            subscription.status = SubscriptionStatus.ACTIVE
            subscription.updatedAt = AppTime.utcNow()
            subscriptionRepository.save(subscription)
            log.info("[RevenueCat] Uncancellation for user $userId")
        }
    }

    private fun handleExpiration(event: RevenueCatEvent) {
        val userId = parseUserId(event.appUserId) ?: return

        subscriptionRepository.findByUser_Id(userId).ifPresent { subscription ->
            // 사용자는 여러 소스(스토어 구독 + promotional 부여)로 같은 entitlement 를
            // 가질 수 있다. 만료 이벤트는 개별 구독 단위로 오므로, DB 에 저장된 만료일이
            // 이벤트의 만료 시점보다 미래라면 더 긴 다른 구독이 살아 있다는 뜻이다.
            // 이 가드가 없으면 월간 구독 만료 웹훅이 promotional 평생 이용권까지 강등시킨다.
            if (longerAccessRemains(subscription, event)) {
                log.info(
                    "[RevenueCat] Ignoring expiration for user $userId — a longer subscription remains " +
                        "(event expiry=${msToLocalDateTime(event.expirationAtMs)}, stored expiry=${subscription.expiryDate}, " +
                        "store=${subscription.store})"
                )
                return@ifPresent
            }

            subscription.status = SubscriptionStatus.EXPIRED
            subscription.plan = SubscriptionPlan.FREE
            subscription.autoRenew = false
            subscription.graceExpiresAt = null
            subscription.updatedAt = AppTime.utcNow()
            subscriptionRepository.save(subscription)
            log.info("[RevenueCat] Expiration for user $userId, downgraded to FREE")
        }
    }

    private fun handleBillingIssue(event: RevenueCatEvent) {
        val userId = parseUserId(event.appUserId) ?: return

        subscriptionRepository.findByUser_Id(userId).ifPresent { subscription ->
            // 결제 문제는 해당 스토어 구독에만 해당한다 — 평생 이용권 같은 더 긴 권한은 건드리지 않는다
            if (longerAccessRemains(subscription, event)) {
                log.info("[RevenueCat] Billing issue for user $userId ignored — a longer subscription remains (store=${subscription.store})")
                return@ifPresent
            }
            // 상태는 바꾸지 않는다 — 유예 끝(없으면 만료일)까지는 Pro 고, 그 뒤는 만료일 확인과 EXPIRATION 이 닫는다
            val grace = msToLocalDateTime(event.gracePeriodExpirationAtMs)
            if (grace != null && grace.isAfter(AppTime.utcNow()) && subscription.status != SubscriptionStatus.CANCELLED) {
                subscription.graceExpiresAt = grace
                subscription.expiryDate = subscription.expiryDate ?: msToLocalDateTime(event.expirationAtMs) ?: grace
                subscription.status = SubscriptionStatus.ACTIVE // 만료일이 지나 상태 조회가 먼저 내렸을 수 있다
                subscription.plan = SubscriptionPlan.PRO
            }
            subscription.updatedAt = AppTime.utcNow()
            subscriptionRepository.save(subscription)
            log.warn("[RevenueCat] Billing issue for user $userId — access until ${subscription.accessEndsAt()}")
        }
    }

    private fun handleProductChange(event: RevenueCatEvent) {
        handlePurchase(event)
    }

    /**
     * TRANSFER 에는 app_user_id·상품·만료일이 없고 양쪽 사용자 목록만 온다 — 보내는 쪽에 저장된 권한을 옮긴다.
     * promotional 부여는 양도되지 않으므로 남긴다.
     */
    private fun handleTransfer(event: RevenueCatEvent) {
        val from = userIds(event.transferredFrom)
        val to = userIds(event.transferredTo) - from.toSet()
        log.info("[RevenueCat] Transfer event: from=$from to=$to")

        val sources = from.mapNotNull { subscriptionRepository.findByUser_Id(it).orElse(null) }
            .filter { it.store?.uppercase() != "PROMOTIONAL" }
        val moved = sources.filter { it.hasPaidAccess() }
            .maxByOrNull { it.accessEndsAt() ?: LocalDateTime.MAX }

        if (moved == null) {
            // 익명 사용자에게서 온 경우 등 — 옮길 정보가 없다. 다음 RENEWAL 이 열어 준다
            log.warn("[RevenueCat] Transfer without a known source entitlement: from=${event.transferredFrom} to=${event.transferredTo}")
        } else {
            to.mapNotNull { findUser(it) }.forEach { user ->
                val target = findOrCreateSubscription(user)
                val ends = moved.expiryDate
                val current = target.expiryDate
                if (!target.hasPaidAccess() || (current != null && (ends == null || !ends.isBefore(current)))) {
                    target.plan = moved.plan
                    target.status = SubscriptionStatus.ACTIVE
                    target.startDate = moved.startDate
                    target.expiryDate = ends
                    target.graceExpiresAt = moved.graceExpiresAt
                    target.store = moved.store
                    target.autoRenew = moved.autoRenew
                    target.cancelledAt = moved.cancelledAt
                    target.updatedAt = AppTime.utcNow()
                    subscriptionRepository.save(target)
                }
            }
        }

        sources.forEach { subscription ->
            subscription.status = SubscriptionStatus.EXPIRED
            subscription.plan = SubscriptionPlan.FREE
            subscription.autoRenew = false
            subscription.graceExpiresAt = null
            subscription.updatedAt = AppTime.utcNow()
            subscriptionRepository.save(subscription)
        }
    }

    // === 대표 구독 판정 ===

    /**
     * 저장용 출처 표기. sandbox 결제는 "SANDBOX:APP_STORE" 처럼 접두어를 붙인다.
     * sandbox 이벤트를 무시하지 않는 이유: App Store 심사관은 sandbox 로 결제하므로
     * 무시하면 심사 중 Pro 기능이 열리지 않아 리젝된다. 대신 지표에서 거를 수 있게 표시만 한다.
     */
    internal fun storeLabel(event: RevenueCatEvent): String? {
        val store = event.store?.uppercase() ?: return null
        return if (event.environment?.uppercase() == "SANDBOX") "SANDBOX:$store" else store
    }

    /** 갱신되지 않는 이용권: 일회성 구매, promotional 부여 */
    private fun isNonRenewing(event: RevenueCatEvent): Boolean =
        event.type == "NON_RENEWING_PURCHASE" ||
            event.periodType?.uppercase() in setOf("NON_RENEWING", "PROMOTIONAL") ||
            event.store?.uppercase() == "PROMOTIONAL"

    /**
     * Play 선불 요금제(period_type=PREPAID) — 만료일은 있지만 저절로 갱신되지 않는다.
     * 2026-12-16: 첫 유료 사용자(524)가 선불인데 auto_renew=1 로 저장돼 만료 전 알림 대상에서 빠질 뻔했다.
     * 연장(top-up)은 새 INITIAL_PURCHASE + 옛 주문의 EXPIRATION 으로 온다 — 대표 구독 규칙이 순서와 무관하게 막는다.
     */
    private fun isPrepaid(event: RevenueCatEvent): Boolean = event.periodType?.uppercase() == "PREPAID"

    /** 만료일이 없는 갱신 안 되는 이용권 = 평생 이용권 */
    private fun isLifetime(event: RevenueCatEvent): Boolean =
        isNonRenewing(event) && event.expirationAtMs == null

    /** 저장된 구독이 지금 PRO 권한을 주고 있는가 */
    private fun hasActiveAccess(subscription: Subscription): Boolean =
        subscription.status == SubscriptionStatus.ACTIVE && subscription.plan != SubscriptionPlan.FREE

    /**
     * 이 구매/갱신 이벤트가 대표 구독이 되는가 — 이용 기간이 현재 대표 구독보다 길거나 같을 때.
     * 만료일 null + 활성 PRO 는 평생 이용권이므로 무엇도 이를 넘지 못한다(다른 평생 이용권만 동등).
     */
    internal fun takesOverAccess(subscription: Subscription, event: RevenueCatEvent): Boolean {
        if (!hasActiveAccess(subscription)) return true
        val stored = subscription.expiryDate
        if (isLifetime(event)) return true
        if (stored == null) return false
        val incoming = msToLocalDateTime(event.expirationAtMs) ?: return false
        return !incoming.isBefore(stored)
    }

    /** 이 해지/만료/환불 이벤트와 무관한 더 긴 구독이 권한을 주고 있는가 */
    internal fun longerAccessRemains(subscription: Subscription, event: RevenueCatEvent): Boolean {
        if (!hasActiveAccess(subscription)) return false
        val stored = subscription.expiryDate
        val eventExpiry = msToLocalDateTime(event.expirationAtMs)
        // 평생 이용권이 대표인데 다른 출처의 이벤트가 왔다
        if (stored == null) {
            return subscription.store?.uppercase() == "PROMOTIONAL" && event.store?.uppercase() != "PROMOTIONAL"
        }
        return eventExpiry != null && stored.isAfter(eventExpiry)
    }

    // === 헬퍼 메서드 ===

    private fun findUser(userId: Long): User? {
        return userRepository.findById(userId).orElse(null).also {
            if (it == null) log.warn("[RevenueCat] User not found: $userId")
        }
    }

    /**
     * 동시 webhook에 의한 중복 생성 방지:
     * findByUser가 null이면 새로 생성 후 save, unique 제약 위반 시 재조회
     */
    private fun findOrCreateSubscription(user: User): Subscription {
        subscriptionRepository.findByUser(user).orElse(null)?.let { return it }

        return try {
            subscriptionRepository.save(Subscription(user = user))
        } catch (e: DataIntegrityViolationException) {
            log.info("[RevenueCat] Concurrent subscription creation detected, re-fetching")
            subscriptionRepository.findByUser(user)
                .orElseThrow { IllegalStateException("Subscription not found after concurrent creation") }
        }
    }

    private fun savePaymentHistory(user: User, subscription: Subscription, event: RevenueCatEvent, status: PaymentStatus) {
        try {
            // 웹훅 재전송 멱등성: 같은 transactionId 이력이 이미 있으면 스킵
            // (DB 유니크 제약 uk_payment_history_transaction_id이 백스톱)
            val txId = event.transactionId
            if (txId != null && paymentHistoryRepository.findByTransactionId(txId) != null) {
                log.info("[RevenueCat] Payment history for transaction $txId already exists — skipping duplicate")
                return
            }
            val history = PaymentHistory(
                user = user,
                subscription = subscription,
                // event.price는 USD 환산가라 실제 청구액이 아니다.
                // 실결제 통화 금액(price_in_purchased_currency)이 있으면 그것과 currency를 짝으로 쓰고,
                // 없을 때만 USD 환산가로 폴백한다(통화 표기도 USD로 맞춘다).
                amount = event.priceInPurchasedCurrency ?: event.price ?: 0.0,
                currency = if (event.priceInPurchasedCurrency != null) (event.currency ?: "KRW") else "USD",
                // sandbox(테스트·심사) 결제가 실매출과 섞이지 않게 표시한다
                paymentMethod = storeLabel(event) ?: "UNKNOWN",
                transactionId = event.transactionId,
                status = status,
                paymentDate = msToLocalDateTime(event.purchasedAtMs) ?: AppTime.utcNow()
            )
            paymentHistoryRepository.save(history)
        } catch (e: Exception) {
            log.warn("[RevenueCat] Failed to save payment history: ${e.message}")
        }
    }

    private fun parseUserId(appUserId: String?): Long? {
        if (appUserId == null) return null
        return try {
            appUserId.toLong()
        } catch (e: NumberFormatException) {
            log.warn("[RevenueCat] Cannot parse user ID: $appUserId (anonymous or non-numeric)")
            null
        }
    }

    private fun msToLocalDateTime(ms: Long?): LocalDateTime? {
        if (ms == null) return null
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneOffset.UTC)
    }

    companion object {
        private const val REFUND = "REFUND"
        private const val TRANSFER_OUT = "TRANSFER_OUT"
        private val REVOKE_TYPES = listOf(REFUND, "EXPIRATION", TRANSFER_OUT)
        private val GRANT_TYPES = setOf(
            "INITIAL_PURCHASE", "NON_RENEWING_PURCHASE", "RENEWAL", "UNCANCELLATION", "PRODUCT_CHANGE", "BILLING_ISSUE"
        )
        const val AD_ATTRIBUTION_EVENT = "store_ad_attribution"
        /** 값 하나 상한 — 9개 × 80자여도 params 컬럼(2000자) 안에 든다 */
        private const val ATTR_MAX = 80
        private val JSON = ObjectMapper()
    }
}
