package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.config.TestConfig
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.auth.repository.UserRepository
import com.richjun.liftupai.domain.workout.dto.CompleteWorkoutRequestV2
import com.richjun.liftupai.domain.workout.dto.CompletedExerciseV2
import com.richjun.liftupai.domain.workout.dto.ExerciseSetV2
import com.richjun.liftupai.domain.workout.dto.UpdateSetRequest
import com.richjun.liftupai.domain.workout.entity.Equipment
import com.richjun.liftupai.domain.workout.entity.Exercise
import com.richjun.liftupai.domain.workout.entity.ExerciseCategory
import com.richjun.liftupai.domain.workout.entity.ExerciseSet
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.domain.workout.entity.WorkoutExercise
import com.richjun.liftupai.domain.workout.entity.WorkoutSession
import com.richjun.liftupai.domain.workout.repository.ExerciseRepository
import com.richjun.liftupai.domain.workout.repository.ExerciseSetRepository
import com.richjun.liftupai.domain.workout.repository.PersonalRecordRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutExerciseRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutSessionRepository
import com.richjun.liftupai.domain.workout.util.IdleSessionPolicy
import com.richjun.liftupai.global.time.AppTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.ActiveProfiles
import java.time.LocalDateTime
import java.util.UUID

/**
 * 끝내기를 안 누른 운동을 서버가 완료로 닫는다(2026-12-07, IdleSessionPolicy).
 * 실사용 378(12-06): 61분 13세트를 하고 '운동 완료'를 안 눌러 IN_PROGRESS → 24시간 뒤 ABANDONED 가 될 뻔했다.
 * 실제 JPA·잠금 경로를 H2(MySQL 모드)로 돈다 — 서비스 단위 테스트는 저장소를 흉내 내서 상태 전이를 못 본다.
 */
