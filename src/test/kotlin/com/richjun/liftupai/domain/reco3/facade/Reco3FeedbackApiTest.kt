package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.workout.entity.WorkoutSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * POST /api/v2/reco/feedback: v2 는 404, 세션을 주면 그 세션·없으면 진행 중 세션의 종목 행에 바로, 세션이 없으면 원본만 두었다가
 * 다음 저장 때 연결, 잘못된 요청은 400, 남의 처방 id 는 버린다.
 */
class Reco3FeedbackApiTest : Reco3TestSupport() {
    @Autowired private lateinit var feedbackRepository: RecoFeedbackRepository

    private fun v3User(prefix: String): User = athlete(prefix).also {
        switch.override("v2", "${it.id}")
        upperLowerPlan(it)
    }

    private fun feedback(body: String) = postJson("/api/v2/reco/feedback", body)

    private fun row(session: WorkoutSession, exerciseId: Long) =
        workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id).first { it.exercise.id == exerciseId }

    @Test
    fun `v2 users get 404 and nothing is stored`() {
        val user = athlete("fb-v2")
        val r = feedback("""{"exercise_id":${bench().id},"effort":"EASY","stage":"FIRST_SET"}""")
        assertEquals(404, r.status)
        assertEquals("NOT_FOUND", body(r).path("error").path("code").asText())
        assertTrue(feedbackRepository.findAll().none { it.userId == user.id })
    }

    @Test
    fun `feedback with a session id is written on that exercise row`() {
        val user = v3User("fb-session")
        val session = startSession(user, bench(), dumbbellBench())

        val first = ok(feedback("""{"session_id":${session.id},"exercise_id":${bench().id},"effort":"EASY","stage":"FIRST_SET"}"""))
        assertTrue(first.path("applied").asBoolean())
        assertEquals(session.id, first.path("session_id").asLong())
        assertTrue(first.path("feedback_id").asLong() > 0)
        ok(feedback("""{"session_id":${session.id},"exercise_id":${bench().id},"effort":"hard","stage":"exercise"}"""))

        val we = row(session, bench().id)
        assertEquals(1, we.firstSetEffort, "EASY = 1")
        assertEquals(3, we.effort, "HARD = 3 (대소문자 무관)")
        assertTrue(we.effortAt != null)
        assertNull(row(session, dumbbellBench().id).effort, "다른 종목은 그대로")
    }

    @Test
    fun `without a session id the active session is used`() {
        val user = v3User("fb-active")
        val session = startSession(user, bench())
        val r = ok(feedback("""{"exercise_id":${bench().id},"effort":"OK","stage":"EXERCISE"}"""))
        assertTrue(r.path("applied").asBoolean())
        assertEquals(session.id, r.path("session_id").asLong())
        assertEquals(2, row(session, bench().id).effort)
    }

    @Test
    fun `feedback before the exercise row exists is applied on the next save`() {
        val user = v3User("fb-pending")
        val pending = ok(feedback("""{"exercise_id":${bench().id},"effort":"HARD","stage":"FIRST_SET"}"""))
        assertFalse(pending.path("applied").asBoolean(), "세션이 없으면 원본만")
        assertTrue(pending.path("session_id").isNull)

        val session = startSession(user, minutesAgo = 5)
        val save = putJson(
            "/api/v2/workouts/${session.id}/update",
            """{"exercises":[{"exercise_id":${bench().id},"order_index":0,"sets":[{"set_number":1,"weight":60.0,"reps":8,"completed":true}]}]}""",
        )
        assertEquals(200, save.status, save.contentAsString.take(300))
        assertEquals(3, row(session, bench().id).firstSetEffort, "저장 때 연결")
        val stored = feedbackRepository.findById(pending.path("feedback_id").asLong()).orElseThrow()
        assertTrue(stored.applied)
        assertEquals(session.id, stored.sessionId)
    }

    @Test
    fun `invalid feedback requests are 400 validation errors`() {
        v3User("fb-invalid")
        val id = bench().id
        assertValidationError(feedback("""{"effort":"EASY","stage":"FIRST_SET"}"""), "exercise_id 없음")
        assertValidationError(feedback("""{"exercise_id":$id,"effort":"MEH","stage":"FIRST_SET"}"""), "effort 값")
        assertValidationError(feedback("""{"exercise_id":$id,"effort":"EASY","stage":"LATER"}"""), "stage 값")
        assertValidationError(feedback("""{"exercise_id":$id,"stage":"FIRST_SET"}"""), "effort 없음")
        assertValidationError(feedback("""{"exercise_id":9999999,"effort":"EASY","stage":"FIRST_SET"}"""), "없는 종목")
        assertValidationError(feedback("{}"), "빈 본문")
    }

    @Test
    fun `someone else's prescription or session is ignored`() {
        val other = v3User("fb-other")
        benchHistory(other)
        val foreignRx = exerciseIn(ok(dayApi(1)), bench().id).path("prescription_id").asLong()
        val foreignSession = startSession(other, bench())

        val user = v3User("fb-mine")
        switch.override("v2", "${other.id},${user.id}")
        val mine = startSession(user, bench())
        val r = ok(feedback(
            """{"session_id":${foreignSession.id},"exercise_id":${bench().id},"effort":"EASY","stage":"FIRST_SET","prescription_id":$foreignRx}"""
        ))
        assertEquals(mine.id, r.path("session_id").asLong(), "남의 세션 id 는 버리고 내 진행 중 세션으로")
        val stored = feedbackRepository.findById(r.path("feedback_id").asLong()).orElseThrow()
        assertNull(stored.prescriptionId, "남의 처방 id 는 저장하지 않는다")
        assertNull(row(foreignSession, bench().id).firstSetEffort, "남의 세션은 그대로")
        assertNull(row(mine, bench().id).prescriptionId)
    }
}
