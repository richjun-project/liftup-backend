package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.user.entity.ExperienceLevel
import com.richjun.liftupai.domain.workout.entity.Exercise
import com.richjun.liftupai.domain.workout.entity.WorkoutSession
import com.richjun.liftupai.domain.workout.entity.WorkoutType
import com.richjun.liftupai.global.time.AppTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDateTime
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors

/** 2026-12-23 감사 #12 · #19 · #25 와 운동 중 Day 재조회(12-16 운영 사례). */
class Reco3LinkSwapReviewTest : Reco3TestSupport() {
    @Autowired private lateinit var store: Reco3Store
    @Autowired private lateinit var jdbc: JdbcTemplate

    private fun v3User(prefix: String): User = athlete(prefix).also {
        switch.override("v2", "${it.id}")
        upperLowerPlan(it)
        benchHistory(it)
    }

    private fun rxId(exercise: Exercise) = ok(rxApi(exercise.id)).path("prescription_id").asLong()

    private fun dayRxId(exercise: Exercise) = exerciseIn(ok(dayApi(1)), exercise.id).path("prescription_id").asLong()

    /** 처방이 [at] 에 나온 것으로 */
    private fun issuedAt(at: LocalDateTime, vararg ids: Long) =
        ids.forEach { jdbc.update("update reco_prescriptions set issued_at = ? where id = ?", Timestamp.valueOf(at), it) }

