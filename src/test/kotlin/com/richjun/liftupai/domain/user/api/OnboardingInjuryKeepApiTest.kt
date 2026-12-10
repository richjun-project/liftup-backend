package com.richjun.liftupai.domain.user.api

import com.richjun.liftupai.domain.user.service.OnboardingInjuryGuard
import com.richjun.liftupai.domain.workout.api.ApiTestSupport
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put

/**
 * 2026-12-10: 앱(2026-03 ~ 1.1.65)은 온보딩 저장 1초 뒤 프로필 PUT 에 injuries=[] 를 실어 보내 방금 저장한 부상을 지웠다
 * (491 — 'applied template … injuries=[]'). 앱이 실제로 보내는 두 요청 그대로 재현한다.
 */
class OnboardingInjuryKeepApiTest : ApiTestSupport() {
    @Autowired lateinit var guard: OnboardingInjuryGuard
    @Autowired lateinit var jdbc: JdbcTemplate

    @AfterEach
    fun resetClock() {
        guard.clock = System::currentTimeMillis
    }

    private fun onboard(injuries: List<String>) {
        val body = mapOf(
            "nickname" to "esunge", "experience_level" to "beginner", "goals" to listOf("muscle_gain"),
            "body_info" to mapOf("gender" to "male", "age" to 15, "height" to 170, "weight" to 60),
            "pt_style" to "BURNOUT", "notification_enabled" to true, "weekly_workout_days" to 2,
            "workout_split" to "auto", "available_equipment" to listOf("BODYWEIGHT"),
            "preferred_workout_time" to "evening", "workout_duration" to 30, "injuries" to injuries,
        )
        val res = call(post("/api/users/onboarding").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
        assertEquals(200, res.status, res.contentAsString.take(300))
    }

    /** 앱 `UserProfileNotifier._syncWithBackend` 가 보내는 모양(키·값) 그대로 */
    private fun appProfilePut(injuries: List<String>): Int {
        val body = mapOf(
            "nickname" to "esunge", "height" to 170.0, "weight" to 60.0, "age" to 15, "gender" to "male",
            "goals" to listOf("muscle_gain"), "weekly_workout_days" to 2, "workout_split" to "full_body",
            "preferred_workout_time" to "evening", "workout_duration" to 30,
            "available_equipment" to listOf("BODYWEIGHT"), "injuries" to injuries,
        )
        return call(put("/api/users/profile").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).status
    }

    private fun profileInjuries(): Set<String> =
        body(call(get("/api/users/profile"))).path("data").path("injuries").map { it.asText() }.toSet()

    private fun settingsInjuries(userId: Long): Set<String> = jdbc.queryForList(
        "SELECT i.injury FROM user_settings_injuries i JOIN user_settings s ON s.id = i.settings_id WHERE s.user_id = ?",
        String::class.java, userId,
    ).toSet()

    @Test
    fun `app's empty injuries right after onboarding keep the onboarding answer`() {
        val user = newUser("inj-keep")
        loginAs(user)
        onboard(listOf("knee", "shoulder"))

        assertEquals(200, appProfilePut(emptyList()))

        assertEquals(setOf("knee", "shoulder"), profileInjuries())
        assertEquals(setOf("knee", "shoulder"), settingsInjuries(user.id))
    }

    @Test
    fun `changing injuries right after onboarding still applies`() {
        val user = newUser("inj-change")
        loginAs(user)
        onboard(listOf("knee"))

        assertEquals(200, appProfilePut(listOf("wrist")))

        assertEquals(setOf("wrist"), profileInjuries())
        assertEquals(setOf("wrist"), settingsInjuries(user.id))
    }

    @Test
    fun `clearing injuries later still clears them`() {
        val user = newUser("inj-later")
        loginAs(user)
        onboard(listOf("lower_back"))
        val later = System.currentTimeMillis() + OnboardingInjuryGuard.WINDOW_MS + 60_000
        guard.clock = { later }

        assertEquals(200, appProfilePut(emptyList()))

        assertEquals(emptySet<String>(), profileInjuries())
        assertEquals(emptySet<String>(), settingsInjuries(user.id))
    }

    @Test
    fun `a user who never onboarded in this window can clear injuries`() {
        val first = newUser("inj-other")
        loginAs(first)
        onboard(listOf("hip"))
        val second = newUser("inj-self")
        loginAs(second)
        onboard(listOf("elbow"))
        loginAs(first)
        val later = System.currentTimeMillis() + OnboardingInjuryGuard.WINDOW_MS + 60_000
        guard.clock = { later }
        guard.markOnboarded(second.id) // 다른 사람의 온보딩은 이 사용자의 창을 열지 않는다

        assertEquals(200, appProfilePut(emptyList()))

        assertEquals(emptySet<String>(), profileInjuries())
    }
}
