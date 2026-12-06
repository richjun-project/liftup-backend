package com.richjun.liftupai.domain.reco3.facade

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.user.entity.BodyInfo
import com.richjun.liftupai.domain.user.entity.ExperienceLevel
import com.richjun.liftupai.domain.user.entity.FitnessGoal
import com.richjun.liftupai.domain.user.entity.UserProfile
import com.richjun.liftupai.domain.user.entity.UserSettings
import com.richjun.liftupai.domain.user.repository.UserProfileRepository
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.workout.api.ApiTestSupport
import com.richjun.liftupai.domain.workout.entity.Equipment
import com.richjun.liftupai.domain.workout.entity.Exercise
import com.richjun.liftupai.domain.workout.entity.ExerciseCategory
import com.richjun.liftupai.domain.workout.entity.ExerciseSet
import com.richjun.liftupai.domain.workout.entity.MuscleGroup
import com.richjun.liftupai.domain.workout.entity.PlanSourceType
import com.richjun.liftupai.domain.workout.entity.RecommendationTier
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.domain.workout.entity.SplitType
import com.richjun.liftupai.domain.workout.entity.UserPlanDay
import com.richjun.liftupai.domain.workout.entity.UserPlanDayExercise
import com.richjun.liftupai.domain.workout.entity.UserWorkoutPlan
import com.richjun.liftupai.domain.workout.entity.WorkoutExercise
import com.richjun.liftupai.domain.workout.entity.WorkoutSession
import com.richjun.liftupai.domain.workout.entity.WorkoutType
import com.richjun.liftupai.domain.workout.repository.ExerciseRepository
import com.richjun.liftupai.domain.workout.repository.ExerciseSetRepository
import com.richjun.liftupai.domain.workout.repository.UserPlanDayExerciseRepository
import com.richjun.liftupai.domain.workout.repository.UserPlanDayRepository
import com.richjun.liftupai.domain.workout.repository.UserWorkoutPlanRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutExerciseRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutSessionRepository
import com.richjun.liftupai.domain.workout.search.ExerciseCatalogChangedEvent
import com.richjun.liftupai.global.time.AppTime
import org.junit.jupiter.api.AfterEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import java.io.File
import java.time.LocalDateTime

/**
 * 추천 v3 파사드·API 테스트 공용 픽스처. ApiTestSupport 와 같은 어노테이션 조합이라 스프링 컨텍스트를 공유한다(새 컨텍스트 없음).
 * - 종목은 exercise-load.json 에 직접 적힌 slug 로 만든다(이미 있으면 그대로 쓴다) — 엔진 속성이 slug 로 정해진다.
 * - 스위치는 테스트마다 바꾸고 끝나면 설정값으로 되돌린다.
 */
abstract class Reco3TestSupport : ApiTestSupport() {
    @Autowired protected lateinit var switch: Reco3Switch
    @Autowired protected lateinit var exerciseRepository: ExerciseRepository
    @Autowired protected lateinit var planRepository: UserWorkoutPlanRepository
    @Autowired protected lateinit var planDayRepository: UserPlanDayRepository
    @Autowired protected lateinit var planDayExerciseRepository: UserPlanDayExerciseRepository
    @Autowired protected lateinit var sessionRepository: WorkoutSessionRepository
    @Autowired protected lateinit var workoutExerciseRepository: WorkoutExerciseRepository
    @Autowired protected lateinit var setRepository: ExerciseSetRepository
    @Autowired protected lateinit var profileRepository: UserProfileRepository
    @Autowired protected lateinit var settingsRepository: UserSettingsRepository
    @Autowired protected lateinit var prescriptionRepository: RecoPrescriptionRepository
    @Autowired protected lateinit var events: ApplicationEventPublisher

    protected val mapper = ObjectMapper()

    @Autowired private lateinit var dataSource: javax.sql.DataSource

    @AfterEach
    fun resetReco3Switch() {
        switch.reset()
    }