@SpringBootTest(
    properties = [
        "spring.datasource.url=jdbc:h2:mem:idleautoclose;DB_CLOSE_DELAY=-1;MODE=MYSQL",
        "app.exercise-catalog.mode=never"
    ]
)
@ActiveProfiles("test")
@Import(TestConfig::class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IdleSessionAutoCloseIntegrationTest {

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var exerciseRepository: ExerciseRepository
    @Autowired private lateinit var sessionRepository: WorkoutSessionRepository
    @Autowired private lateinit var workoutExerciseRepository: WorkoutExerciseRepository
    @Autowired private lateinit var setRepository: ExerciseSetRepository
    @Autowired private lateinit var personalRecordRepository: PersonalRecordRepository
    @Autowired private lateinit var cleanup: StaleSessionCleanupService
    @Autowired private lateinit var sessionService: WorkoutSessionService

    private val now: LocalDateTime = AppTime.utcNow().withNano(0)

    private class Fixture(val user: User, val session: WorkoutSession, val pulldown: Exercise, val row: Exercise)

    /** [doneAt] 은 완료 세트들의 완료 시각(분 단위, now 기준 음수), [undone] 은 계획만 있고 안 한 세트 수 */
    private fun workout(startMinAgo: Long, doneAt: List<Long>, undone: Int, secondsApart: Boolean = false): Fixture {
        val tag = UUID.randomUUID().toString().take(8)
        val user = userRepository.save(User(email = "idle-$tag@example.com", nickname = "idle$tag"))
        val pulldown = exerciseRepository.save(Exercise(slug = "idle-pulldown-$tag", name = "Idle pulldown $tag", category = ExerciseCategory.BACK, equipment = Equipment.CABLE))
        val row = exerciseRepository.save(Exercise(slug = "idle-row-$tag", name = "Idle row $tag", category = ExerciseCategory.BACK, equipment = Equipment.MACHINE))
        val start = now.minusMinutes(startMinAgo)
        val session = sessionRepository.save(WorkoutSession(user = user, startTime = start, status = SessionStatus.IN_PROGRESS))
        val a = workoutExerciseRepository.save(WorkoutExercise(session = session, exercise = pulldown, orderInSession = 0))
        val b = workoutExerciseRepository.save(WorkoutExercise(session = session, exercise = row, orderInSession = 1))
        doneAt.forEachIndexed { i, m ->
            val at = if (secondsApart) start.plusSeconds(3L * (i + 1)) else now.plusMinutes(m)
            setRepository.save(ExerciseSet(workoutExercise = if (i % 2 == 0) a else b, setNumber = i / 2 + 1, weight = 20.0, reps = 15, completed = true, completedAt = at))
        }
        repeat(undone) { setRepository.save(ExerciseSet(workoutExercise = b, setNumber = 10 + it, weight = 5.0, reps = 10, completed = false)) }
        return Fixture(user, session, pulldown, row)
    }

    private fun reload(id: Long) = sessionRepository.findById(id).get()

    @Test
    fun `idle real workout is completed with the real end time, volume and records`() {
        // 5시간 전 시작, 60분 동안 6세트(+계획만 한 2세트), 마지막 세트 4시간 전
        val f = workout(startMinAgo = 300, doneAt = listOf(-290, -280, -270, -260, -250, -240), undone = 2)

        val closed = cleanup.closeIdleSessions(now)

        val s = reload(f.session.id)
        assertTrue(closed >= 1)
        assertEquals(SessionStatus.COMPLETED, s.status)
        assertEquals(IdleSessionPolicy.CLOSE_AUTO_IDLE, s.closeReason)
        assertEquals(now.minusMinutes(240), s.endTime, "끝난 시각 = 마지막 세트 시각(닫은 시각이 아님)")
        assertEquals(60, s.duration)
        assertEquals(6 * 20.0 * 15, s.totalVolume!!, 0.001)
        assertNotNull(personalRecordRepository.findTopByUserAndExerciseOrderByWeightDesc(f.user, f.pulldown), "앱의 완료처럼 개인 기록")
        assertEquals(1L, sessionRepository.countByUserAndStatus(f.user, SessionStatus.COMPLETED))
    }

    @Test
    fun `workout still within the idle window stays in progress`() {
        val f = workout(startMinAgo = 240, doneAt = listOf(-230, -200, -150, -120, -90, -60), undone = 0)
        cleanup.closeIdleSessions(now)
        assertEquals(SessionStatus.IN_PROGRESS, reload(f.session.id).status)
    }

    @Test
    fun `a few taps out of a full day is not counted as a workout`() {
        // 계획 10세트 중 1세트만 — '한 것'이 아니다(예전처럼 24시간 뒤 ABANDONED)
        val f = workout(startMinAgo = 300, doneAt = listOf(-290), undone = 9)
        cleanup.closeIdleSessions(now)
        assertEquals(SessionStatus.IN_PROGRESS, reload(f.session.id).status)
        cleanup.abandonStaleSessionsInTx(now.plusHours(20))
        assertEquals(SessionStatus.ABANDONED, reload(f.session.id).status)
    }

    @Test
    fun `sets tapped through at inhuman speed are not completed`() {
        val f = workout(startMinAgo = 300, doneAt = List(6) { 0L }, undone = 0, secondsApart = true)
        cleanup.closeIdleSessions(now)
        val s = reload(f.session.id)
        assertEquals(SessionStatus.IN_PROGRESS, s.status)
        assertNull(s.closeReason)
    }

    @Test
    fun `app finishing late after the server closed it succeeds instead of erroring`() {
        val f = workout(startMinAgo = 300, doneAt = listOf(-290, -280, -270, -260, -250, -240), undone = 0)
        assertTrue(sessionService.autoCloseIfIdle(f.session.id, now))

        val sets = List(3) { ExerciseSetV2(weight = 25.0, reps = 12, completed = true) }
        val res = sessionService.completeWorkout(f.user.id, f.session.id, CompleteWorkoutRequestV2(
            exercises = listOf(CompletedExerciseV2(f.pulldown.id, sets), CompletedExerciseV2(f.row.id, sets)), duration = 60,
        ))

        assertTrue(res.success)
        val s = reload(f.session.id)
        assertEquals(SessionStatus.COMPLETED, s.status)
        assertEquals(IdleSessionPolicy.CLOSE_USER_FINISH, s.closeReason)
        assertEquals(6 * 25.0 * 12, s.totalVolume!!, 0.001, "앱이 보낸 기록이 최종")
    }

    @Test
    fun `app logging another set after the server closed it reopens the session`() {
        val f = workout(startMinAgo = 300, doneAt = listOf(-290, -280, -270, -260, -250, -240), undone = 0)
        assertTrue(sessionService.autoCloseIfIdle(f.session.id, now))

        sessionService.updateSet(f.user.id, f.session.id, UpdateSetRequest(
            exerciseId = f.row.id, setNumber = 4, weight = 20.0, reps = 15, completed = true, completedAt = now.toString(),
        ))

        val s = reload(f.session.id)
        assertEquals(SessionStatus.IN_PROGRESS, s.status)
        assertNull(s.endTime)
        assertEquals("REOPENED", s.closeReason, "이미 센 세션 표시")
    }

    @Test
    fun `policy threshold follows the v3 rotation rule`() {
        assertEquals(1, IdleSessionPolicy.doneThreshold(1))
        assertEquals(5, IdleSessionPolicy.doneThreshold(10))
        assertEquals(6, IdleSessionPolicy.doneThreshold(16), "378 의 16행 → 6세트면 한 것")
        assertFalse(IdleSessionPolicy.shouldComplete(now.minusHours(5), null, now, 6, 6), "완료 시각이 없으면 24시간 정리에 맡김")
    }
}