    private fun row(session: WorkoutSession, exercise: Exercise) =
        workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id).first { it.exercise.id == exercise.id }

    private class Done(val exercise: Exercise, val secondsAgo: Long?)

    private fun update(session: WorkoutSession, vararg list: Done) {
        val body = list.mapIndexed { i, d ->
            val done = d.secondsAgo?.let { ""","completed":true,"completed_at":"${Instant.now().minusSeconds(it)}"""" } ?: ""","completed":false"""
            """{"exercise_id":${d.exercise.id},"order_index":$i,"sets":[{"set_number":1,"weight":40.0,"reps":10$done}]}"""
        }.joinToString(",")
        val r = putJson("/api/v2/workouts/${session.id}/update", """{"exercises":[$body]}""")
        assertEquals(200, r.status, r.contentAsString.take(300))
    }

    @Test
    fun `an exercise swapped in mid-workout links what was shown then, not the preview from before`() {
        val user = v3User("lk-swap")
        row()
        val preview = rxId(row())
        val session = startSession(user, bench(), minutesAgo = 20)
        issuedAt(session.startTime.minusMinutes(5), preview)

        ok(putWorkingWeight(row().id, """{"load_kg":40,"reps":10}"""))
        val atSwap = rxId(row())
        assertNotEquals(preview, atSwap)
        workoutExerciseRepository.save(com.richjun.liftupai.domain.workout.entity.WorkoutExercise(session = session, exercise = row(), orderInSession = 1))
        update(session, Done(bench(), null), Done(row(), 0))

        assertEquals(atSwap, row(session, row()).prescriptionId)
    }

    @Test
    fun `a day refetch during the workout never replaces the linked prescription`() {
        val user = v3User("lk-keep")
        val first = dayRxId(bench())
        val session = startSession(user, bench(), minutesAgo = 30)
        issuedAt(session.startTime.minusMinutes(1), first)
        update(session, Done(bench(), 600))
        assertEquals(first, row(session, bench()).prescriptionId)

        store.saveWorkingWeight(user.id, bench().id, 90.0, 5)
        val again = dayRxId(bench())
        assertNotEquals(first, again)
        update(session, Done(bench(), 600))
        val r = putJson("/api/v2/workouts/${session.id}/complete",
            """{"exercises":[{"exercise_id":${bench().id},"sets":[{"weight":60,"reps":8,"completed":true}]}],"duration":30}""")
        assertEquals(200, r.status, r.contentAsString.take(300))

        assertEquals(first, row(session, bench()).prescriptionId)
        assertNull(prescriptionRepository.findById(again).orElseThrow().sessionId)
    }

    @Test
    fun `a refetch just after the first set does not take over an unlinked planned exercise`() {
        val user = v3User("lk-early")
        val first = dayRxId(bench())
        val session = startSession(user, bench(), minutesAgo = 4)
        issuedAt(session.startTime.minusMinutes(1), first)
        store.saveWorkingWeight(user.id, bench().id, 90.0, 5)
        assertNotEquals(first, dayRxId(bench()))
        update(session, Done(bench(), 120)) // 첫 세트는 재조회보다 먼저

        assertEquals(first, row(session, bench()).prescriptionId)
    }

    @Test
    fun `a prescription issued after the sets were done is never attached to them`() {
        val user = v3User("lk-after")
        row()
        val session = startSession(user, row(), minutesAgo = 30)
        update(session, Done(row(), 600))
        assertNull(row(session, row()).prescriptionId)
        rxId(row()) // 운동 중 재조회(첫 세트 뒤)
        update(session, Done(row(), 600))

        assertNull(row(session, row()).prescriptionId)
    }

    @Test
    fun `replacing a move the engine swapped in changes the day on screen, not another day that has it`() {
        val user = athlete("lk-day", level = ExperienceLevel.NOVICE, gender = "female")
        switch.override("v2", "${user.id}")
        val profile = profileRepository.findByUser_Id(user.id).orElseThrow()
        profile.bodyInfo!!.weight = 45.0
        profileRepository.save(profile)
        dumbbellBench(); curl(); lateralRaise()
        val plan = plan(user,
            Triple("A", WorkoutType.UPPER, listOf(bench(), curl())),
            Triple("B", WorkoutType.UPPER, listOf(squat())))
        val shown = ok(dayApi(1)).path("exercises").first()
        assertEquals(bench().id, shown.path("swapped_from_exercise_id").asLong(), "$shown")
        // Day 2 에는 화면에 대신 나온 그 종목이 원래부터 들어 있다
        val shownId = shown.path("exercise_id").asLong()
        val day2 = planDayRepository.findByPlanIdOrderByDayNumber(plan.id)[1]
        val row2 = planDayExerciseRepository.findByPlanDayIdOrderByOrderInDay(day2.id).single()
        row2.exercise = exerciseRepository.findById(shownId).orElseThrow()
        planDayExerciseRepository.save(row2)

        val r = postJson("/api/v2/programs/enrollment/override",
            """{"original_exercise_id":$shownId,"substitute_exercise_id":${lateralRaise().id}}""")
        assertEquals(200, r.status, r.contentAsString.take(300))

        val days = planDayRepository.findByPlanIdOrderByDayNumber(plan.id)
            .map { d -> planDayExerciseRepository.findByPlanDayIdWithExerciseOrderByOrderInDay(d.id).map { it.exercise.id } }
        assertEquals(listOf(lateralRaise().id, curl().id), days[0])
        assertEquals(listOf(shownId), days[1])
    }

    private fun race(times: Int, block: (Int) -> Unit) {
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(times) { n ->
                val barrier = CyclicBarrier(2)
                (0..1).map { pool.submit { barrier.await(); block(n * 2 + it) } }.forEach { it.get() }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `concurrent first saves of my weight keep one row per day`() {
        val user = v3User("lk-race")
        val ids = listOf(bench(), dumbbellBench(), squat(), deadlift(), row(), curl()).map { it.id }
        race(ids.size) { i -> store.saveWorkingWeight(user.id, ids[i / 2], if (i % 2 == 0) 40.0 else 60.0, 8) }
        val rows = jdbc.queryForList("select exercise_id from reco_working_weights where user_id = ?", user.id)
        assertEquals(ids.size, rows.size)
        // 같은 날 다시 고치면 덮어쓴다
        assertEquals(70.0, store.saveWorkingWeight(user.id, ids[0], 70.0, 6).loadKg, 0.001)
    }

    @Test
    fun `concurrent catch-up dismissals keep one row per day`() {
        val user = v3User("lk-dismiss")
        val ids = listOf(bench(), dumbbellBench(), squat(), deadlift(), row(), curl()).map { it.id }
        race(ids.size) { i -> store.dismissCatchUp(user.id, ids[i / 2]) }
        assertEquals(ids.size, jdbc.queryForList("select exercise_id from reco_catch_up_dismissals where user_id = ?", user.id).size)
    }
}
