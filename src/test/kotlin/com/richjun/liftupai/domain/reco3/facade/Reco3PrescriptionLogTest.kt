package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.workout.entity.WorkoutSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant

/**
 * 처방 기록과 저장 시 연결: 같은 값 재사용, 값이 바뀌면 새 줄, shadow 는 엔진 입력·연결에서 제외,
 * /update · /complete · /sets/update 저장 뒤 prescription_id · prescribed_weight/reps · edited, 기존 연결 유지, v2 는 연결 안 함.
 */
class Reco3PrescriptionLogTest : Reco3TestSupport() {
    @Autowired private lateinit var store: Reco3Store
    @Autowired private lateinit var facade: Reco3Facade
    @Autowired private lateinit var tx: TransactionTemplate

    private fun rows(userId: Long) = prescriptionRepository.findAll().filter { it.userId == userId }

    private class Rx(val id: Long, val load: Double, val reps: Int)

    private fun benchRx(): Rx {
        val e = exerciseIn(ok(dayApi(1)), bench().id)
        return Rx(e.path("prescription_id").asLong(), e.path("suggested_weight").asDouble(), e.path("target_reps").asInt())
    }

    private fun v3User(prefix: String): User = athlete(prefix).also {
        switch.override("v2", "${it.id}")
        upperLowerPlan(it)
        benchHistory(it)
    }

