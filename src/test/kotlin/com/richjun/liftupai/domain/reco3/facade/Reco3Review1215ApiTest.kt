package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.workout.entity.ExerciseSet
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.domain.workout.entity.WorkoutExercise
import com.richjun.liftupai.domain.workout.entity.WorkoutSession
import com.richjun.liftupai.global.time.AppTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * 교차 리뷰(2026-12-15)가 찾은 연결부 결함의 회귀 테스트: 부상, 미완료 세트, 같은 날 두 번째 운동, 새 응답 키.
 */
class Reco3Review1215ApiTest : Reco3TestSupport() {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var jdbc: org.springframework.jdbc.core.JdbcTemplate

    @Autowired private lateinit var linker: Reco3LinkWriter

    @Test
    fun `day response carries the new safety keys`() {
        val user = athlete("rv-keys")
        switch.override("v2", "${user.id}")
        upperLowerPlan(user)
        val e = ok(dayApi(1)).path("exercises").first()
        for (k in listOf("below_ladder", "quiet_check", "tempo", "swap", "swapped_from_exercise_id")) assertTrue(e.has(k), "키 $k: $e")
        val rx = ok(rxApi(bench().id))
        for (k in listOf("below_ladder", "quiet_check", "tempo", "swap", "swapped_from_exercise_id")) assertTrue(rx.has(k), "rx 키 $k")
    }

    @Test
    fun `a knee injury keeps squats and deadlifts out of the catch-up`() {
        val user = athlete("rv-knee")
        switch.override("v2", "${user.id}")
        upperLowerPlan(user)
        logSession(user, 21, Entry(squat(), 80.0, 6), Entry(deadlift(), 100.0, 5))
        for (d in listOf(15L, 11L, 7L, 3L)) {
            logSession(user, d, Entry(bench(), 60.0, 8), Entry(dumbbellBench(), 20.0, 10), Entry(lateralRaise(), 10.0, 12), Entry(plank(), 0.0, 45))
        }
        // 부상이 없으면 스쿼트가 보충으로 들어온다
        assertTrue(ok(dayApi(1)).path("exercises").any { it.path("catch_up").asBoolean() })
        val settings = settingsRepository.findByUser_Id(user.id).orElseThrow()
        settings.injuries = mutableSetOf("knee")
        settingsRepository.save(settings)
        val day = ok(dayApi(1))
        val ids = day.path("exercises").map { it.path("exercise_id").asLong() }
        assertFalse(day.path("exercises").any { it.path("catch_up").asBoolean() }, "무릎 부상이면 하체 보충 없음: $ids")
        assertFalse(squat().id in ids || deadlift().id in ids, "$ids")
    }

    /**
     * 13장 6-2: 첫 세트가 쉬워 올렸다가 못 채운(완료 표시 없는) 세트는 "그 무게는 안 됐다"는 근거다.
     * 로더가 완료 세트만 읽던 때는 이 세트가 사라져, 다음 처방이 실패한 무게보다 무거워졌다.
     */
    @Test
    fun `an unfinished heavier set after an easy first set caps the next prescription`() {
        val user = athlete("rv-unfinished")
        switch.override("v2", "${user.id}")
        upperLowerPlan(user)
        logSession(user, 9, Entry(bench(), 40.0, 10))
        val rxId = ok(rxApi(bench().id)).path("prescription_id").asLong()
        val issued = prescriptionRepository.findById(rxId).orElseThrow()
        val rxLoad = issued.loadKg!!
        val target = issued.targetReps

        val start = AppTime.utcNow().minusDays(2)
        val session = sessionRepository.save(WorkoutSession(user = user, startTime = start, endTime = start.plusMinutes(50), duration = 50, status = SessionStatus.COMPLETED))
        val we = workoutExerciseRepository.save(WorkoutExercise(session = session, exercise = bench(), orderInSession = 0).apply {
            prescriptionId = rxId; firstSetEffort = Reco3InputLoader.effortCode(com.richjun.liftupai.domain.reco3.engine.Effort.EASY)
        })
        val heavier = rxLoad + 15.0
        setRepository.save(ExerciseSet(workoutExercise = we, setNumber = 1, weight = rxLoad, reps = target, completed = true, completedAt = start.plusMinutes(5)))
        setRepository.save(ExerciseSet(workoutExercise = we, setNumber = 2, weight = heavier, reps = target - 6, completed = false, completedAt = null))
        setRepository.save(ExerciseSet(workoutExercise = we, setNumber = 3, weight = heavier, reps = 0, completed = false, completedAt = null))

        val next = ok(rxApi(bench().id))
        val load = next.path("suggested_weight").asDouble()
        assertTrue(load < heavier, "못 채운 ${heavier}kg 보다 가볍다: $load (${next.path("reason").path("text").asText()})")
        assertTrue(load > rxLoad, "쉬웠던 ${rxLoad}kg 보다는 무겁다: $load")
    }

    @Test
    fun `a second workout on the same day does not take the morning prescription`() {
        val user = athlete("rv-twice")
        switch.override("v2", "${user.id}")
        upperLowerPlan(user)
        benchHistory(user, 4)
        val morningRx = exerciseIn(ok(dayApi(1)), bench().id).path("prescription_id").asLong()

        val morning = logSession(user, 0, Entry(bench(), 60.0, 8), startUtc = AppTime.utcNow().minusHours(9))
        issuedBefore(morning, morningRx)
        linker.link(user.id, morning.id)
        assertEquals(morning.id, prescriptionRepository.findById(morningRx).orElseThrow().sessionId)

        val evening = logSession(user, 0, Entry(bench(), 60.0, 12), startUtc = AppTime.utcNow().minusMinutes(30))
        linker.link(user.id, evening.id)
        val we = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(evening.id).first()
        assertNotEquals(morningRx, we.prescriptionId, "저녁 세션이 오전 처방을 가져가지 않는다")
        assertEquals(morning.id, prescriptionRepository.findById(morningRx).orElseThrow().sessionId)
    }

    @Test
    fun `a prescription already taken by a session is not reused for a new screen`() {
        val user = athlete("rv-reuse")
        switch.override("v2", "${user.id}")
        upperLowerPlan(user)
        benchHistory(user, 4)
        val first = exerciseIn(ok(dayApi(1)), bench().id).path("prescription_id").asLong()
        // 운동 중(진행 중 세션의 세트는 근거에서 빠져 처방 값이 그대로다)에 저장해 처방이 그 세션에 붙었다
        val s = logSession(user, 0, Entry(bench(), 60.0, 8), status = SessionStatus.IN_PROGRESS, startUtc = AppTime.utcNow().minusMinutes(20))
        issuedBefore(s, first)
        linker.link(user.id, s.id)
        assertEquals(s.id, prescriptionRepository.findById(first).orElseThrow().sessionId)
        // 운동 중에는 연결된 줄을 그대로 답하고(16장), 끝난 뒤의 새 화면에는 다시 내주지 않는다.
        s.status = SessionStatus.COMPLETED
        sessionRepository.save(s)
        val again = exerciseIn(ok(dayApi(1)), bench().id).path("prescription_id").asLong()
        assertNotEquals(first, again, "이미 세션에 붙은 처방 줄을 다시 내주지 않는다")
    }

    /** 세트를 하기 전에 받은 처방이어야 연결된다 — 발행 시각을 세션 시작 앞으로 */
    private fun issuedBefore(session: WorkoutSession, rxId: Long) {
        jdbc.update("update reco_prescriptions set issued_at = ? where id = ?", java.sql.Timestamp.valueOf(session.startTime.minusMinutes(1)), rxId)
    }
}
