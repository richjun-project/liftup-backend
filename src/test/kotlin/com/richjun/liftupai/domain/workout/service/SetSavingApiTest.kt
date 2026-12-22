package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.ai.agent.CoachToolContext
import com.richjun.liftupai.domain.ai.agent.CoachToolbox
import com.richjun.liftupai.domain.ai.service.ChatSafetyService
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.user.entity.UserProfile
import com.richjun.liftupai.domain.user.repository.UserProfileRepository
import com.richjun.liftupai.domain.workout.api.ApiTestSupport
import com.richjun.liftupai.domain.workout.entity.*
import com.richjun.liftupai.domain.workout.repository.*
import com.richjun.liftupai.global.time.AppTime
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import java.time.Duration
import java.time.ZoneId
import java.util.UUID

/** 12-23 엔진 교차 리뷰: 세트 저장 경로의 값 검증·멱등·구버전 수정·채팅 기록 */
class SetSavingApiTest : ApiTestSupport() {
    @Autowired private lateinit var exerciseRepository: ExerciseRepository
    @Autowired private lateinit var sessionRepository: WorkoutSessionRepository
    @Autowired private lateinit var workoutExerciseRepository: WorkoutExerciseRepository
    @Autowired private lateinit var setRepository: ExerciseSetRepository
    @Autowired private lateinit var personalRecordRepository: PersonalRecordRepository
    @Autowired private lateinit var profileRepository: UserProfileRepository
    @Autowired private lateinit var toolbox: CoachToolbox

    private val mapper = jacksonObjectMapper()

    private fun exercise(slug: String = "set-${UUID.randomUUID().toString().take(8)}"): Exercise =
        exerciseRepository.findAll().firstOrNull { it.slug == slug }
            ?: exerciseRepository.save(Exercise(slug = slug, name = slug, category = ExerciseCategory.BACK, equipment = Equipment.MACHINE))

    private fun session(user: User, status: SessionStatus = SessionStatus.IN_PROGRESS) =
        sessionRepository.save(WorkoutSession(user = user, startTime = AppTime.utcNow().minusMinutes(60), status = status,
            closeReason = if (status == SessionStatus.COMPLETED) "USER_FINISH" else null))

    private fun best(user: User, e: Exercise, kg: Double) =
        personalRecordRepository.save(PersonalRecord(user = user, exercise = e, weight = kg, reps = 10, date = AppTime.utcNow().minusDays(3)))

