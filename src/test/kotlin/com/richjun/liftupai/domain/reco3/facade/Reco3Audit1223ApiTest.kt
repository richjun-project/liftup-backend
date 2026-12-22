package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.ai.dto.AIExerciseDetail
import com.richjun.liftupai.domain.ai.dto.AIWorkoutDetail
import com.richjun.liftupai.domain.ai.service.AIAnalysisService
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.global.time.AppTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/** 12-23 점검: 진행 중 세션과 처방(DESIGN 16장). */
class Reco3Audit1223ApiTest : Reco3TestSupport() {
    @Autowired private lateinit var linker: Reco3LinkWriter
    @Autowired private lateinit var facade: Reco3Facade
    @Autowired private lateinit var aiAnalysisService: AIAnalysisService
    @Autowired private lateinit var jdbc: org.springframework.jdbc.core.JdbcTemplate

    @Test
    fun `a refetch during a running session answers the linked prescription`() {
        val user = athlete("a1223-run")
        switch.override("v3")
        upperLowerPlan(user)
        benchHistory(user, 4)
        val first = exerciseIn(ok(dayApi(1)), bench().id)
        val s = logSession(user, 0, Entry(bench(), 90.0, 8), status = SessionStatus.IN_PROGRESS, startUtc = AppTime.utcNow().minusMinutes(20))
        // 세트를 하기 전에 받은 처방이어야 연결된다(#12) — 발행 시각을 세션 시작 앞으로
        jdbc.update("update reco_prescriptions set issued_at = ? where id = ?",
            java.sql.Timestamp.valueOf(s.startTime.minusMinutes(1)), first.path("prescription_id").asLong())
        linker.link(user.id, s.id)
        // 그 사이 다른 기록이 생겨 새 계산값이 달라져도
        logSession(user, 1, Entry(bench(), 80.0, 8), startUtc = AppTime.utcNow().minusDays(1))
        val again = exerciseIn(ok(dayApi(1)), bench().id)
        assertEquals(first.path("prescription_id").asLong(), again.path("prescription_id").asLong())
        assertEquals(first.path("suggested_weight").asDouble(), again.path("suggested_weight").asDouble())
    }

    @Test
    fun `completed sets of an idle open session count as evidence`() {
        val user = athlete("a1223-stale")
        switch.override("v3")
        upperLowerPlan(user)
        benchHistory(user, 10)
        val before = facade.exercise(user.id, bench().id)!!.rx.loadKg!!
        logSession(user, 0, Entry(bench(), 80.0, 8), status = SessionStatus.IN_PROGRESS, startUtc = AppTime.utcNow().minusHours(8))
        assertNotEquals(before, facade.exercise(user.id, bench().id)!!.rx.loadKg!!)
    }

    @Test
    fun `chat recommendation gives the same supplement sets as the day screen`() {
        val user = athlete("a1223-chat")
        switch.override("v3")
        val plan = upperLowerPlan(user)
        // 홈에서 상체 Day 를 직접 고른 상태 — 오늘 화면이 Day 1 이다
        plan.currentDay = 1
        plan.currentDaySetAt = AppTime.utcNow()
        planRepository.save(plan)
        logSession(user, 21, Entry(squat(), 80.0, 6), Entry(deadlift(), 100.0, 5))
        for (d in listOf(15L, 11L, 7L, 3L)) {
            logSession(user, d, Entry(bench(), 60.0, 8), Entry(dumbbellBench(), 20.0, 10), Entry(lateralRaise(), 10.0, 12), Entry(plank(), 0.0, 45))
        }
        val day = ok(dayApi(1))
        val extra = day.path("exercises").first { it.path("catch_up").asBoolean() }
        val id = extra.path("exercise_id").asLong()
        val rec = AIWorkoutDetail(
            workoutId = "t", name = "x", duration = 45, difficulty = "intermediate",
            exercises = listOf(AIExerciseDetail(exerciseId = "$id", name = "x", sets = 4, reps = "8", rest = 90, order = 1)),
            estimatedCalories = 300, targetMuscles = listOf("LEGS"), equipment = listOf("BARBELL"),
        )
        val applied = aiAnalysisService.applyReco3(user.id, "ko", rec).exercises.single()
        assertEquals(extra.path("sets").asInt(), applied.sets)
        assertEquals(extra.path("suggested_weight").asDouble(), applied.suggestedWeight)
    }

    @Test
    fun `no open running session is used as evidence while another is open`() {
        val user = athlete("a1223-two")
        switch.override("v3")
        upperLowerPlan(user)
        benchHistory(user, 10)
        val before = facade.exercise(user.id, bench().id)!!.rx.loadKg!!
        logSession(user, 0, Entry(bench(), 100.0, 8), status = SessionStatus.IN_PROGRESS, startUtc = AppTime.utcNow().minusMinutes(90))
        startSession(user, squat(), minutesAgo = 5)
        assertEquals(before, facade.exercise(user.id, bench().id)!!.rx.loadKg!!)
    }

    @Test
    fun `a completed session dated in the future does not cancel the day the user picked`() {
        val user = athlete("a1223-future")
        switch.override("v3")
        val plan = upperLowerPlan(user)
        logSession(user, 0, Entry(bench(), 60.0, 8), startUtc = AppTime.utcNow().plusDays(3))
        plan.currentDay = 2
        plan.currentDaySetAt = AppTime.utcNow()
        planRepository.save(plan)
        assertEquals(2, facade.effectiveDay(facade.load(user.id, "ko", emptyList())))
    }
}