    /**
     * 테스트 JVM 은 맥 시간대(+9)로 시작하고, 앱(UtcTimeZoneConfig)이 컨텍스트를 띄우며 기본 시간대를 UTC 로 바꾼다.
     * H2 는 처음 시간대를 세션마다 캐시해서 DATE 컬럼(LocalDate)을 하루 전으로 읽는다(타임스탬프는 영향 없음) —
     * 운영(Docker, 처음부터 UTC)과 다르다. H2 의 캐시를 비우고 풀의 연결마다 세션 시간대를 UTC 로 맞춘다(한 번만).
     */
    @org.junit.jupiter.api.BeforeEach
    fun alignH2TimeZoneWithJvm() {
        if (h2Aligned) return
        synchronized(Reco3TestSupport::class.java) {
            if (h2Aligned) return
            runCatching { Class.forName("org.h2.util.DateTimeUtils").getMethod("resetCalendar").invoke(null) }
            val size = (dataSource as? com.zaxxer.hikari.HikariDataSource)?.maximumPoolSize ?: 10
            val held = ArrayList<java.sql.Connection>()
            try {
                repeat(size) { held += dataSource.connection.also { c -> c.createStatement().use { it.execute("SET TIME ZONE 'UTC'") } } }
            } finally {
                held.forEach { runCatching { it.close() } }
            }
            h2Aligned = true
        }
    }

    // ── 종목 ──────────────────────────────────────────────────────────

    private fun exercise(
        slug: String, name: String, category: ExerciseCategory, equipment: Equipment, pattern: String,
        muscles: Set<MuscleGroup>, popularity: Int = 90,
    ): Exercise = exerciseRepository.findBySlug(slug) ?: exerciseRepository.save(
        Exercise(
            slug = slug, name = name, category = category, equipment = equipment, movementPattern = pattern,
            muscleGroups = muscles.toMutableSet(), popularity = popularity, recommendationTier = RecommendationTier.ESSENTIAL,
            isPlanEligible = true,
        )
    ).also { events.publishEvent(ExerciseCatalogChangedEvent()) }

    protected fun bench() = exercise("barbell-bench-press", "Barbell Bench Press", ExerciseCategory.CHEST, Equipment.BARBELL,
        "HORIZONTAL_PRESS_BARBELL", setOf(MuscleGroup.CHEST, MuscleGroup.TRICEPS, MuscleGroup.SHOULDERS), 99)
    protected fun dumbbellBench() = exercise("dumbbell-bench-press", "Dumbbell Bench Press", ExerciseCategory.CHEST, Equipment.DUMBBELL,
        "HORIZONTAL_PRESS_DUMBBELL", setOf(MuscleGroup.CHEST, MuscleGroup.TRICEPS, MuscleGroup.SHOULDERS), 95)
    protected fun lateralRaise() = exercise("cable-lateral-raises", "Cable Lateral Raises", ExerciseCategory.SHOULDERS, Equipment.CABLE,
        "SHOULDER_ABDUCTION", setOf(MuscleGroup.SHOULDERS), 80)
    protected fun plank() = exercise("plank-on-elbows", "Plank On Elbows", ExerciseCategory.CORE, Equipment.BODYWEIGHT,
        "CORE_ANTI_EXTENSION", setOf(MuscleGroup.CORE, MuscleGroup.ABS), 85)
    protected fun squat() = exercise("barbell-full-squat", "Barbell Full Squat", ExerciseCategory.LEGS, Equipment.BARBELL,
        "SQUAT_BARBELL", setOf(MuscleGroup.QUADRICEPS, MuscleGroup.GLUTES, MuscleGroup.LEGS), 98)
    protected fun deadlift() = exercise("barbell-deadlift", "Barbell Deadlift", ExerciseCategory.BACK, Equipment.BARBELL,
        "HINGE_BARBELL", setOf(MuscleGroup.HAMSTRINGS, MuscleGroup.GLUTES, MuscleGroup.BACK), 97)
    protected fun row() = exercise("barbell-bent-over-row-pronated-grip", "Barbell Bent Over Row", ExerciseCategory.BACK, Equipment.BARBELL,
        "HORIZONTAL_PULL_BARBELL", setOf(MuscleGroup.BACK, MuscleGroup.LATS, MuscleGroup.BICEPS), 93)
    protected fun curl() = exercise("dumbbell-curls", "Dumbbell Curls", ExerciseCategory.ARMS, Equipment.DUMBBELL,
        "ELBOW_FLEXION", setOf(MuscleGroup.BICEPS), 88)

