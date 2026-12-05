package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.config.TestConfig
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.auth.repository.UserRepository
import com.richjun.liftupai.domain.workout.entity.Equipment
import com.richjun.liftupai.domain.workout.entity.Exercise
import com.richjun.liftupai.domain.workout.entity.ExerciseCategory
import com.richjun.liftupai.domain.workout.entity.ExerciseSet
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.domain.workout.entity.WorkoutExercise
import com.richjun.liftupai.domain.workout.entity.WorkoutSession
import com.richjun.liftupai.domain.workout.repository.ExerciseRepository
import com.richjun.liftupai.domain.workout.repository.ExerciseSetRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutExerciseRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutSessionRepository
import com.richjun.liftupai.domain.workout.service.new.PlanLoadStopgap
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.ActiveProfiles

/**
 * 2026-12-05 임시 수정: 무게 근거 세트 = 완료 세션 + 기준 시각 이후 중단 세션, 너무 빨리 넘긴 세션 제외.
 * 실제 JPQL 을 H2(MySQL 모드)에 돌려 확인한다(서비스 단위 테스트는 저장소를 흉내 내서 쿼리 조건을 못 본다).
 */
@SpringBootTest(
    properties = [
        "spring.datasource.url=jdbc:h2:mem:planloadstopgap;DB_CLOSE_DELAY=-1;MODE=MYSQL",
        "app.exercise-catalog.mode=never"
    ]
)
@ActiveProfiles("test")
@Import(TestConfig::class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PlanLoadStopgapIntegrationTest {

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var exerciseRepository: ExerciseRepository
    @Autowired private lateinit var sessionRepository: WorkoutSessionRepository
    @Autowired private lateinit var workoutExerciseRepository: WorkoutExerciseRepository
    @Autowired private lateinit var setRepository: ExerciseSetRepository

    private val cutover = PlanLoadStopgap.ABANDONED_COUNTED_SINCE

    @Test
    fun `abandoned sessions after cutover count, older abandoned and implausible sessions do not`() {
        val user = userRepository.save(User(email = "stopgap@example.com", nickname = "stopgap"))
        val pulldown = exerciseRepository.save(
            Exercise(slug = "stopgap-lat-pulldown", name = "Stopgap lat pulldown", category = ExerciseCategory.BACK, equipment = Equipment.CABLE)
        )

        fun log(start: java.time.LocalDateTime, status: SessionStatus, weight: Double, quality: String? = null, completed: Boolean = true) {
            val session = sessionRepository.save(WorkoutSession(user = user, startTime = start, status = status).apply { dataQuality = quality })
            val we = workoutExerciseRepository.save(WorkoutExercise(session = session, exercise = pulldown, orderInSession = 0))
            setRepository.save(ExerciseSet(workoutExercise = we, setNumber = 1, weight = weight, reps = 12, completed = completed))
        }

        log(cutover.minusDays(40), SessionStatus.COMPLETED, 30.0)                  // 셈
        log(cutover.minusDays(2), SessionStatus.ABANDONED, 12.5)                    // 기준 전 중단(디로드 무게) — 안 셈
        log(cutover.plusHours(2), SessionStatus.ABANDONED, 32.5)                    // 기준 뒤 중단 — 셈
        log(cutover.plusDays(1), SessionStatus.COMPLETED, 99.0, "IMPLAUSIBLE_SPEED") // 너무 빨리 넘김 — 안 셈
        log(cutover.plusDays(2), SessionStatus.ABANDONED, 35.0, completed = false) // 안 한 세트 — 안 셈
        log(cutover.plusDays(3), SessionStatus.IN_PROGRESS, 40.0)                   // 진행 중 — 안 셈

        val weights = setRepository.findPerformedSetsForLoad(user.id, pulldown.id, cutover.minusDays(60), cutover).map { it.weight }

        assertEquals(listOf(32.5, 30.0), weights, "최근 순: 기준 뒤 중단 세션 32.5, 완료 세션 30.0")
    }
}
