package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.chat.repository.ChatMessageRepository
import com.richjun.liftupai.domain.workout.api.ApiTestSupport
import com.richjun.liftupai.domain.workout.dto.CompleteWorkoutRequestV2
import com.richjun.liftupai.domain.workout.dto.CompletedExerciseV2
import com.richjun.liftupai.domain.workout.dto.ExerciseSetV2
import com.richjun.liftupai.domain.workout.dto.StartWorkoutRequestV2
import com.richjun.liftupai.domain.workout.dto.UpdateSetRequest
import com.richjun.liftupai.domain.workout.entity.*
import com.richjun.liftupai.domain.workout.repository.*
import com.richjun.liftupai.global.time.AppTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 12-23 리뷰: 운동 세션의 끝내기·다시 보내기·자동 종료·새로 시작이 기록을 두 번 세거나 잃지 않는다 */
class SessionLifecycleIntegrationTest : ApiTestSupport() {
    @Autowired private lateinit var service: WorkoutSessionService
    @Autowired private lateinit var exerciseRepository: ExerciseRepository
    @Autowired private lateinit var sessionRepository: WorkoutSessionRepository
    @Autowired private lateinit var workoutExerciseRepository: WorkoutExerciseRepository
    @Autowired private lateinit var setRepository: ExerciseSetRepository
    @Autowired private lateinit var personalRecordRepository: PersonalRecordRepository
    @Autowired private lateinit var streakRepository: WorkoutStreakRepository
    @Autowired private lateinit var chatRepository: ChatMessageRepository
    @Autowired private lateinit var programRepository: CanonicalProgramRepository
    @Autowired private lateinit var enrollmentRepository: UserProgramEnrollmentRepository

    private val now: LocalDateTime = AppTime.utcNow().withNano(0)

    private fun exercise(): Exercise {
        val tag = UUID.randomUUID().toString().take(8)
        return exerciseRepository.save(Exercise(slug = "life-$tag", name = "Life $tag", category = ExerciseCategory.BACK, equipment = Equipment.CABLE))
    }

    private class Run(val session: WorkoutSession, val exercise: Exercise)

    /** 70분 전에 시작한 운동: 완료 [done] 세트(마지막이 [lastAgoMin]분 전), 계획만 한 [undone] 세트 */
    private fun running(user: com.richjun.liftupai.domain.auth.entity.User, done: Int, undone: Int = 0, startAgoMin: Long = 70, lastAgoMin: Long = 10): Run {
        val e = exercise()
        val session = sessionRepository.save(WorkoutSession(user = user, startTime = now.minusMinutes(startAgoMin), status = SessionStatus.IN_PROGRESS))
        val row = workoutExerciseRepository.save(WorkoutExercise(session = session, exercise = e, orderInSession = 0))
        repeat(done) { setRepository.save(ExerciseSet(workoutExercise = row, setNumber = it + 1, weight = 40.0, reps = 10, completed = true, completedAt = now.minusMinutes(lastAgoMin + (done - 1 - it) * 3))) }
        repeat(undone) { setRepository.save(ExerciseSet(workoutExercise = row, setNumber = done + it + 1, weight = 40.0, reps = 10, completed = false)) }
        return Run(session, e)
    }

    private fun enroll(user: com.richjun.liftupai.domain.auth.entity.User): UserProgramEnrollment {
        val program = programRepository.save(CanonicalProgram(code = "life-${UUID.randomUUID().toString().take(8)}", name = "p", splitType = SplitType.FULL_BODY,
            targetExperienceLevel = com.richjun.liftupai.domain.user.entity.ExperienceLevel.BEGINNER, targetGoal = WorkoutGoal.GENERAL_FITNESS,
            daysPerWeek = 3, progressionModel = ProgressionModel.LINEAR))
        return enrollmentRepository.save(UserProgramEnrollment(user = user, program = program, programVersion = 1, startDate = now.minusDays(7)))
    }