    private fun sets(sessionId: Long) = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sessionId)
        .flatMap { setRepository.findByWorkoutExerciseId(it.id) }

    private fun send(method: String, path: String, body: String) =
        call((if (method == "PUT") put(path) else post(path)).contentType(MediaType.APPLICATION_JSON).content(body))

    private fun complete(sessionId: Long, e: Exercise, weight: Double) = send("PUT", "/api/v2/workouts/$sessionId/complete",
        """{"duration":60,"exercises":[{"exercise_id":${e.id},"sets":[{"weight":$weight,"reps":10}]}]}""")

    @Test
    fun `말이 안 되는 값은 어느 저장 경로에서도 잘라 넣지 않고 거절한다`() {
        val user = newUser("set-absurd")
        loginAs(user)
        val e = exercise()
        val s = session(user)

        listOf(5000.0, -10.0).forEach { w ->
            assertEquals(400, complete(s.id, e, w).status, "complete $w")
            assertEquals(400, send("PUT", "/api/v2/workouts/${s.id}/update",
                """{"exercises":[{"exercise_id":${e.id},"order_index":0,"sets":[{"set_number":1,"weight":$w,"reps":10,"completed":true}]}]}""").status, "update $w")
            assertEquals(400, send("POST", "/api/v2/workouts/${s.id}/sets/update",
                """{"exercise_id":${e.id},"set_number":1,"weight":$w,"reps":10,"completed":true,"completed_at":"${AppTime.utcNow()}"}""").status, "sets/update $w")
            assertEquals(400, send("PUT", "/api/workouts/${s.id}", """{"exercises":[{"exercise_id":${e.id},"sets":[{"weight":$w,"reps":10}]}]}""").status, "old PUT $w")
        }

        assertEquals(0, sets(s.id).size)
        assertEquals(SessionStatus.IN_PROGRESS, sessionRepository.findById(s.id).get().status)
    }

    @Test
    fun `최고 기록의 3배를 넘는 무게는 적은 대로 남기되 개인 기록으로 삼지 않는다`() {
        val user = newUser("set-outlier")
        loginAs(user)
        val e = exercise()
        best(user, e, 40.0)
        val s = session(user)

        assertEquals(200, complete(s.id, e, 300.0).status)

        assertEquals(300.0, sets(s.id).single().weight)
        assertEquals(40.0, personalRecordRepository.findTopByUserAndExerciseOrderByWeightDesc(user, e)!!.weight)
    }

    @Test
    fun `같은 세트를 다시 보내면 행이 늘지 않고 고쳐진다`() {
        val user = newUser("set-resend")
        loginAs(user)
        val e = exercise()
        val s = session(user)
        fun tap(set: Int, reps: Int) = send("POST", "/api/v2/workouts/${s.id}/sets/update",
            """{"exercise_id":${e.id},"set_number":$set,"weight":20,"reps":$reps,"completed":true,"completed_at":"${AppTime.utcNow()}"}""")

        val first = body(tap(1, 10)).path("data")
        val again = body(tap(1, 8)).path("data")
        tap(2, 8)

        assertEquals(listOf(1 to 8, 2 to 8), sets(s.id).map { it.setNumber to it.reps }.sortedBy { it.first })
        assertEquals(first.path("set_id").asLong(), again.path("set_id").asLong())
    }

    @Test
    fun `구버전 앱의 수정은 완료 표시·피드백·처방 연결을 지우지 않는다`() {
        val user = newUser("set-oldput")
        loginAs(user)
        val e = exercise()
        val s = session(user, SessionStatus.COMPLETED)
        val row = workoutExerciseRepository.save(WorkoutExercise(session = s, exercise = e, orderInSession = 0, prescriptionId = 77L, effort = 2))
        val old = setRepository.save(ExerciseSet(workoutExercise = row, setNumber = 1, weight = 60.0, reps = 10, completed = true,
            completedAt = AppTime.utcNow().minusMinutes(30).withNano(0), prescribedWeight = 60.0, prescribedReps = 10))

        val res = send("PUT", "/api/workouts/${s.id}",
            """{"exercises":[{"exercise_id":${e.id},"sets":[{"weight":62.5,"reps":10},{"weight":62.5,"reps":9}]}]}""")

        assertEquals(200, res.status)
        val kept = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(s.id).single()
        assertEquals(row.id, kept.id)
        assertEquals(77L, kept.prescriptionId)
        assertEquals(2, kept.effort)
        val after = sets(s.id).sortedBy { it.setNumber }
        assertEquals(listOf(62.5, 62.5), after.map { it.weight })
        assertTrue(after.all { it.completed })
        assertEquals(old.id, after[0].id)
        assertEquals(old.completedAt, after[0].completedAt)
        assertEquals(60.0, after[0].prescribedWeight)
        assertEquals(1187.5, sessionRepository.findById(s.id).get().totalVolume!!, 0.001)
    }

    private fun coach(user: User, tool: String, args: String) = toolbox.execute(tool, mapper.readTree(args),
        CoachToolContext(user, "ko", ZoneId.of("Asia/Seoul"), ChatSafetyService.RiskProfile(locale = "ko"), appVersion = "9.9.9+999"))

    @Test
    fun `보조 머신은 보조량을 모르면 기록하지 않고, 0 은 말한 그대로 받는다`() {
        val user = newUser("set-assist")
        profileRepository.save(UserProfile(user = user).apply { bodyInfo = com.richjun.liftupai.domain.user.entity.BodyInfo(height = 175.0, weight = 70.0) })
        val e = exercise("assisted-pull-up")
        fun log(weight: String) = coach(user, "log_completed_workout",
            """{"exercises":[{"exercise_id":${e.id},"sets":[{$weight"reps":10}]}],"duration_minutes":20}""")
        fun count() = sessionRepository.findAllByUserAndStatus(user, SessionStatus.COMPLETED).size

        assertTrue(!log("").ok)
        assertTrue(!log(""""weight_kg":80,""").ok, "보조량이 체중 이상")
        assertEquals(0, count())
        assertTrue(log(""""weight_kg":0,""").ok)
        assertEquals(1, count())
    }

    @Test
    fun `짧게 말한 운동도 세트 시각이 벌어져 추천 근거에서 빠지지 않는다`() {
        val user = newUser("set-chatlog")
        val e = exercise()
        val r = coach(user, "log_completed_workout",
            """{"exercises":[{"exercise_id":${e.id},"sets":[{"weight_kg":60,"reps":10},{"weight_kg":60,"reps":10},{"weight_kg":60,"reps":10}]}],"duration_minutes":8}""")
        assertTrue(r.ok, "${r.result}")
        val s = sessionRepository.findAllByUserAndStatus(user, SessionStatus.COMPLETED).single()
        assertNull(s.dataQuality)
        assertEquals("logged by AI PT chat", s.notes)
        val times = sets(s.id).map { it.completedAt!! }.sorted()
        times.zipWithNext().forEach { (a, b) -> assertTrue(Duration.between(a, b).seconds > 10, "$times") }
        assertTrue(!times.first().isBefore(s.startTime) && !times.last().isAfter(s.endTime))
    }

    @Test
    fun `운동 중 채팅으로 넣는 종목은 5세트·30회까지, 60세 이상의 복합 종목은 8회부터`() {
        fun add(age: Int, args: String): List<ExerciseSet> {
            val user = newUser("set-add")
            profileRepository.save(UserProfile(user = user).apply {
                this.age = age; availableEquipment = mutableSetOf("BARBELL", "DUMBBELL", "MACHINE", "CABLE", "BODYWEIGHT")
                experienceLevel = com.richjun.liftupai.domain.user.entity.ExperienceLevel.INTERMEDIATE
            })
            val s = session(user)
            val bench = exerciseRepository.findAll().first { it.slug == "barbell-bench-press" }
            val r = coach(user, "add_exercise_to_workout", """{"exercise_id":${bench.id},$args}""")
            assertNotNull(r)
            assertTrue(r.ok, "${r.result}")
            return sets(s.id)
        }
        add(65, """"sets":6,"reps":1""").let { assertEquals(5, it.size); assertEquals(8, it.first().reps) }
        add(30, """"sets":3,"reps":60""").let { assertEquals(3, it.size); assertEquals(30, it.first().reps) }
    }
}
