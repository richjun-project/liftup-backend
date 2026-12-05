package com.richjun.liftupai.domain.reco3.facade

import com.fasterxml.jackson.databind.JsonNode
import com.richjun.liftupai.domain.ai.agent.CoachToolContext
import com.richjun.liftupai.domain.ai.agent.CoachToolbox
import com.richjun.liftupai.domain.ai.agent.kg
import com.richjun.liftupai.domain.ai.dto.AIExerciseDetail
import com.richjun.liftupai.domain.ai.dto.AIWorkoutDetail
import com.richjun.liftupai.domain.ai.service.AIAnalysisService
import com.richjun.liftupai.domain.ai.service.ChatSafetyService
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.workout.service.ProgramService
import com.richjun.liftupai.domain.workout.service.UserPlanService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.support.TransactionTemplate
import java.time.ZoneId

/**
 * 같은 사용자·같은 시점이면 어디서 보든 같은 숫자: 앱 하루 화면(API), 채팅 get_today_workout · explain_recommendation,
 * 서버 안의 getDayWorkout(트레이너 메시지·알림), 종목 처방 API, 대체 후보, 채팅 추천 버튼. v3 도구는 v3 사용자에게만,
 * 채팅 도구의 실패는 예외 없이 ok=false(채팅 트랜잭션을 rollback-only 로 만들지 않는다).
 */
class Reco3ConsistencyTest : Reco3TestSupport() {
    @Autowired private lateinit var toolbox: CoachToolbox
    @Autowired private lateinit var userPlanService: UserPlanService
    @Autowired private lateinit var programService: ProgramService
    @Autowired private lateinit var aiAnalysisService: AIAnalysisService
    @Autowired private lateinit var facade: Reco3Facade
    @Autowired private lateinit var tx: TransactionTemplate

    private fun ctx(user: User) = CoachToolContext(user, "ko", ZoneId.of("Asia/Seoul"), ChatSafetyService.RiskProfile(locale = "ko"))

    private fun args(json: String) = mapper.readTree(json)

    /** 상체(Day 1)를 3일 전, 하체(Day 2)를 어제 했다 → 오늘은 Day 1, 상체 종목마다 기록이 있다 */
    private fun v3User(prefix: String): User = athlete(prefix).also {
        switch.override("v2", "${it.id}")
        upperLowerPlan(it)
        benchHistory(it, daysAgo = 3)
        logSession(it, 1, Entry(squat(), 80.0, 6), Entry(deadlift(), 100.0, 5))
    }

    private fun kgText(e: JsonNode): String? = e.path("suggested_weight").asDouble().takeIf { it > 0 }?.let { kg(it) }

    @Test
    fun `day screen, chat tools and the server-internal day quote the same numbers`() {
        val user = v3User("cons-day")
        val day = ok(dayApi(1))
        assertEquals(1, day.path("day_number").asInt())

        @Suppress("UNCHECKED_CAST")
        val today = toolbox.execute("get_today_workout", args("{}"), ctx(user)).result
        assertEquals(true, today["ok"])
        assertEquals("v3", today["engine"])
        assertEquals(1, today["day"], "채팅의 오늘 Day = 회전 순서(어제 하체 → 상체)")
        @Suppress("UNCHECKED_CAST")
        val chat = (today["exercises"] as List<Map<String, Any?>>).associateBy { (it["exercise_id"] as Number).toLong() }
        val legacy = userPlanService.getDayWorkout(user.id, 1, null, "ko")
        val legacyById = legacy.exercises.associateBy { it.exerciseId }

        assertEquals(day.path("exercises").map { it.path("exercise_id").asLong() }, chat.keys.toList(), "같은 종목·같은 순서")
        for (e in day.path("exercises")) {
            val id = e.path("exercise_id").asLong()
            val c = chat.getValue(id)
            assertEquals(kgText(e), c["suggested_kg"], "채팅 무게 = 화면 무게 ($id)")
            assertEquals(e.path("target_reps").asInt().toString(), c["reps"])
            assertEquals(e.path("sets").asInt(), c["sets"])
            assertEquals(e.path("rest_seconds").asInt(), c["rest_seconds"])

            val l = legacyById.getValue(id)
            assertEquals(e.path("suggested_weight").asDouble(), l.suggestedWeight)
            assertEquals(e.path("target_reps").asInt(), l.minReps)
            assertEquals(e.path("target_reps").asInt(), l.maxReps)
            assertEquals(e.path("sets").asInt(), l.sets)
            assertEquals(e.path("warmup_sets").size(), l.warmupSets.size)
        }

        val explain = toolbox.execute("explain_recommendation", args("""{"exercise_id":${bench().id}}"""), ctx(user)).result
        assertEquals(true, explain["ok"], "$explain")
        assertEquals(true, explain["in_today_workout"])
        @Suppress("UNCHECKED_CAST")
        val p = explain["prescription"] as Map<String, Any?>
        val b = exerciseIn(day, bench().id)
        assertEquals(kgText(b), p["suggested_kg"])
        assertEquals(b.path("target_reps").asInt().toString(), p["reps"])
        assertEquals(b.path("reason").path("text").asText(), p["why"], "같은 이유 문장")

        val rx = ok(rxApi(bench().id))
        assertEquals(b.path("suggested_weight").asDouble(), rx.path("suggested_weight").asDouble(), "종목 처방 API 도 같은 무게")
        assertEquals(b.path("target_reps").asInt(), rx.path("target_reps").asInt())
    }