    private fun counted(e: UserProgramEnrollment) = enrollmentRepository.findById(e.id).get().totalCompletedWorkouts
    private fun reload(id: Long) = sessionRepository.findById(id).get()
    private fun messages(user: com.richjun.liftupai.domain.auth.entity.User) = chatRepository.findByUserOrderByTimestampDesc(user, PageRequest.of(0, 50)).content.size
    private fun appSets(e: Exercise, n: Int = 3) = CompleteWorkoutRequestV2(
        exercises = listOf(CompletedExerciseV2(e.id, List(n) { ExerciseSetV2(weight = 40.0, reps = 10, completed = true) })), duration = 70)
    private val empty = CompleteWorkoutRequestV2(exercises = emptyList(), duration = 70)

    @Test
    fun `목록 없이 끝내면 DB 의 완료 세트로 계산한다`() {
        val user = newUser("life-empty")
        val run = running(user, done = 4, undone = 2)

        val res = service.completeWorkout(user.id, run.session.id, empty)

        assertEquals(4, res.summary.totalSets)
        assertEquals(1600.0, res.summary.totalVolume, 0.001)
        assertEquals(1600.0, reload(run.session.id).totalVolume!!, 0.001)
        assertEquals(SessionStatus.COMPLETED, reload(run.session.id).status)
        assertNotNull(personalRecordRepository.findTopByUserAndExerciseOrderByWeightDesc(user, run.exercise))
    }

    @Test
    fun `완료 세트가 하나도 없이 끝내면 ABANDONED — 연속 기록·프로그램·반응이 오르지 않는다`() {
        val user = newUser("life-nothing")
        val enrollment = enroll(user)
        val run = running(user, done = 0, undone = 3)

        val res = service.completeWorkout(user.id, run.session.id, empty)
        val retry = service.completeWorkout(user.id, run.session.id, empty)

        assertTrue(res.success && retry.success)
        assertEquals(SessionStatus.ABANDONED, reload(run.session.id).status)
        assertEquals(0, counted(enrollment))
        assertTrue(streakRepository.findByUserAndDate(user, AppTime.currentUserDate(java.time.ZoneId.of("Asia/Seoul"))) == null)
        assertEquals(0, messages(user))
    }

    @Test
    fun `이미 완료된 세션에 완료를 다시 보내면 두 번 세지 않고 성공`() {
        val user = newUser("life-retry")
        val enrollment = enroll(user)
        val run = running(user, done = 3)
        val first = service.completeWorkout(user.id, run.session.id, appSets(run.exercise))
        val said = messages(user)

        val again = service.completeWorkout(user.id, run.session.id, appSets(run.exercise))

        assertTrue(again.success)
        assertEquals(first.summary.totalSets, again.summary.totalSets)
        assertEquals(first.summary.totalVolume, again.summary.totalVolume, 0.001)
        assertEquals(1, counted(enrollment))
        assertEquals(said, messages(user))
    }

    @Test
    fun `ABANDONED 로 닫힌 세션에 앱이 기록을 보내면 살려서 완료한다`() {
        val user = newUser("life-abandoned")
        val enrollment = enroll(user)
        val run = running(user, done = 0, undone = 3, startAgoMin = 3000)
        reload(run.session.id).let { it.status = SessionStatus.ABANDONED; it.endTime = now.minusMinutes(10); sessionRepository.save(it) }

        val res = service.completeWorkout(user.id, run.session.id, appSets(run.exercise))

        assertEquals(3, res.summary.totalSets)
        assertEquals(SessionStatus.COMPLETED, reload(run.session.id).status)
        assertEquals(70, reload(run.session.id).duration, "며칠 뒤에 보내도 앱이 잰 시간")
        assertEquals(1, counted(enrollment))
    }