    // ── 사용자·플랜·기록 ──────────────────────────────────────────────

    protected fun athlete(
        prefix: String,
        level: ExperienceLevel = ExperienceLevel.INTERMEDIATE,
        timeZone: String = "Asia/Seoul",
        language: String = "ko",
        gender: String = "male",
    ): User {
        val user = newUser(prefix)
        profileRepository.save(
            UserProfile(user = user, bodyInfo = BodyInfo(height = 178.0, weight = 76.0), experienceLevel = level, age = 31, gender = gender)
                .apply { goals = mutableSetOf(FitnessGoal.MUSCLE_GAIN); workoutDuration = 60; weeklyWorkoutDays = 4 }
        )
        settingsRepository.save(UserSettings(user = user).apply { this.timeZone = timeZone; this.language = language; workoutDuration = 60; weeklyWorkoutDays = 4 })
        loginAs(user)
        return user
    }

    /** 플랜(Day 마다 종목 목록). Day 번호는 1부터. */
    protected fun plan(user: User, vararg days: Triple<String, WorkoutType, List<Exercise>>): UserWorkoutPlan =
        plan(user, PlanSourceType.CUSTOM, *days)

    /** 출처를 고른 플랜 — 첫 세션 규칙은 직접 만든 플랜(CUSTOM)엔 안 걸린다(2026-12-06) */
    protected fun plan(user: User, source: PlanSourceType, vararg days: Triple<String, WorkoutType, List<Exercise>>): UserWorkoutPlan {
        val plan = planRepository.save(
            UserWorkoutPlan(
                user = user, sourceType = source, planName = "테스트 플랜", splitType = SplitType.UPPER_LOWER,
                totalDays = days.size, currentDay = 1,
            )
        )
        days.forEachIndexed { i, (name, type, exercises) ->
            val day = planDayRepository.save(UserPlanDay(plan = plan, dayNumber = i + 1, dayName = name, workoutType = type, estimatedDurationMinutes = 50))
            exercises.forEachIndexed { j, ex ->
                planDayExerciseRepository.save(
                    UserPlanDayExercise(
                        planDay = day, exercise = ex, orderInDay = j + 1, sets = 3, minReps = 8, maxReps = 12,
                        restSeconds = 90, isCompound = ex.equipment == Equipment.BARBELL, targetRPE = 8.0, notes = null,
                    )
                )
            }
        }
        return plan
    }

    /** 상체 Day 1 · 하체 Day 2 표준 플랜 */
    protected fun upperLowerPlan(user: User): UserWorkoutPlan = plan(
        user,
        Triple("상체 A", WorkoutType.UPPER, listOf(bench(), dumbbellBench(), lateralRaise(), plank())),
        Triple("하체 A", WorkoutType.LOWER, listOf(squat(), deadlift())),
    )

    class Entry(val exercise: Exercise, val weight: Double, val reps: Int, val sets: Int = 3)

