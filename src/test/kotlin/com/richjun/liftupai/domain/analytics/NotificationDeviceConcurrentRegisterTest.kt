package com.richjun.liftupai.domain.analytics

import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.notification.repository.NotificationDeviceRepository
import com.richjun.liftupai.domain.workout.api.ApiTestSupport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 앱이 같은 FCM 토큰을 거의 동시에 여러 번 등록해도(초기화·알림 허용 직후 등) 전부 201 이고 행은 하나다.
 * 예전엔 둘 다 '없음'을 보고 넣어 두 번째가 유니크 키 충돌 500 + ERROR 로그였다(2026-11-14·12-08 실가입자).
 * 부모 클래스가 ERROR 로그가 하나라도 남으면 실패시킨다 — 충돌을 잡아 다시 시도하는 것만으로는 하이버네이트 ERROR 가 남아 통과하지 못한다.
 */
class NotificationDeviceConcurrentRegisterTest : ApiTestSupport() {

    @Autowired private lateinit var deviceRepository: NotificationDeviceRepository
    private lateinit var user: User

    @BeforeEach
    fun setUp() {
        user = newUser("device-race")
    }

    @Test
    fun `같은 토큰 동시 등록은 모두 성공하고 한 행만 남는다`() {
        repeat(3) { round ->
            val token = "race-$round-" + UUID.randomUUID()
            val n = 6
            val barrier = CyclicBarrier(n)
            val pool = Executors.newFixedThreadPool(n)
            try {
                val statuses = (1..n).map {
                    pool.submit<Int> {
                        loginAs(user)
                        barrier.await(10, TimeUnit.SECONDS)
                        call(post("/api/notifications/register").contentType(MediaType.APPLICATION_JSON)
                            .content("""{"device_token":"$token","platform":"android","app_version":"1.1.63+80"}""")).status
                    }
                }.map { it.get(30, TimeUnit.SECONDS) }
                assertEquals(List(n) { 201 }, statuses, "round $round")
            } finally {
                pool.shutdownNow()
            }
            val row = deviceRepository.findByDeviceToken(token)
            assertEquals(true, row.isPresent)
        }
    }
}