    @Test
    fun `자동 종료 뒤 늦게 온 완료는 프로그램 진행을 다시 세지 않는다`() {
        val user = newUser("life-reclose")
        val enrollment = enroll(user)
        val run = running(user, done = 6, startAgoMin = 300, lastAgoMin = 240)
        assertTrue(service.autoCloseIfIdle(run.session.id, now))
        val said = messages(user)

        service.completeWorkout(user.id, run.session.id, appSets(run.exercise, 6))

        assertEquals(1, counted(enrollment))
        assertEquals(said, messages(user))
    }

    @Test
    fun `자동 종료 뒤 다시 열고 완료해도 한 번만 센다`() {
        val user = newUser("life-reopen")
        val enrollment = enroll(user)
        val run = running(user, done = 6, startAgoMin = 300, lastAgoMin = 240)
        assertTrue(service.autoCloseIfIdle(run.session.id, now))
        val said = messages(user)

        service.updateSet(user.id, run.session.id, UpdateSetRequest(exerciseId = run.exercise.id, setNumber = 7, weight = 40.0, reps = 10, completed = true, completedAt = now.toString()))
        assertEquals(SessionStatus.IN_PROGRESS, reload(run.session.id).status)
        service.completeWorkout(user.id, run.session.id, appSets(run.exercise, 7))

        assertEquals(1, counted(enrollment))
        assertEquals(said, messages(user))
    }

    @Test
    fun `새 운동이 열려 있으면 옛 세션의 업데이트는 완료 상태를 유지한 채 저장한다`() {
        val user = newUser("life-old-update")
        val old = running(user, done = 6, startAgoMin = 3000, lastAgoMin = 2900)
        assertTrue(service.autoCloseIfIdle(old.session.id, now))
        val newer = service.startNewWorkout(user.id, StartWorkoutRequestV2(workoutType = "empty"))

        service.updateSet(user.id, old.session.id, UpdateSetRequest(exerciseId = old.exercise.id, setNumber = 7, weight = 40.0, reps = 10, completed = true, completedAt = now.toString()))

        assertEquals(SessionStatus.COMPLETED, reload(old.session.id).status)
        assertEquals(listOf(newer.sessionId), sessionRepository.findAllByUserAndStatus(user, SessionStatus.IN_PROGRESS).map { it.id })
    }

    @Test
    fun `새 운동을 시작하면 세트를 한 운동은 완료로, 안 한 운동은 ABANDONED 로 닫는다`() {
        val user = newUser("life-startnew")
        val enrollment = enroll(user)
        val done = running(user, done = 3, undone = 3)

        val second = service.startNewWorkout(user.id, StartWorkoutRequestV2(workoutType = "empty"))

        val closed = reload(done.session.id)
        assertEquals(SessionStatus.COMPLETED, closed.status)
        assertEquals("AUTO_IDLE", closed.closeReason)
        assertEquals(1200.0, closed.totalVolume!!, 0.001)
        assertEquals(1, counted(enrollment))

        service.startNewWorkout(user.id, StartWorkoutRequestV2(workoutType = "empty"))
        assertEquals(SessionStatus.ABANDONED, reload(second.sessionId).status)
        assertEquals(1, counted(enrollment))

        // 앱이 옛 운동의 '완료'를 늦게 보내도 한 번만 센다
        service.completeWorkout(user.id, done.session.id, appSets(done.exercise))
        assertEquals(1, counted(enrollment))
    }

    @Test
    fun `동시에 시작해도 진행 중 세션은 하나`() {
        val pool = Executors.newFixedThreadPool(4)
        repeat(5) {
            val user = newUser("life-race")
            val go = CountDownLatch(1)
            val jobs = (1..4).map { pool.submit { go.await(); service.startNewWorkout(user.id, StartWorkoutRequestV2(workoutType = "empty")) } }
            go.countDown()
            jobs.forEach { it.get(30, TimeUnit.SECONDS) }
            assertEquals(1, sessionRepository.findAllByUserAndStatus(user, SessionStatus.IN_PROGRESS).size)
        }
        pool.shutdown()
    }
}
