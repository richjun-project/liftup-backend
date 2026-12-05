package com.richjun.liftupai.domain.reco3.facade

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.richjun.liftupai.domain.workout.service.UserPlanService
import io.mockk.every
import io.mockk.mockk
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post

/**
 * 구버전 앱 호환: v3 응답도 예전 키·타입을 그대로 갖고(min = max = target 정수), 새 키는 v3 사용자에게만.
 * 세션 시작·현재 세션의 engine_version, 대체 후보의 v3 숫자, 대시보드의 오늘 Day.
 */
class Reco3OldAppCompatTest : Reco3TestSupport() {
    @Autowired private lateinit var userPlanService: UserPlanService
    @Autowired private lateinit var assembler: Reco3DayAssembler

    private fun fields(n: JsonNode): Set<String> = n.fieldNames().asSequence().toSet()

    /**
     * v3 에 없어도 되는 v2 키: readiness_score — v3 엔진은 컨디션 곱하기를 쓰지 않으므로 보내지 않는다
     * (앱은 null 이면 건너뛴다: plan_models.dart DayWorkout.fromJson 의 readinessScore 는 nullable).
     */
    private val optionalInV3 = setOf("readiness_score")

    /** 둘 다 값이 있으면 JSON 타입이 같아야 한다(구버전 앱의 파서가 그대로 읽게) */
    private fun assertSameShape(v2: JsonNode, v3: JsonNode, path: String) {
        for (k in fields(v2) - optionalInV3) {
            assertTrue(v3.has(k), "$path.$k 가 v3 응답에 없다")
            val a = v2[k]
            val b = v3[k]
            if (a.isNull || b.isNull) continue
            assertEquals(a.isNumber, b.isNumber, "$path.$k 숫자 여부")
            assertEquals(a.isTextual, b.isTextual, "$path.$k 문자열 여부")
            assertEquals(a.isArray, b.isArray, "$path.$k 배열 여부")
            assertEquals(a.isBoolean, b.isBoolean, "$path.$k 불리언 여부")
            if (a.isIntegralNumber) assertTrue(b.isIntegralNumber, "$path.$k 는 정수여야 한다")
        }
    }

    @Test
    fun `v3 day keeps every v2 key with the same JSON types`() {
        val v2User = athlete("compat-v2")
        upperLowerPlan(v2User)
        benchHistory(v2User)
        val v2 = ok(dayApi(1))

        val v3User = athlete("compat-v3")
        upperLowerPlan(v3User)
        benchHistory(v3User)
        switch.override("v2", "${v3User.id}")
        val v3 = ok(dayApi(1))

        assertSameShape(v2, v3, "$")
        val v2Ex = v2.path("exercises").associateBy { it.path("exercise_id").asLong() }
        for (e in v3.path("exercises")) {
            val old = v2Ex[e.path("exercise_id").asLong()] ?: continue
            assertSameShape(old, e, "$.exercises[${e.path("exercise_id").asLong()}]")
        }
        val warm = v3.path("exercises")[0].path("warmup_sets")
        if (warm.size() > 0) assertEquals(setOf("weight", "reps"), fields(warm[0]), "웜업 세트 모양은 예전 그대로")
    }

    @Test
    fun `v3 old rep keys are exact integers equal to the target`() {
        val user = athlete("compat-reps")
        upperLowerPlan(user)
        benchHistory(user)
        switch.override("v3")
        val day = ok(dayApi(1))
        assertTrue(day.path("exercises").size() > 0)
        for (e in day.path("exercises")) {
            val name = e.path("exercise_name").asText()
            assertTrue(e.path("min_reps").isInt && e.path("max_reps").isInt && e.path("target_reps").isInt, name)
            assertEquals(e.path("target_reps").asInt(), e.path("min_reps").asInt(), name)
            assertEquals(e.path("target_reps").asInt(), e.path("max_reps").asInt(), name)
            assertTrue(e.path("rep_lo").asInt() <= e.path("target_reps").asInt(), name)
            assertTrue(e.path("target_reps").asInt() <= e.path("rep_hi").asInt(), name)
            assertTrue(e.path("sets").asInt() in 1..10, name)
            assertTrue(e.path("rest_seconds").asInt() > 0, name)
            assertTrue(e.path("suggested_weight").isNumber, "suggested_weight 는 늘 숫자(구버전 앱은 null 을 0 으로 못 읽는다): $name")
        }
    }