    /**
     * [daysAgo] 일 전에 완료한 세션. 세트 완료 시각은 시작 뒤 3분 간격(가짜 탭으로 보이지 않게).
     * [startUtc] 를 주면 그 시각(UTC)에 시작한 세션.
     */
    protected fun logSession(
        user: User, daysAgo: Long, vararg entries: Entry,
        status: SessionStatus = SessionStatus.COMPLETED, startUtc: LocalDateTime? = null,
    ): WorkoutSession {
        val start = startUtc ?: AppTime.utcNow().minusDays(daysAgo).minusHours(2)
        val session = sessionRepository.save(
            WorkoutSession(user = user, startTime = start, endTime = start.plusMinutes(60), duration = 60, status = status)
        )
        var clock = start.plusMinutes(5)
        entries.forEachIndexed { order, e ->
            val we = workoutExerciseRepository.save(WorkoutExercise(session = session, exercise = e.exercise, orderInSession = order))
            repeat(e.sets) { n ->
                clock = clock.plusMinutes(3)
                setRepository.save(ExerciseSet(workoutExercise = we, setNumber = n + 1, weight = e.weight, reps = e.reps, completed = true, completedAt = clock))
            }
        }
        return session
    }

    /** 진행 중 세션(앱이 운동을 시작한 직후 모양 — 종목 행만, 세트 없음) */
    protected fun startSession(user: User, vararg exercises: Exercise, minutesAgo: Long = 1): WorkoutSession {
        val session = sessionRepository.save(WorkoutSession(user = user, startTime = AppTime.utcNow().minusMinutes(minutesAgo), status = SessionStatus.IN_PROGRESS))
        exercises.forEachIndexed { i, e -> workoutExerciseRepository.save(WorkoutExercise(session = session, exercise = e, orderInSession = i)) }
        return session
    }

    /** 상체 기록이 있는 표준 사용자(벤치 60kg×8, 덤벨 벤치 20kg×10, 사이드 레터럴 10kg×12, 플랭크 45초) */
    protected fun benchHistory(user: User, daysAgo: Long = 3) = logSession(
        user, daysAgo,
        Entry(bench(), 60.0, 8), Entry(dumbbellBench(), 20.0, 10), Entry(lateralRaise(), 10.0, 12), Entry(plank(), 0.0, 45),
    )

    // ── 호출 ──────────────────────────────────────────────────────────

    protected fun dayApi(n: Int, locale: String? = "ko"): MockHttpServletResponse =
        call(get("/api/v2/plans/active/days/$n").apply { if (locale != null) param("locale", locale) })

    protected fun rxApi(exerciseId: Long): MockHttpServletResponse = call(get("/api/v2/reco/exercises/$exerciseId/rx").param("locale", "ko"))

    protected fun strengthApi(): MockHttpServletResponse = call(get("/api/v2/reco/strength").param("locale", "ko"))

    protected fun putWorkingWeight(exerciseId: Long, body: String): MockHttpServletResponse =
        call(put("/api/v2/reco/working-weights/$exerciseId").param("locale", "ko").contentType(MediaType.APPLICATION_JSON).content(body))

    protected fun postJson(path: String, body: String): MockHttpServletResponse =
        call(post(path).contentType(MediaType.APPLICATION_JSON).content(body))

    protected fun putJson(path: String, body: String): MockHttpServletResponse =
        call(put(path).contentType(MediaType.APPLICATION_JSON).content(body))

    protected fun ok(r: MockHttpServletResponse): JsonNode {
        org.junit.jupiter.api.Assertions.assertEquals(200, r.status, r.contentAsString.take(600))
        return body(r).path("data")
    }

    protected fun exerciseIn(day: JsonNode, exerciseId: Long): JsonNode =
        day.path("exercises").firstOrNull { it.path("exercise_id").asLong() == exerciseId }
            ?: throw AssertionError("exercise $exerciseId not in ${day.path("exercises").map { it.path("exercise_id").asLong() }}")

    companion object {
        @Volatile private var h2Aligned = false
    }

    /** 계약 검사(.unlazy/reco3/checks/contract-keys.mjs)가 읽을 실제 응답(data 안쪽 객체) */
    protected fun writeActual(name: String, node: JsonNode) {
        val dir = File("build/reco3/contract-actual").apply { mkdirs() }
        File(dir, name).writeText(mapper.writerWithDefaultPrettyPrinter().writeValueAsString(node))
    }
}
