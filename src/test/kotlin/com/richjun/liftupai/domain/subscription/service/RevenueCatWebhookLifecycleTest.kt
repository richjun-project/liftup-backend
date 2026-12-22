package com.richjun.liftupai.domain.subscription.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.richjun.liftupai.config.TestConfig
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.auth.repository.UserRepository
import com.richjun.liftupai.domain.subscription.dto.RevenueCatWebhookEvent
import com.richjun.liftupai.domain.subscription.repository.SubscriptionRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.ActiveProfiles
import java.util.UUID

/** 실제 앱의 ObjectMapper(SNAKE_CASE)와 DB 로 웹훅 흐름을 본다 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestConfig::class)
class RevenueCatWebhookLifecycleTest {
    @Autowired private lateinit var mapper: ObjectMapper
    @Autowired private lateinit var webhook: RevenueCatWebhookService
    @Autowired private lateinit var subscriptions: SubscriptionService
    @Autowired private lateinit var repository: SubscriptionRepository
    @Autowired private lateinit var users: UserRepository

    private val day = 86_400_000L
    private val now = System.currentTimeMillis()

    private fun user() = users.save(User(email = "rc-${UUID.randomUUID()}@example.com", nickname = "rc"))

    private fun send(vararg fields: Pair<String, Any?>) {
        val json = mapper.writeValueAsString(mapOf("api_version" to "1.0", "event" to mapOf(*fields)))
        webhook.handleWebhookEvent(mapper.readValue(json, RevenueCatWebhookEvent::class.java))
    }

    private fun event(
        type: String, user: User, at: Long, expires: Long, txn: String = "orig-${user.id}",
        id: String = UUID.randomUUID().toString(), vararg extra: Pair<String, Any?>,
    ) = send(
        "type" to type, "id" to id, "app_user_id" to user.id.toString(), "event_timestamp_ms" to at,
        "expiration_at_ms" to expires, "purchased_at_ms" to at, "original_transaction_id" to txn,
        "product_id" to "pro_monthly", "store" to "APP_STORE", "period_type" to "NORMAL", *extra,
    )

    private fun pro(user: User) = subscriptions.hasActiveSubscription(user.id)

    @Test
    fun `TRANSFER 는 Pro 를 새 계정으로 옮긴다`() {
        val old = user()
        val new = user()
        event("INITIAL_PURCHASE", old, now - day, now + 30 * day)
        send(
            "type" to "TRANSFER", "id" to UUID.randomUUID().toString(), "event_timestamp_ms" to now, "store" to "APP_STORE",
            "transferred_from" to listOf("\$RCAnonymousID:abc", old.id.toString()), "transferred_to" to listOf(new.id.toString()),
        )
        assertFalse(pro(old))
        assertTrue(pro(new))
        // 옮기기 전에 만들어진 옛 계정의 구매가 늦게 다시 와도 되살아나지 않는다
        event("INITIAL_PURCHASE", old, now - day, now + 30 * day)
        assertFalse(pro(old))
    }

    @Test
    fun `결제 문제가 나도 유예 기간까지는 Pro`() {
        val u = user()
        event("INITIAL_PURCHASE", u, now - 30 * day, now - 60_000)
        event("BILLING_ISSUE", u, now, now - 60_000, extra = arrayOf("grace_period_expiration_at_ms" to now + 3 * day))
        assertTrue(pro(u))
        subscriptions.getSubscriptionStatus(u.id)
        assertTrue(pro(u))
        event("EXPIRATION", u, now + 1, now - 60_000)
        assertFalse(pro(u))
    }

    @Test
    fun `유예 기간이 없으면 남은 만료일까지 Pro`() {
        val u = user()
        event("INITIAL_PURCHASE", u, now - day, now + day)
        event("BILLING_ISSUE", u, now, now + day)
        assertTrue(pro(u))
    }

    @Test
    fun `환불·만료 뒤에 늦게 온 옛 구매는 Pro 를 되살리지 않는다`() {
        val refunded = user()
        event("INITIAL_PURCHASE", refunded, now - 2 * day, now + 30 * day)
        event("CANCELLATION", refunded, now - day, now + 30 * day, extra = arrayOf("cancel_reason" to "CUSTOMER_SUPPORT"))
        event("INITIAL_PURCHASE", refunded, now - 2 * day, now + 30 * day)
        assertFalse(pro(refunded))

        // 구매보다 환불이 먼저 도착한 경우
        val reordered = user()
        event("CANCELLATION", reordered, now - day, now + 30 * day, extra = arrayOf("cancel_reason" to "CUSTOMER_SUPPORT"))
        event("INITIAL_PURCHASE", reordered, now - 2 * day, now + 30 * day)
        assertFalse(pro(reordered))

        // 환불 뒤의 새 구매는 열린다
        event("INITIAL_PURCHASE", refunded, now, now + 30 * day)
        assertTrue(pro(refunded))
    }

    @Test
    fun `같은 이벤트 id 는 한 번만 처리한다`() {
        val u = user()
        val id = UUID.randomUUID().toString()
        event("INITIAL_PURCHASE", u, now - day, now + 30 * day, id = id)
        val sub = repository.findByUser_Id(u.id).get()
        sub.autoRenew = false
        repository.save(sub)
        event("INITIAL_PURCHASE", u, now - day, now + 30 * day, id = id)
        assertFalse(repository.findByUser_Id(u.id).get().autoRenew)
    }

    @Test
    fun `만료일이 지난 구독은 Pro 가 아니다`() {
        val u = user()
        event("INITIAL_PURCHASE", u, now - 30 * day, now - day)
        assertFalse(pro(u))
        assertEquals("FREE", subscriptions.getCurrentPlan(u.id).name)
    }
}
