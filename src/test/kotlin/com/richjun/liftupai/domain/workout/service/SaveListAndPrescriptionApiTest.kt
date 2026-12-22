package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.reco3.facade.RecoPrescription
import com.richjun.liftupai.domain.reco3.facade.RecoPrescriptionRepository
import com.richjun.liftupai.domain.reco3.facade.Reco3LinkWriter
import com.richjun.liftupai.domain.workout.api.ApiTestSupport
import com.richjun.liftupai.domain.workout.entity.*
import com.richjun.liftupai.domain.workout.repository.*
import com.richjun.liftupai.global.time.AppTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import java.util.UUID

/** 12-23: 앱이 뺀 종목 지우기(final_list)와 저장 요청의 prescription_id */
class SaveListAndPrescriptionApiTest : ApiTestSupport() {
    @Autowired private lateinit var exerciseRepository: ExerciseRepository
    @Autowired private lateinit var sessionRepository: WorkoutSessionRepository
    @Autowired private lateinit var workoutExerciseRepository: WorkoutExerciseRepository
    @Autowired private lateinit var setRepository: ExerciseSetRepository
    @Autowired private lateinit var prescriptionRepository: RecoPrescriptionRepository
    @Autowired private lateinit var linkWriter: Reco3LinkWriter

    private fun exercise(): Exercise {
        val tag = UUID.randomUUID().toString().take(8)
        return exerciseRepository.save(Exercise(slug = "list-$tag", name = "List $tag", category = ExerciseCategory.BACK, equipment = Equipment.CABLE))
    }

    private fun session(user: User) = sessionRepository.save(
        WorkoutSession(user = user, startTime = AppTime.utcNow().minusMinutes(30), status = SessionStatus.IN_PROGRESS))

    private fun row(s: WorkoutSession, e: Exercise, order: Int, done: Boolean, addedBy: String? = null): WorkoutExercise {
        val row = workoutExerciseRepository.save(WorkoutExercise(session = s, exercise = e, orderInSession = order, addedBy = addedBy))
        setRepository.save(ExerciseSet(workoutExercise = row, setNumber = 1, weight = 20.0, reps = 10, completed = done,
            completedAt = if (done) AppTime.utcNow().minusMinutes(5) else null))
        return row
    }

    private fun rowIds(s: WorkoutSession) = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(s.id).map { it.id }.toSet()

    private fun send(method: String, path: String, body: String) =
        call((if (method == "PUT") put(path) else post(path)).contentType(MediaType.APPLICATION_JSON).content(body))

    private fun item(e: Exercise, rx: Long? = null) = """{"exercise_id":${e.id},"order_index":0,${rx?.let { "\"prescription_id\":$it," } ?: ""}
        "sets":[{"set_number":1,"weight":20,"reps":10,"completed":false}]}"""

    @Test
    fun `final_list 면 앱이 뺀 종목 중 한 세트도 안 한 것만 지운다`() {
        val user = newUser("list-final")
        loginAs(user)
        val (kept, removed, done, coachUnseen, coachSeen) = List(5) { exercise() }
        val s = session(user)
        val a = row(s, kept, 0, false)
        val b = row(s, removed, 1, false)
        val c = row(s, done, 2, true)
        val d = row(s, coachUnseen, 3, false, WorkoutExercise.ADDED_BY_COACH)
        val e = row(s, coachSeen, 4, false, WorkoutExercise.ADDED_BY_COACH)
        fun update(extra: String, items: String = item(kept)) = send("PUT", "/api/v2/workouts/${s.id}/update", """{"exercises":[$items]$extra}""")

        assertEquals(200, update("").status)
        assertEquals(setOf(a.id, b.id, c.id, d.id, e.id), rowIds(s), "옛 앱(표시 없음)은 지우지 않는다")

        assertEquals(200, update(""","final_list":true,"seen_coach_added_ids":[${e.id}]""").status)
        assertEquals(setOf(a.id, c.id, d.id), rowIds(s), "한 세트라도 한 종목, 앱이 아직 못 받은 코치 종목은 남는다")

        assertEquals(200, update(""","final_list":true""", "").status)
        assertEquals(setOf(c.id, d.id), rowIds(s), "전부 뺀 목록")
    }

    private fun rx(user: User, e: Exercise, minutesAgo: Long = 40, sessionId: Long? = null) = prescriptionRepository.save(RecoPrescription(
        userId = user.id, exerciseId = e.id, issuedAt = AppTime.utcNow().minusMinutes(minutesAgo), issuedDate = AppTime.utcNow().toLocalDate(),
        sessionId = sessionId, engineVersion = "v3", loadKg = 20.0, loadUnit = "STACK", targetReps = 10, repLo = 8, repHi = 12,
        sets = 3, restSeconds = 60, reasonCode = "COLD_START"))

    private fun linked(s: WorkoutSession) = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(s.id).single().prescriptionId

    @Test
    fun `저장 요청의 prescription_id 를 적고 linker 는 그대로 둔다`() {
        val user = newUser("rx-save")
        loginAs(user)
        val e = exercise()
        val s = session(user)
        val seen = rx(user, e, minutesAgo = 40)
        rx(user, e, minutesAgo = 35) // 시간으로 추정하면 이쪽을 고른다

        assertEquals(200, send("PUT", "/api/v2/workouts/${s.id}/update", """{"exercises":[${item(e, seen.id)}]}""").status)
        assertEquals(seen.id, linked(s))
        linkWriter.link(user.id, s.id)
        assertEquals(seen.id, linked(s))
        assertEquals(s.id, prescriptionRepository.findById(seen.id).get().sessionId)
    }

    @Test
    fun `complete 와 sets-update 도 prescription_id 를 받는다`() {
        val user = newUser("rx-paths")
        loginAs(user)
        val e = exercise()
        val s1 = session(user)
        val one = rx(user, e)
        send("POST", "/api/v2/workouts/${s1.id}/sets/update",
            """{"exercise_id":${e.id},"prescription_id":${one.id},"set_number":1,"weight":20,"reps":10,"completed":true,"completed_at":"${AppTime.utcNow()}"}""")
        assertEquals(one.id, linked(s1))

        val s2 = session(user)
        val two = rx(user, e)
        assertEquals(200, send("PUT", "/api/v2/workouts/${s2.id}/complete",
            """{"duration":30,"exercises":[{"exercise_id":${e.id},"prescription_id":${two.id},"sets":[{"weight":20,"reps":10}]}]}""").status)
        assertEquals(two.id, linked(s2))
    }

    @Test
    fun `남의 처방·다른 종목·다른 세션에 붙은 처방 번호는 무시한다`() {
        val user = newUser("rx-bad")
        val other = newUser("rx-bad-other")
        loginAs(user)
        val e = exercise()
        val elsewhere = session(user)
        val s = session(user)
        listOf(rx(other, e).id, rx(user, exercise()).id, rx(user, e, sessionId = elsewhere.id).id, 999_999_999L).forEach { id ->
            assertEquals(200, send("PUT", "/api/v2/workouts/${s.id}/update", """{"exercises":[${item(e, id)}]}""").status)
            assertNull(linked(s), "처방 $id")
        }
    }
}