    private fun benchRow(session: WorkoutSession) =
        workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id).first { it.exercise.id == bench().id }

    private fun setsOf(session: WorkoutSession) = setRepository.findByWorkoutExerciseId(benchRow(session).id).sortedBy { it.setNumber }

    private fun updateBody(exerciseId: Long, vararg sets: Triple<Double, Int, Boolean>) = """
        {"exercises":[{"exercise_id":$exerciseId,"order_index":0,"sets":[${
        sets.mapIndexed { i, (w, r, c) -> """{"set_number":${i + 1},"weight":$w,"reps":$r,"completed":$c}""" }.joinToString(",")
    }]}]}
    """.trimIndent()

    @Test
    fun `same values on the same day reuse the stored prescription`() {
        val user = v3User("rxlog-reuse")
        val first = ok(dayApi(1)).path("exercises").map { it.path("prescription_id").asLong() }
        val count = rows(user.id).size
        val second = ok(dayApi(1)).path("exercises").map { it.path("prescription_id").asLong() }
        assertEquals(first, second, "같은 날 같은 처방이면 같은 id")
        assertEquals(count, rows(user.id).size, "새 줄을 쓰지 않는다")
        assertEquals(first.size, count)
    }

    @Test
    fun `a changed prescription gets a new row and unchanged ones are reused`() {
        val user = v3User("rxlog-change")
        val before = ok(dayApi(1))
        val benchBefore = exerciseIn(before, bench().id)
        val plankBefore = exerciseIn(before, plank().id).path("prescription_id").asLong()

        store.saveWorkingWeight(user.id, bench().id, benchBefore.path("suggested_weight").asDouble() + 20.0, 5)
        val after = ok(dayApi(1))
        val benchAfter = exerciseIn(after, bench().id)
        assertNotEquals(benchBefore.path("suggested_weight").asDouble(), benchAfter.path("suggested_weight").asDouble(), "내 무게가 처방을 바꾼다")
        assertNotEquals(benchBefore.path("prescription_id").asLong(), benchAfter.path("prescription_id").asLong())
        assertEquals(plankBefore, exerciseIn(after, plank().id).path("prescription_id").asLong(), "바뀌지 않은 종목은 재사용")
        assertEquals(before.path("exercises").size() + 1, rows(user.id).size)
    }

    @Test
    fun `shadow prescriptions are never linked and never become engine input`() {
        val user = athlete("rxlog-shadow")
        upperLowerPlan(user)
        benchHistory(user)
        switch.override("shadow")
        ok(dayApi(1))
        val shadowRows = rows(user.id)
        assertTrue(shadowRows.isNotEmpty() && shadowRows.all { it.shadow })

        // 같은 사용자를 v3 로 켜고 저장해도 shadow 처방에는 연결하지 않는다
        switch.override("shadow", "${user.id}")
        val session = startSession(user, bench(), minutesAgo = 20)
        assertEquals(200, putJson("/api/v2/workouts/${session.id}/update", updateBody(bench().id, Triple(60.0, 8, true))).status)
        assertNull(benchRow(session).prescriptionId, "shadow 처방은 연결 후보가 아니다")
        assertTrue(rows(user.id).all { it.sessionId == null })

        // 누가 shadow id 를 직접 적어 넣어도 엔진 입력(IssuedRx)에는 들어가지 않는다
        tx.executeWithoutResult {
            val we = workoutExerciseRepository.findById(benchRow(session).id).orElseThrow()
            we.prescriptionId = shadowRows.first { r -> r.exerciseId == bench().id }.id
        }
        val history = facade.load(user.id).input.history.filter { it.sessionId == session.id }
        assertTrue(history.isNotEmpty())
        assertTrue(history.all { it.rx == null }, "shadow 처방은 IssuedRx 가 아니다")
    }

    @Test
    fun `update save links the prescription and marks edited sets`() {
        val user = v3User("rxlog-update")
        val rx = benchRx()
        val session = startSession(user, bench(), minutesAgo = 30)
        val r = putJson(
            "/api/v2/workouts/${session.id}/update",
            updateBody(bench().id, Triple(rx.load, rx.reps, true), Triple(rx.load + 2.5, rx.reps, true), Triple(rx.load, rx.reps, false)),
        )
        assertEquals(200, r.status, r.contentAsString.take(300))

        assertEquals(rx.id, benchRow(session).prescriptionId)
        val sets = setsOf(session)
        assertEquals(3, sets.size)
        sets.forEach {
            assertEquals(rx.load, it.prescribedWeight!!, 0.001)
            assertEquals(rx.reps, it.prescribedReps)
        }
        assertEquals(false, sets[0].edited, "처방 무게 그대로")
        assertEquals(true, sets[1].edited, "무게를 바꿨다")
        assertNull(sets[2].edited, "완료하지 않은 세트는 판단하지 않는다")

        val saved = sessionRepository.findById(session.id).orElseThrow()
        assertEquals(planRepository.findAll().first { it.user.id == user.id }.id, saved.planId)
        assertEquals(1, saved.planDayNumber)
        assertEquals(session.id, prescriptionRepository.findById(rx.id).orElseThrow().sessionId)
    }

    @Test
    fun `complete save links the prescription`() {
        val user = v3User("rxlog-complete")
        val rx = benchRx()
        val session = startSession(user, bench(), minutesAgo = 45)
        val body = """{"exercises":[{"exercise_id":${bench().id},"sets":[
            {"weight":${rx.load},"reps":${rx.reps},"completed":true},
            {"weight":${rx.load - 5.0},"reps":${rx.reps},"completed":true}]}],"duration":45}"""
        val r = putJson("/api/v2/workouts/${session.id}/complete", body)
        assertEquals(200, r.status, r.contentAsString.take(300))

        assertEquals(rx.id, benchRow(session).prescriptionId)
        val sets = setsOf(session)
        assertEquals(listOf(false, true), sets.map { it.edited })
        assertTrue(sets.all { it.prescribedReps == rx.reps })
        assertTrue(user.id > 0)
    }

    @Test
    fun `single set update links the prescription`() {
        val user = v3User("rxlog-set")
        val rx = benchRx()
        val session = startSession(user, bench(), minutesAgo = 10)
        val r = postJson(
            "/api/v2/workouts/${session.id}/sets/update",
            """{"exercise_id":${bench().id},"set_number":1,"weight":${rx.load},"reps":${rx.reps},"completed":true,"completed_at":"${Instant.now()}"}""",
        )
        assertEquals(200, r.status, r.contentAsString.take(300))
        assertEquals(rx.id, benchRow(session).prescriptionId)
        assertEquals(false, setsOf(session).single().edited)
        assertTrue(user.id > 0)
    }

    @Test
    fun `an existing link is kept when a newer prescription appears`() {
        val user = v3User("rxlog-keep")
        val rx = benchRx()
        val session = startSession(user, bench(), minutesAgo = 30)
        putJson("/api/v2/workouts/${session.id}/update", updateBody(bench().id, Triple(rx.load, rx.reps, true)))
        assertEquals(rx.id, benchRow(session).prescriptionId)

        store.saveWorkingWeight(user.id, bench().id, rx.load + 20.0, 5)
        val newer = benchRx()
        assertNotEquals(rx.id, newer.id)
        putJson("/api/v2/workouts/${session.id}/update", updateBody(bench().id, Triple(rx.load, rx.reps, true), Triple(rx.load, rx.reps, true)))
        assertEquals(rx.id, benchRow(session).prescriptionId, "운동 중 연결된 처방은 바뀌지 않는다")
        assertEquals(2, setsOf(session).count { it.prescribedWeight == rx.load })
    }

    @Test
    fun `v2 users are never linked even when rows exist`() {
        val user = v3User("rxlog-v2")
        val rx = benchRx()
        switch.override("v2")
        val session = startSession(user, bench(), minutesAgo = 30)
        val r = putJson("/api/v2/workouts/${session.id}/update", updateBody(bench().id, Triple(rx.load, rx.reps, true)))
        assertEquals(200, r.status)
        assertNull(benchRow(session).prescriptionId)
        assertTrue(setsOf(session).all { it.prescribedWeight == null && it.edited == null })
        assertNull(sessionRepository.findById(session.id).orElseThrow().planDayNumber)
    }
}