    @Test
    fun `engine_version appears on start and current-session only for v3 users`() {
        val v2User = athlete("compat-start-v2")
        val start2 = call(post("/api/v2/workouts/start").contentType(MediaType.APPLICATION_JSON).content("""{"workout_type":"empty"}"""))
        assertEquals(201, start2.status, start2.contentAsString.take(300))
        assertFalse(body(start2).path("data").has("engine_version"))
        val current2 = body(call(get("/api/v2/workouts/current-session"))).path("data")
        assertFalse(current2.has("engine_version"))

        val v3User = athlete("compat-start-v3")
        switch.override("v2", "${v3User.id}")
        val start3 = call(post("/api/v2/workouts/start").contentType(MediaType.APPLICATION_JSON).content("""{"workout_type":"empty"}"""))
        assertEquals(201, start3.status, start3.contentAsString.take(300))
        assertEquals("3.0.0", body(start3).path("data").path("engine_version").asText())
        val current3 = body(call(get("/api/v2/workouts/current-session"))).path("data")
        assertEquals("3.0.0", current3.path("engine_version").asText())
        assertEquals(body(start3).path("data").path("session_id").asLong(), current3.path("session_id").asLong())
        assertTrue(v2User.id != v3User.id)
    }

    @Test
    fun `substitutes carry v3 numbers only for v3 users`() {
        val benchId = bench().id
        dumbbellBench()

        athlete("compat-subs-v2")
        val v2 = ok(call(get("/api/v2/exercises/$benchId/substitutes").param("locale", "ko")))
        assertTrue(v2.path("substitutes").size() > 0, "대체 후보가 있어야 비교가 된다")
        for (s in v2.path("substitutes")) {
            assertFalse(s.has("suggested_weight") || s.has("target_reps") || s.has("load_unit"), "v2 대체 후보에 v3 키가 생기면 안 된다: $s")
        }

        val v3User = athlete("compat-subs-v3")
        benchHistory(v3User)
        switch.override("v2", "${v3User.id}")
        val v3 = ok(call(get("/api/v2/exercises/$benchId/substitutes").param("locale", "ko")))
        assertEquals(v2.path("substitutes").map { it.path("exercise_id").asLong() }, v3.path("substitutes").map { it.path("exercise_id").asLong() },
            "후보·순서는 v2 와 같고 숫자만 더한다")
        for (s in v3.path("substitutes")) {
            assertTrue(s.path("suggested_weight").isNumber && s.path("target_reps").isInt && s.path("sets").isInt && s.path("load_unit").isTextual, "$s")
        }
    }

    @Test
    fun `dashboard current day follows the v3 rotation and a picked day wins until the next workout`() {
        val v2User = athlete("compat-dash-v2")
        upperLowerPlan(v2User)
        benchHistory(v2User, daysAgo = 1)
        val v2 = ok(call(get("/api/v2/plans/active").param("locale", "ko")))
        assertEquals(1, v2.path("current_day").asInt(), "v2 는 저장된 currentDay 그대로")

        val v3User = athlete("compat-dash-v3")
        upperLowerPlan(v3User)
        benchHistory(v3User, daysAgo = 1)
        switch.override("v2", "${v3User.id}")
        val v3 = ok(call(get("/api/v2/plans/active").param("locale", "ko")))
        assertEquals(2, v3.path("current_day").asInt(), "어제 상체(Day 1)를 했으니 오늘은 Day 2")
        assertEquals(v2.path("days").size(), v3.path("days").size())
        assertSameShape(v2, v3, "$")

        // 오늘 Day 를 직접 고르면(앱 홈의 Day 탭) 다음 운동 전까지 그 Day
        val pick = putJson("/api/v2/plans/active/current-day", """{"day_number":1}""")
        assertEquals(200, pick.status, pick.contentAsString.take(300))
        assertEquals(1, ok(call(get("/api/v2/plans/active").param("locale", "ko"))).path("current_day").asInt())
    }

    @Test
    fun `server-internal day and dashboard fall back to v2 when the engine fails`() {
        val user = athlete("compat-bridge")
        upperLowerPlan(user)
        benchHistory(user, daysAgo = 1)
        switch.override("v2", "${user.id}")
        allowedErrorLoggers += Reco3PlanBridge::class.java.name

        val failing = mockk<Reco3Facade>()
        every { failing.load(any(), any(), any()) } throws IllegalStateException("engine exploded")
        val bridge = Reco3PlanBridge(switch, failing, assembler)

        assertEquals(null, bridge.legacyDay(user.id, 1, "ko"), "null 이면 UserPlanService 가 v2 로 계산한다")
        switch.override("v2")
        val base = userPlanService.getPlanDashboard(user.id, "ko")
        switch.override("v2", "${user.id}")
        assertEquals(base, bridge.dashboard(user.id, base, "ko"), "실패하면 v2 대시보드 그대로")
    }
}