    @Test
    fun `substitutes and the chat recommendation button carry facade numbers`() {
        val user = v3User("cons-subs")
        val subs = programService.getExerciseSubstitutes(bench().id, "ko", user.id).substitutes
        assertTrue(subs.isNotEmpty())
        for (s in subs) {
            val rx = facade.exercise(user.id, s.exerciseId)!!.rx
            assertEquals(Reco3DayAssembler.suggestedWeight(rx), s.suggestedWeight, "대체 후보 ${s.name}")
            assertEquals(rx.targetReps, s.targetReps)
            assertEquals(rx.sets, s.sets)
            assertEquals(rx.loadUnit.name, s.loadUnit)
        }

        val rec = AIWorkoutDetail(
            workoutId = "t", name = "upper", duration = 45, difficulty = "intermediate",
            exercises = listOf(
                AIExerciseDetail(exerciseId = "${bench().id}", name = "bench", sets = 4, reps = "8-12", rest = 90, order = 1, suggestedWeight = 40.0),
                AIExerciseDetail(exerciseId = "${dumbbellBench().id}", name = "db bench", sets = 3, reps = "10-12", rest = 60, order = 2),
                AIExerciseDetail(exerciseId = "not-a-number", name = "free text", sets = 3, reps = "10", rest = 60, order = 3),
            ),
            estimatedCalories = 300, targetMuscles = listOf("CHEST"), equipment = listOf("BARBELL"),
        )
        val applied = aiAnalysisService.applyReco3(user.id, "ko", rec)
        val day = ok(dayApi(1))
        for (id in listOf(bench().id, dumbbellBench().id)) {
            val e = applied.exercises.first { it.exerciseId == "$id" }
            val d = exerciseIn(day, id)
            assertEquals(d.path("suggested_weight").asDouble(), e.suggestedWeight, "채팅 추천 무게 = 화면 무게 ($id)")
            assertEquals(d.path("target_reps").asInt().toString(), e.reps)
            assertEquals(d.path("sets").asInt(), e.sets)
            assertEquals(d.path("rest_seconds").asInt(), e.rest)
        }
        assertEquals(rec.exercises[2], applied.exercises[2], "모르는 종목은 그대로")
        val recorded = prescriptionRepository.findAll().filter { it.userId == user.id && it.exerciseId == bench().id && !it.shadow }
        assertTrue(recorded.isNotEmpty(), "추천으로 바로 시작하므로 처방을 남긴다")
    }

    @Test
    fun `v3 chat tools exist only for v3 users`() {
        val v2User = athlete("cons-tools-v2")
        val v2Names = toolbox.declarations(v2User).map { it["name"] }
        assertFalse("explain_recommendation" in v2Names || "set_working_weight" in v2Names, "$v2Names")
        assertEquals("unknown_tool", toolbox.execute("set_working_weight", args("""{"exercise_id":${bench().id},"kg":50,"reps":5}"""), ctx(v2User)).result["error"])
        assertFalse("explain_recommendation" in toolbox.declarations().map { it["name"] }, "사용자를 모르면 숨긴다")

        val v3User = v3User("cons-tools-v3")
        val v3Names = toolbox.declarations(v3User).map { it["name"] }
        assertTrue("explain_recommendation" in v3Names && "set_working_weight" in v3Names && "get_today_workout" in v3Names, "$v3Names")
    }

    @Test
    fun `set_working_weight saves through chat and failures never poison the chat transaction`() {
        val user = v3User("cons-ww-tool")
        val outcome = tx.execute { status ->
            val o = toolbox.execute("set_working_weight", args("""{"exercise_id":${bench().id},"kg":90,"reps":5}"""), ctx(user))
            assertFalse(status.isRollbackOnly)
            o
        }!!
        assertTrue(outcome.ok && outcome.changed, "${outcome.result}")
        assertEquals("90", outcome.result["saved_kg"])
        @Suppress("UNCHECKED_CAST")
        val next = outcome.result["next_prescription"] as Map<String, Any?>
        assertEquals(kgText(ok(rxApi(bench().id))), next["suggested_kg"], "채팅이 알려 준 다음 처방 = 앱 처방")
        assertEquals("WORKING_WEIGHT", ok(strengthApi()).path("items").first { it.path("exercise_id").asLong() == bench().id }.path("source").asText())

        for ((body, code) in listOf(
            """{"exercise_id":${plank().id},"kg":10,"reps":5}""" to "no_load",
            """{"exercise_id":${bench().id},"kg":-1,"reps":5}""" to "bad_load",
            """{"exercise_id":${bench().id},"kg":50,"reps":0}""" to "bad_reps",
            """{"exercise_id":9999999,"kg":50,"reps":5}""" to "unknown_exercise",
        )) {
            tx.executeWithoutResult { status ->
                val o = toolbox.execute("set_working_weight", args(body), ctx(user))
                assertFalse(o.ok)
                assertEquals(code, o.result["error"], body)
                assertFalse(status.isRollbackOnly, "실패한 도구가 채팅 트랜잭션을 망가뜨리면 안 된다: $body")
            }
        }
        tx.executeWithoutResult { status ->
            val o = toolbox.execute("explain_recommendation", args("""{"exercise_id":9999999}"""), ctx(user))
            assertEquals("unknown_exercise", o.result["error"])
            assertFalse(status.isRollbackOnly)
        }
    }
}
