package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.auth.repository.UserRepository
import com.richjun.liftupai.domain.notification.dto.PushNotificationRequest
import com.richjun.liftupai.domain.notification.service.NotificationService
import com.richjun.liftupai.domain.notification.util.NotificationLocalization
import com.richjun.liftupai.domain.recovery.repository.MuscleRecoveryRepository
import com.richjun.liftupai.domain.recovery.entity.MuscleRecovery
import com.richjun.liftupai.domain.user.repository.UserProfileRepository
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.workout.dto.*
import com.richjun.liftupai.domain.workout.entity.*
import com.richjun.liftupai.domain.workout.entity.Achievement
import com.richjun.liftupai.domain.workout.entity.AchievementType
import com.richjun.liftupai.domain.workout.entity.EnrollmentStatus
import com.richjun.liftupai.domain.workout.repository.*
import com.richjun.liftupai.domain.workout.util.SetValueRules
import com.richjun.liftupai.domain.workout.util.WorkoutAchievementCatalog
import com.richjun.liftupai.domain.workout.util.WorkoutTargetResolver
import com.richjun.liftupai.global.exception.ResourceNotFoundException
import com.richjun.liftupai.global.time.AppTime
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import org.slf4j.LoggerFactory

/**
 * WorkoutServiceV2에서 분리된 운동 세션 생명주기 서비스.
 * 세션 시작(start/startNew/continue), 완료(complete), 실시간 세트/세션 업데이트를 담당한다.
 *
 * startQuickWorkout()은 WorkoutRecommendationServiceV2의 추천 로직을,
 * completeWorkout()/checkMilestones()는 WorkoutStatsService의 통계 로직을 재사용한다.
 */
@Service
@Transactional
class WorkoutSessionService(
    private val userRepository: UserRepository,
    private val userProfileRepository: UserProfileRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val workoutSessionRepository: WorkoutSessionRepository,
    private val exerciseRepository: ExerciseRepository,
    private val workoutExerciseRepository: WorkoutExerciseRepository,
    private val exerciseSetRepository: ExerciseSetRepository,
    private val personalRecordRepository: PersonalRecordRepository,
    private val achievementRepository: AchievementRepository,
    private val workoutStreakRepository: WorkoutStreakRepository,
    private val workoutProgressTracker: WorkoutProgressTracker,
    private val muscleRecoveryRepository: MuscleRecoveryRepository,
    private val userProgramEnrollmentRepository: UserProgramEnrollmentRepository,
    @Autowired(required = false)
    private val notificationService: NotificationService?,
    private val sharedSupport: WorkoutV2SharedSupport,
    private val workoutRecommendationServiceV2: WorkoutRecommendationServiceV2,
    private val workoutStatsService: WorkoutStatsService,
    private val trainerMessageService: com.richjun.liftupai.domain.chat.service.TrainerMessageService? = null,
    /** 세션 데이터 품질 표시를 코드값 이벤트로 남긴다(없으면 생략 — 단위 테스트) */
    private val appEventService: com.richjun.liftupai.domain.analytics.AppEventService? = null,
    /** 추천 v3: 저장 뒤 처방 연결·수정 판별(v3 사용자만, 커밋 뒤 따로). 없으면 하지 않는다 — 단위 테스트 */
    private val reco3Linker: com.richjun.liftupai.domain.reco3.facade.Reco3SessionLinker? = null,
    private val prescriptionRepository: com.richjun.liftupai.domain.reco3.facade.RecoPrescriptionRepository? = null,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    private companion object {
        const val MAX_REPLACED_IDS = 10

        /** 자동 종료로 이미 센 세션을 앱이 다시 연 상태(IN_PROGRESS). 다시 끝낼 때 프로그램 진행·트레이너 반응을 또 세지 않는다 */
        const val CLOSE_REOPENED = "REOPENED"
        /** 완료한 세트 없이 '끝내기'만 한 세션(ABANDONED) */
        const val CLOSE_EMPTY = "EMPTY"
    }

    /**
     * 사용자별 '운동 시작' 잠금 — 겹친 시작 요청이 진행 중 세션을 둘 만들지 않게. DB 사용자 행 잠금은 쓰지 않는다:
     * 같은 요청의 REQUIRES_NEW(트레이너 반응)가 user_id 외래키로 그 행을 기다려 스스로 멈춘다. 서버는 한 대다.
     */
    private val startLocks = Array(64) { java.util.concurrent.locks.ReentrantLock() }

    /** 트랜잭션이 커밋(또는 롤백)될 때까지 잡는다. 트랜잭션 없이 부르는 단위 테스트에서는 아무것도 안 한다 */
    private fun lockStarts(userId: Long) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return
        val lock = startLocks[Math.floorMod(userId, startLocks.size.toLong()).toInt()]
        lock.lock()
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCompletion(status: Int) = lock.unlock()
        })
    }

    // 기존 메서드 (호환성 유지) - 진행 중인 세션이 있으면 반환, 없으면 새로 생성
    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun startWorkout(userId: Long, request: StartWorkoutRequestV2): StartWorkoutResponseV2 {
        lockStarts(userId)
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }
        val locale = sharedSupport.resolveLocale(userId)

        // 진행 중인 세션이 있으면 그대로 반환
        val existingSession = workoutSessionRepository.findFirstByUserAndStatusOrderByStartTimeDesc(user, SessionStatus.IN_PROGRESS)
        if (existingSession.isPresent) {
            val session = existingSession.get()

            // WorkoutExercise를 직접 조회하여 운동 정보 가져오기
            val workoutExercises = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id)
            val translations = sharedSupport.translationMap(workoutExercises.map { it.exercise }, locale)

            val exercises = workoutExercises.map { workoutExercise ->
                toExerciseDto(workoutExercise.exercise, locale, translations)
            }

            return StartWorkoutResponseV2(
                sessionId = session.id,
                startTime = AppTime.formatUtcRequired(session.startTime),
                exercises = exercises,
                restTimerSettings = RestTimerSettings(
                    defaultRestSeconds = 90,
                    autoStartTimer = true
                )
            )
        }

        // 프로그램 진행 상황 계산
        val userSettings = userSettingsRepository.findByUser_Id(userId).orElse(null)
        val userProfile = userProfileRepository.findByUser_Id(userId).orElse(null)
        val programDays = userSettings?.weeklyWorkoutDays
            ?: userProfile?.weeklyWorkoutDays
            ?: 3
        val programPosition = workoutProgressTracker.getNextWorkoutInProgram(user, programDays)

        // 프로그램 타입에 따른 운동 타입 결정
        val programType = userSettings?.workoutSplit
            ?: userProfile?.workoutSplit
            ?: "PPL"
        val workoutSequence = workoutProgressTracker.getWorkoutTypeSequence(programType)
        val workoutType = workoutSequence.getOrNull(programPosition.day - 1) ?: WorkoutType.FULL_BODY

        // 진행 중인 세션이 없으면 새로 생성
        val session = WorkoutSession(
            user = user,
            startTime = AppTime.utcNow(),
            status = SessionStatus.IN_PROGRESS,
            workoutType = workoutType,
            programDay = programPosition.day,
            programCycle = programPosition.cycle
        )

        val savedSession = workoutSessionRepository.save(session)
        val plannedExercises = request.plannedExercises.map { planned ->
            exerciseRepository.findById(planned.exerciseId)
                .orElseThrow { ResourceNotFoundException("EXERCISE001: Exercise not found") }
        }
        val translations = sharedSupport.translationMap(plannedExercises, locale)

        // 계획된 운동들 추가 및 WorkoutExercise 엔티티 생성
        val exercises = request.plannedExercises.mapIndexed { index, planned ->
            val exercise = plannedExercises[index]

            // WorkoutExercise 엔티티 생성 및 저장
            val workoutExercise = WorkoutExercise(
                session = savedSession,
                exercise = exercise,
                orderInSession = planned.orderIndex ?: index
            )
            val savedWorkoutExercise = workoutExerciseRepository.save(workoutExercise)
            logger.debug("Saved WorkoutExercise ID: {}, Session ID: {}, Exercise: {}", savedWorkoutExercise.id, savedSession.id, exercise.name)

            toExerciseDto(exercise, locale, translations)
        }

        return StartWorkoutResponseV2(
            sessionId = savedSession.id,
            startTime = AppTime.formatUtcRequired(savedSession.startTime),
            exercises = exercises,
            restTimerSettings = RestTimerSettings(
                defaultRestSeconds = 90,
                autoStartTimer = true
            )
        )
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun startNewWorkout(userId: Long, request: StartWorkoutRequestV2): StartWorkoutResponseV2 {
        lockStarts(userId)
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }

        // workout_type에 따른 처리
        return when (request.workoutType) {
            "quick" -> startQuickWorkout(user, request)
            "ai" -> startAIWorkout(user, request)
            else -> startRegularWorkout(user, request)
        }
    }

    private fun startQuickWorkout(user: com.richjun.liftupai.domain.auth.entity.User, request: StartWorkoutRequestV2): StartWorkoutResponseV2 {
        if (request.recommendationId == null) {
            throw IllegalArgumentException("recommendation_id is required to start a quick workout")
        }
        val locale = sharedSupport.resolveLocale(user.id)

        cancelExistingSessions(user)

        val workoutDetail = workoutRecommendationServiceV2.getWorkoutFromRecommendationId(user, request.recommendationId, locale)
        val adjustedWorkout = request.adjustments?.let { workoutRecommendationServiceV2.applyWorkoutAdjustments(workoutDetail, it) } ?: workoutDetail

        val programPosition = getOrCalculateProgramPosition(user)
        val workoutType = workoutProgressTracker.determineWorkoutType(adjustedWorkout.targetMuscles)

        val session = WorkoutSession(
            user = user,
            startTime = AppTime.utcNow(),
            status = SessionStatus.IN_PROGRESS,
            workoutType = workoutType,
            programDay = programPosition.day,
            programCycle = programPosition.cycle
        )
        val savedSession = workoutSessionRepository.save(session)
        val exerciseEntities = adjustedWorkout.exercises.map { quickExercise ->
            exerciseRepository.findById(quickExercise.exerciseId.toLong())
                .orElseThrow { ResourceNotFoundException("Exercise not found") }
        }
        val translations = sharedSupport.translationMap(exerciseEntities, locale)

        // 운동 정보 생성
        val exercises = adjustedWorkout.exercises.mapIndexed { index, quickExercise ->
            val exercise = exerciseEntities[index]

            // WorkoutExercise 저장
            val workoutExercise = WorkoutExercise(
                session = savedSession,
                exercise = exercise,
                orderInSession = quickExercise.order - 1
            )
            workoutExerciseRepository.save(workoutExercise)

            toExerciseDto(exercise, locale, translations)
        }

        return StartWorkoutResponseV2(
            sessionId = savedSession.id,
            startTime = AppTime.formatUtcRequired(savedSession.startTime),
            exercises = exercises,
            restTimerSettings = RestTimerSettings(
                defaultRestSeconds = 90,
                autoStartTimer = true
            )
        )
    }

    private fun startAIWorkout(user: com.richjun.liftupai.domain.auth.entity.User, request: StartWorkoutRequestV2): StartWorkoutResponseV2 {
        if (request.aiWorkout == null) {
            throw IllegalArgumentException("ai_workout payload is required to start an AI workout")
        }
        val locale = sharedSupport.resolveLocale(user.id)

        // 진행 중인 세션 처리
        cancelExistingSessions(user)

        // 세션 생성
        val programPosition = getOrCalculateProgramPosition(user)
        val workoutType = workoutProgressTracker.determineWorkoutType(request.aiWorkout.targetMuscles)

        val session = WorkoutSession(
            user = user,
            startTime = AppTime.utcNow(),
            status = SessionStatus.IN_PROGRESS,
            workoutType = workoutType,
            programDay = programPosition.day,
            programCycle = programPosition.cycle
        )
        val savedSession = workoutSessionRepository.save(session)
        val exerciseEntities = request.aiWorkout.exercises.map { aiExercise ->
            exerciseRepository.findById(aiExercise.exerciseId.toLong())
                .orElseThrow { ResourceNotFoundException("Exercise not found") }
        }
        val translations = sharedSupport.translationMap(exerciseEntities, locale)

        // AI 추천 운동 정보 생성
        val exercises = request.aiWorkout.exercises.mapIndexed { index, aiExercise ->
            val exercise = exerciseEntities[index]

            // WorkoutExercise 저장
            val workoutExercise = WorkoutExercise(
                session = savedSession,
                exercise = exercise,
                orderInSession = aiExercise.order - 1
            )
            workoutExerciseRepository.save(workoutExercise)

            toExerciseDto(exercise, locale, translations)
        }

        return StartWorkoutResponseV2(
            sessionId = savedSession.id,
            startTime = AppTime.formatUtcRequired(savedSession.startTime),
            exercises = exercises,
            restTimerSettings = RestTimerSettings(
                defaultRestSeconds = 90,
                autoStartTimer = true
            )
        )
    }

    private fun startRegularWorkout(user: com.richjun.liftupai.domain.auth.entity.User, request: StartWorkoutRequestV2): StartWorkoutResponseV2 {
        // 진행 중인 세션 처리
        cancelExistingSessions(user)
        val locale = sharedSupport.resolveLocale(user.id)

        // 프로그램 진행 상황 계산
        val programPosition = getOrCalculateProgramPosition(user)
        val workoutType = getWorkoutTypeForProgram(user, programPosition)

        // 새 세션 생성
        val session = WorkoutSession(
            user = user,
            startTime = AppTime.utcNow(),
            status = SessionStatus.IN_PROGRESS,
            workoutType = workoutType,
            programDay = programPosition.day,
            programCycle = programPosition.cycle
        )

        val savedSession = workoutSessionRepository.save(session)
        val plannedExercises = request.plannedExercises.map { planned ->
            exerciseRepository.findById(planned.exerciseId)
                .orElseThrow { ResourceNotFoundException("EXERCISE001: Exercise not found") }
        }
        val translations = sharedSupport.translationMap(plannedExercises, locale)

        // 계획된 운동들 추가 및 WorkoutExercise 엔티티 생성
        val exercises = request.plannedExercises.mapIndexed { index, planned ->
            val exercise = plannedExercises[index]

            // WorkoutExercise 엔티티 생성 및 저장
            val workoutExercise = WorkoutExercise(
                session = savedSession,
                exercise = exercise,
                orderInSession = planned.orderIndex ?: index
            )
            workoutExerciseRepository.save(workoutExercise)

            toExerciseDto(exercise, locale, translations)
        }

        return StartWorkoutResponseV2(
            sessionId = savedSession.id,
            startTime = AppTime.formatUtcRequired(savedSession.startTime),
            exercises = exercises,
            restTimerSettings = RestTimerSettings(
                defaultRestSeconds = 90,
                autoStartTimer = true
            )
        )
    }

    /**
     * 새 운동을 시작하기 전에 열린 운동을 닫는다. 세트를 하나라도 끝냈으면 자동 종료와 같이 완료로(12-17: 한 운동이 통째로
     * ABANDONED 가 됐다), 아니면 ABANDONED. 앱이 그 운동의 '완료'를 늦게 보내면 AUTO_IDLE 처럼 다시 완료한다.
     */
    private fun cancelExistingSessions(user: com.richjun.liftupai.domain.auth.entity.User) {
        val existingSession = workoutSessionRepository.findFirstByUserAndStatusWithLock(user, SessionStatus.IN_PROGRESS)
        if (existingSession.isPresent) {
            val session = existingSession.get()
            val now = AppTime.utcNow()
            val sets = setsOf(session)
            if (sets.values.any { list -> list.any { it.completed } }) {
                closeAsCompleted(session, sets, now)
                return
            }
            session.status = SessionStatus.ABANDONED
            session.endTime = now
            session.duration = ChronoUnit.MINUTES.between(session.startTime, now).toInt().coerceAtLeast(0)
            workoutSessionRepository.save(session)
        }
    }

    /**
     * 앱이 보낸 처방 번호를 종목 행에 적는다 — 같은 사용자·종목의 처방이고 다른 세션에 붙지 않았을 때만.
     * 아니면 그대로 두고 [reco3Linker] 가 시간으로 고른다. linker 는 적힌 번호를 바꾸지 않는다.
     */
    private fun linkPrescription(row: WorkoutExercise, prescriptionId: Long?) {
        if (prescriptionId == null) return
        val rx = prescriptionRepository?.findForFeedback(prescriptionId, row.session.user.id, row.exercise.id) ?: return
        if (rx.sessionId != null && rx.sessionId != row.session.id) return
        rx.sessionId = row.session.id
        row.prescriptionId = rx.id
        workoutExerciseRepository.save(row)
    }

    private fun setsOf(session: WorkoutSession): Map<WorkoutExercise, List<ExerciseSet>> =
        workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id)
            .associateWith { exerciseSetRepository.findByWorkoutExerciseId(it.id) }

    private fun getOrCalculateProgramPosition(user: com.richjun.liftupai.domain.auth.entity.User): WorkoutProgramPosition {
        val userSettings = userSettingsRepository.findByUser_Id(user.id).orElse(null)
        val userProfile = userProfileRepository.findByUser_Id(user.id).orElse(null)
        val programDays = userSettings?.weeklyWorkoutDays
            ?: userProfile?.weeklyWorkoutDays
            ?: 3
        return workoutProgressTracker.getNextWorkoutInProgram(user, programDays)
    }

    private fun getWorkoutTypeForProgram(user: com.richjun.liftupai.domain.auth.entity.User, programPosition: WorkoutProgramPosition): WorkoutType {
        val userSettings = userSettingsRepository.findByUser_Id(user.id).orElse(null)
        val userProfile = userProfileRepository.findByUser_Id(user.id).orElse(null)
        val programType = userSettings?.workoutSplit
            ?: userProfile?.workoutSplit
            ?: "PPL"
        val workoutSequence = workoutProgressTracker.getWorkoutTypeSequence(programType)
        return workoutSequence.getOrNull(programPosition.day - 1) ?: WorkoutType.FULL_BODY
    }

    fun continueWorkout(userId: Long): StartWorkoutResponseV2 {
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }
        val locale = sharedSupport.resolveLocale(userId)

        // 진행 중인 세션 찾기
        val existingSession = workoutSessionRepository.findFirstByUserAndStatusOrderByStartTimeDesc(user, SessionStatus.IN_PROGRESS)
            .orElseThrow { ResourceNotFoundException("No workout session is currently in progress") }

        // 만약 programDay가 없으면 설정 (이전 버전 호환성)
        if (existingSession.programDay == null) {
            val userSettings = userSettingsRepository.findByUser_Id(userId).orElse(null)
            val userProfile = userProfileRepository.findByUser_Id(userId).orElse(null)
            val programDays = userSettings?.weeklyWorkoutDays
                ?: userProfile?.weeklyWorkoutDays
                ?: 3
            val programPosition = workoutProgressTracker.getNextWorkoutInProgram(user, programDays)

            existingSession.programDay = programPosition.day
            existingSession.programCycle = programPosition.cycle

            // 운동 타입도 설정
            if (existingSession.workoutType == null) {
                val programType = userSettings?.workoutSplit
                    ?: userProfile?.workoutSplit
                    ?: "PPL"
                val workoutSequence = workoutProgressTracker.getWorkoutTypeSequence(programType)
                existingSession.workoutType = workoutSequence.getOrNull(programPosition.day - 1) ?: WorkoutType.FULL_BODY
            }

            workoutSessionRepository.save(existingSession)
        }

        // WorkoutExercise를 직접 조회하여 운동 정보 가져오기
        val workoutExercises = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(existingSession.id)
        val translations = sharedSupport.translationMap(workoutExercises.map { it.exercise }, locale)

        val exercises = workoutExercises.map { workoutExercise ->
            toExerciseDto(workoutExercise.exercise, locale, translations)
        }

        // 각 운동의 세트 정보도 가져오기
        val exerciseSets = workoutExercises.map { workoutExercise ->
            val sets = exerciseSetRepository.findByWorkoutExerciseId(workoutExercise.id)
            ExerciseWithSets(
                exerciseId = workoutExercise.exercise.id,
                exerciseName = sharedSupport.localizedName(workoutExercise.exercise, locale, translations),
                orderIndex = workoutExercise.orderInSession,
                sets = sets.mapIndexed { index, set ->
                    SetInfo(
                        setId = set.id,
                        setNumber = set.setNumber,
                        weight = set.weight,
                        reps = set.reps,
                        completed = set.completed,
                        completedAt = AppTime.formatUtc(set.completedAt),
                        rpe = set.rpe  // RPE 추가
                    )
                }.ifEmpty {
                    // 세트가 없으면 기본 세트 생성 (일반적으로 3세트)
                    List(3) { index ->
                        SetInfo(
                            setNumber = index + 1,
                            completed = false
                        )
                    }
                },
                coachAddedId = workoutExercise.id.takeIf { workoutExercise.addedBy == WorkoutExercise.ADDED_BY_COACH },
                coachReplacedIds = workoutExercise.replacedIds().takeIf { it.isNotEmpty() }
            )
        }

        return StartWorkoutResponseV2(
            sessionId = existingSession.id,
            startTime = AppTime.formatUtcRequired(existingSession.startTime),
            exercises = exercises,
            restTimerSettings = RestTimerSettings(
                defaultRestSeconds = 90,
                autoStartTimer = true
            ),
            exerciseSets = exerciseSets
        )
    }

    /** 지금 열려 있는 운동(시작 뒤 24시간 안) — 없으면 null. 트레이너 도구가 '오늘 운동에 추가'를 어디에 할지 본다 */
    @Transactional(readOnly = true)
    fun runningSession(userId: Long): WorkoutSession? {
        val user = userRepository.findById(userId).orElse(null) ?: return null
        return workoutSessionRepository.findFirstByUserAndStatusOrderByStartTimeDesc(user, SessionStatus.IN_PROGRESS).orElse(null)
            ?.takeIf { it.startTime.isAfter(AppTime.utcNow().minusHours(24)) }
    }

    /** 지금 열려 있는 운동에서 끝낸 세트 수. 열린 운동이 없으면 null */
    @Transactional(readOnly = true)
    fun runningDoneSets(userId: Long): Int? {
        val session = runningSession(userId) ?: return null
        val rows = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id).map { it.id }
        return if (rows.isEmpty()) 0 else exerciseSetRepository.findByWorkoutExerciseIdIn(rows).count { it.completed }
    }

    /** 트레이너가 이 운동에서 마지막으로 바꾼 종목(지금 종목 id to 바꾸기 전 종목 id). 없으면 null */
    @Transactional(readOnly = true)
    fun lastCoachSwap(sessionId: Long): Pair<Long, Long>? =
        workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sessionId).filter { it.replacedIds().isNotEmpty() }
            .maxByOrNull { it.id }?.let { it.exercise.id to it.replacedIds().last() }

    /** 그 운동 세션에 이미 있는 종목인가 */
    @Transactional(readOnly = true)
    fun sessionHasExercise(sessionId: Long, exerciseId: Long): Boolean =
        workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sessionId).any { it.exercise.id == exerciseId }

    /**
     * 진행 중인 운동 끝에 종목을 하나 더한다(트레이너 채팅). 계획 세트만 만들고 완료는 사용자가 누른다.
     * 앱의 /update 는 목록에 없는 행을 지우지 않으므로([matchExercises]) 앱이 이 종목을 받기 전에 저장해도 남는다.
     */
    @Transactional
    fun addCoachExercise(session: WorkoutSession, exercise: Exercise, sets: Int, reps: Int, weightKg: Double): WorkoutExercise {
        val order = (workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id).maxOfOrNull { it.orderInSession } ?: -1) + 1
        val row = workoutExerciseRepository.save(
            WorkoutExercise(session = session, exercise = exercise, orderInSession = order, addedBy = WorkoutExercise.ADDED_BY_COACH)
        )
        repeat(sets) { i ->
            exerciseSetRepository.save(ExerciseSet(workoutExercise = row, setNumber = i + 1, weight = weightKg, reps = reps, completed = false))
        }
        logger.info("Coach added exercise {} to session {} ({}x{})", exercise.id, session.id, sets, reps)
        return row
    }

    /** 세션의 [fromId] 자리를 채팅에서 바꿀 수 있나 — 없거나, 새 종목이 이미 있거나, 한 세트라도 했으면 아니다(한 기록을 지우지 않는다). */
    @Transactional(readOnly = true)
    fun canSwapInSession(sessionId: Long, fromId: Long, toId: Long): Boolean {
        val rows = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sessionId)
        return rows.none { it.exercise.id == toId } && rows.any { it.exercise.id == fromId && untouched(it) }
    }

    private fun untouched(row: WorkoutExercise): Boolean = exerciseSetRepository.findByWorkoutExerciseId(row.id).none { it.completed }

    /**
     * 진행 중인 운동에서 아직 안 한 [fromId] 를 [to] 로 바꾼다(트레이너 채팅). 앱이 번호(coach_added_id)로 한 번씩만 합치므로
     * 행을 고치지 않고 새로 만든다. 두 번 이어 바꿔도 앱 목록의 처음 종목을 찾을 수 있게 거쳐 온 id 를 모두 남긴다.
     */
    @Transactional
    fun swapCoachExercise(session: WorkoutSession, fromId: Long, to: Exercise, sets: Int, reps: Int, weightKg: Double): WorkoutExercise? {
        if (!canSwapInSession(session.id, fromId, to.id)) return null
        val old = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id).first { it.exercise.id == fromId && untouched(it) }
        val replaced = (old.replacedIds() + fromId).distinct().takeLast(MAX_REPLACED_IDS).joinToString(",")
        exerciseSetRepository.deleteAll(exerciseSetRepository.findByWorkoutExerciseId(old.id))
        workoutExerciseRepository.delete(old)
        val row = workoutExerciseRepository.save(
            WorkoutExercise(
                session = session, exercise = to, orderInSession = old.orderInSession,
                addedBy = WorkoutExercise.ADDED_BY_COACH, replacedExerciseIds = replaced,
            )
        )
        repeat(sets) { i ->
            exerciseSetRepository.save(ExerciseSet(workoutExercise = row, setNumber = i + 1, weight = weightKg, reps = reps, completed = false))
        }
        logger.info("Coach swapped exercise {} -> {} in session {} ({}x{})", fromId, to.id, session.id, sets, reps)
        return row
    }

    /**
     * 앱의 운동 블록에는 운동 ID만 있고 WorkoutExercise ID는 없다. 같은 종목을 두 번 넣어도
     * 한 행을 두 번 덮어쓰지 않도록 이전 순서대로 하나씩 대응시킨다. 세션 행 잠금 안에서 호출한다.
     * 진행 중 부분 갱신, 홈에서 보낸 빈 완료 목록에는 없는 행을 지우지 않는다.
     */
    private fun matchExercises(sessionId: Long, ids: List<Long>, finalList: Boolean = false): List<WorkoutExercise?> {
        if (ids.isEmpty()) return emptyList()
        val remaining = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sessionId)
            .groupBy { it.exercise.id }.mapValues { ArrayDeque(it.value) }
        val matched = ids.map { remaining[it]?.removeFirstOrNull() }
        if (finalList) {
            val removed = remaining.values.flatten()
            if (removed.isNotEmpty()) workoutExerciseRepository.deleteAll(removed)
        }
        return matched
    }

    // 세션 행 잠금 + READ COMMITTED: 겹친 업데이트·완료 요청을 차례로, 앞 요청이 남긴 최신 세트를 보고 처리한다
    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun completeWorkout(userId: Long, sessionId: Long, request: CompleteWorkoutRequestV2): CompleteWorkoutResponseV2 {
        val session = sharedSupport.findUserSessionForUpdate(userId, sessionId)
        request.exercises.forEach { e -> e.sets.forEach { SetValueRules.check(it.weight, it.reps) } }
        // 서버가 닫은 세션(AUTO_IDLE)에 앱이 늦게 '완료'를 보내면 오류 대신 앱의 기록으로 다시 완료한다
        val reclosingAutoIdle = isAutoClosed(session)
        // 프로그램 진행·트레이너 반응은 이미 센 세션
        val alreadyCounted = reclosingAutoIdle || session.closeReason == CLOSE_REOPENED
        // 응답이 끊겨 앱이 다시 보낸 완료: 다시 세지 않고 성공
        if (session.status == SessionStatus.COMPLETED && !reclosingAutoIdle) return closedResponse(session)
        val abandoned = session.status == SessionStatus.ABANDONED
        if (session.status != SessionStatus.IN_PROGRESS && !abandoned && !reclosingAutoIdle) {
            throw IllegalStateException("Session is already ${session.status}")
        }
        // 목록 없는 완료(앱의 '완료하지 않고 끝내기')는 DB 에 남은 완료 세트로 계산한다
        val stored = if (request.exercises.isEmpty()) {
            setsOf(session).mapValues { (_, sets) -> sets.filter { it.completed } }.filterValues { it.isNotEmpty() }
        } else emptyMap()
        val requestHasCompleted = request.exercises.any { e -> e.sets.any { it.completed } }
        if (abandoned && !requestHasCompleted && stored.isEmpty()) return closedResponse(session)

        val locale = sharedSupport.resolveLocale(userId)
        val completedExerciseMap = request.exercises.associate { completedExercise ->
            completedExercise.exerciseId to exerciseRepository.findById(completedExercise.exerciseId)
                .orElseThrow { ResourceNotFoundException("Exercise not found") }
        }
        val translations = sharedSupport.translationMap(completedExerciseMap.values + stored.keys.map { it.exercise }, locale)

        logger.debug("completeWorkout - sessionId: {}", sessionId)
        logger.debug("request.exercises.size: {}", request.exercises.size)
        logger.debug("request.duration: {}", request.duration)

        // 늦게 온 완료(닫힌 세션, 목록 없는 완료)는 보낸 시각이 아니라 마지막 세트 시각이 끝난 시각이다
        val now = AppTime.utcNow()
        val late = abandoned || reclosingAutoIdle
        val completedAt = request.endedAt?.let { AppTime.parseClientDateTime(it, sharedSupport.resolveTimeZone(userId)) }
            ?: if (late || request.exercises.isEmpty()) {
                val requestLast = request.exercises.flatMap { it.sets }.filter { it.completed }.mapNotNull { it.completedAt }
                    .maxOfOrNull { AppTime.parseClientDateTime(it, sharedSupport.resolveTimeZone(userId)) }
                requestLast
                    ?: stored.values.flatten().mapNotNull { it.completedAt }.maxOrNull()
                    ?: request.duration.takeIf { late && it > 0 }?.let { minOf(session.startTime.plusMinutes(it.toLong()), now) }
                    ?: now
            } else now
        val serverDuration = ChronoUnit.MINUTES.between(session.startTime, completedAt).toInt().coerceAtLeast(0)
        val normalizedDuration = normalizeDuration(request.duration, serverDuration)

        session.endTime = completedAt
        session.duration = normalizedDuration
        request.notes?.let { session.notes = it }

        if (request.exercises.isEmpty() && stored.isEmpty()) {
            // 한 세트도 안 했다 — 운동으로 세지 않는다(연속 기록·업적·프로그램·알림·트레이너 반응 없음)
            session.status = SessionStatus.ABANDONED
            session.closeReason = CLOSE_EMPTY
            workoutSessionRepository.save(session)
            return closedResponse(session)
        }

        session.status = SessionStatus.COMPLETED
        session.closeReason = com.richjun.liftupai.domain.workout.util.IdleSessionPolicy.CLOSE_USER_FINISH
        // 사람이 할 수 없는 속도로 끝난 세션(304: 15세트 46초)은 표시하고 PR 을 만들지 않는다 — 완료 기록은 남긴다
        val completedSetCount = if (request.exercises.isEmpty()) stored.values.sumOf { it.size }
            else request.exercises.sumOf { e -> e.sets.count { it.completed } }
        val implausible = com.richjun.liftupai.domain.workout.util.SessionQuality.implausible(session.startTime, completedAt, completedSetCount)
        if (implausible) {
            session.dataQuality = com.richjun.liftupai.domain.workout.util.SessionQuality.IMPLAUSIBLE_SPEED
            logger.info("Session {} flagged {}: {} sets in {}s", session.id, session.dataQuality, completedSetCount,
                java.time.Duration.between(session.startTime, completedAt).seconds)
            runCatching { appEventService?.recordServer(userId, "session_quality_flag", mapOf("sets" to completedSetCount,
                "seconds" to java.time.Duration.between(session.startTime, completedAt).seconds)) }
        }

        var totalVolume = 0.0
        var totalSets = 0
        val personalRecords = mutableListOf<PersonalRecordInfo>()
        val v3 = reco3Linker?.enabled(userId) == true

        if (request.exercises.isEmpty()) {
            totalSets = completedSetCount
            totalVolume = applyVolume(stored)
            if (!implausible) recordPersonalRecords(session.user, stored, completedAt).forEach { (exercise, record, previous) ->
                personalRecords.add(PersonalRecordInfo(
                    exerciseName = sharedSupport.localizedName(exercise, locale, translations),
                    weight = record.weight,
                    reps = record.reps,
                    previousBest = previous
                ))
            }
        } else {
            // 완료된 운동 세트 저장 — 운동 중 /update 가 이미 저장한 세트를 지우고 완료 요청의 세트로 바꾼다.
            // 예전엔 기존 세트 뒤에 덧붙여, 운동을 완료할 때마다 기록·볼륨이 두 배가 됐다(2026-07~10, 13세션).
            val matched = matchExercises(session.id, request.exercises.map { it.exerciseId }, finalList = v3)
            request.exercises.forEachIndexed { index, completedExercise ->
                val exercise = completedExerciseMap.getValue(completedExercise.exerciseId)
                val workoutExercise = matched[index] ?: workoutExerciseRepository.save(
                    WorkoutExercise(session = session, exercise = exercise, orderInSession = index)
                )
                if (v3) workoutExercise.orderInSession = index
                linkPrescription(workoutExercise, completedExercise.prescriptionId)
                val existing = exerciseSetRepository.findByWorkoutExerciseId(workoutExercise.id)
                if (existing.isNotEmpty()) exerciseSetRepository.deleteAll(existing)
                workoutExercise.sets.clear()
                workoutExercise.totalVolume = 0.0

                logger.debug("Exercise {} (ID: {}), sets: {}, completed: {}",
                    exercise.name, completedExercise.exerciseId,
                    completedExercise.sets.size, completedExercise.sets.count { it.completed })

                // /complete도 /update와 같은 최종 목록이다. v3는 실패한 증량과 피드백만 남긴 날을 구분해야 한다.
                // 미완료 세트는 성공·볼륨·개인 기록에는 절대 넣지 않는다.
                val secondsLimit = if (v3) reco3Linker?.secondsLimit(exercise.id) else null
                completedExercise.sets.forEach setLoop@{ setDto ->
                    if (!setDto.completed && !v3) return@setLoop
                    val safeWeight = if (secondsLimit != null) 0.0 else setDto.weight
                    val safeReps = setDto.reps.coerceIn(0, secondsLimit ?: 100)

                    val exerciseSet = ExerciseSet(
                        workoutExercise = workoutExercise,
                        setNumber = workoutExercise.sets.size + 1,
                        weight = safeWeight,
                        reps = safeReps,
                        restTime = setDto.restTaken,
                        rpe = setDto.rpe,  // RPE 추가
                        completed = setDto.completed,
                        completedAt = if (setDto.completed) {
                            setDto.completedAt?.let { AppTime.parseClientDateTime(it, sharedSupport.resolveTimeZone(userId)) } ?: completedAt
                        } else null
                    )
                    workoutExercise.sets.add(exerciseSet)
                    exerciseSetRepository.save(exerciseSet)
                    if (!setDto.completed) return@setLoop
                    totalSets++
                    val volume = safeWeight * safeReps
                    totalVolume += volume
                    workoutExercise.totalVolume = (workoutExercise.totalVolume ?: 0.0) + volume

                    // 개인 기록 확인
                    val previousRecord = personalRecordRepository.findTopByUserAndExerciseOrderByWeightDesc(
                        user = session.user,
                        exercise = exercise
                    )

                    if (!implausible && !SetValueRules.suspicious(safeWeight, previousRecord?.weight) &&
                        (previousRecord == null || safeWeight > previousRecord.weight)) {
                        val newRecord = com.richjun.liftupai.domain.workout.entity.PersonalRecord(
                            user = session.user,
                            exercise = exercise,
                            weight = safeWeight,
                            reps = safeReps,
                            date = completedAt
                        )
                        personalRecordRepository.save(newRecord)

                        personalRecords.add(PersonalRecordInfo(
                            exerciseName = sharedSupport.localizedName(exercise, locale, translations),
                            weight = safeWeight,
                            reps = safeReps,
                            previousBest = previousRecord?.weight ?: 0.0
                        ))
                    }
                }
            }
        }

        logger.debug("Final totalVolume: {}", totalVolume)
        logger.debug("Final totalSets: {}", totalSets)

        session.totalVolume = totalVolume
        session.caloriesBurned = calculateCaloriesBurned(normalizedDuration, totalVolume)
        workoutSessionRepository.save(session)

        logger.debug("Saved session with totalVolume: {}", session.totalVolume)

        // UserProfile 업데이트 - lastWorkoutDate
        val profile = userProfileRepository.findByUser_Id(userId)
        if (profile.isPresent) {
            val userProfile = profile.get()
            if (!late || userProfile.lastWorkoutDate?.isAfter(completedAt) != true) userProfile.lastWorkoutDate = completedAt
            userProfileRepository.save(userProfile)
        }

        // MuscleRecovery 엔티티 업데이트 - 운동한 근육들 기록
        val workedIds = if (request.exercises.isEmpty()) stored.keys.map { it.exercise.id } else request.exercises.map { it.exerciseId }
        updateMuscleRecoveryAfterWorkout(session.user, workedIds, completedAt)

        // 스트릭 업데이트 — 늦게 온 완료는 운동한 날에
        updateWorkoutStreak(session.user, if (late) AppTime.toUserLocalDate(completedAt, sharedSupport.resolveTimeZone(userId)) else null)

        // 업적 확인
        val milestones = checkMilestones(session.user, session)

        // Update program enrollment if active
        try {
            val activeEnrollment = if (alreadyCounted) null else userProgramEnrollmentRepository
                .findFirstByUserAndStatusOrderByStartDateDesc(session.user, EnrollmentStatus.ACTIVE)
            if (activeEnrollment != null) {
                activeEnrollment.totalCompletedWorkouts += 1
                activeEnrollment.lastActiveDate = AppTime.utcNow()
                userProgramEnrollmentRepository.save(activeEnrollment)
            }
        } catch (e: Exception) {
            logger.error("Failed to update program enrollment for user ${session.user.id}: ${e.message}", e)
            // Non-blocking — workout completion should succeed even if enrollment update fails
        }

        // 통계 계산
        val stats = workoutStatsService.calculateWorkoutStats(session.user)

        // FCM 운동 완료 알림 발송
        try {
            val prText = if (personalRecords.isNotEmpty()) {
                NotificationLocalization.message("notification.workout_complete.pr", locale, personalRecords.size)
            } else ""
            val volumeStr = String.format("%.0f", totalVolume)
            notificationService?.sendPushNotification(
                PushNotificationRequest(
                    userId = userId,
                    title = NotificationLocalization.message("notification.title.workout_complete", locale),
                    body = NotificationLocalization.message("notification.workout_complete.body", locale, normalizedDuration, totalSets, volumeStr) + prText,
                    data = mapOf("type" to "workout_complete", "sessionId" to sessionId.toString())
                )
            )
        } catch (e: Exception) {
            logger.error("Failed to send workout completion notification for user $userId", e)
        }

        reco3Linker?.afterSave(userId, session.id)

        // 트레이너가 채팅에서 오늘 결과에 반응한다(실패해도 완료 처리는 계속). 서버가 자동으로 닫을 때 이미 반응했으면 다시 안 한다.
        // 완료가 커밋된 뒤에 — 반응 끝의 '다음 Day' 는 홈과 같은 계산(v3 회전: 마지막으로 한 Day 의 다음)이라 방금 끝낸 세션이 보여야 한다.
        // 처방 연결(reco3Linker — 세션의 Day 번호를 적는다)도 커밋 뒤라 그보다 뒤에 등록한다(같은 순서로 돈다).
        // 커밋 전 따로 커밋하던 때는 저장된 current_day + 1 로 셌다(12-29 524: 다리 Day 5 를 끝냈는데 "다음은 Day 2 하체", 홈은 Day 1 상체)
        if (!alreadyCounted) {
            val reactUser = session.user
            val reactSets = totalSets
            val reactVolume = totalVolume
            afterCommit {
                try {
                    trainerMessageService?.onWorkoutCompleted(reactUser, reactSets, reactVolume, normalizedDuration, implausible)
                } catch (e: Exception) {
                    logger.warn("Trainer feedback failed for user ${reactUser.id}: ${e.message}")
                }
            }
        }

        return CompleteWorkoutResponseV2(
            success = true,
            summary = WorkoutSummaryV2(
                duration = normalizedDuration,
                totalVolume = totalVolume,
                totalSets = totalSets,
                exerciseCount = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id).size,
                caloriesBurned = session.caloriesBurned ?: 0
            ),
            achievements = AchievementsInfo(
                newPersonalRecords = personalRecords,
                milestones = milestones
            ),
            stats = stats
        )
    }

    /** 이미 닫힌 세션에 다시 온 완료 — 아무것도 바꾸지 않고 저장된 값을 돌려준다 */
    private fun closedResponse(session: WorkoutSession): CompleteWorkoutResponseV2 {
        val sets = setsOf(session)
        return CompleteWorkoutResponseV2(
            success = true,
            summary = WorkoutSummaryV2(
                duration = session.duration ?: 0,
                totalVolume = session.totalVolume ?: 0.0,
                totalSets = sets.values.sumOf { list -> list.count { it.completed } },
                exerciseCount = sets.size,
                caloriesBurned = session.caloriesBurned ?: 0
            ),
            achievements = AchievementsInfo(newPersonalRecords = emptyList(), milestones = emptyList()),
            stats = workoutStatsService.calculateWorkoutStats(session.user)
        )
    }

    /** 완료 세트의 볼륨을 종목 행에 적고 합계를 돌려준다 */
    private fun applyVolume(done: Map<WorkoutExercise, List<ExerciseSet>>): Double = done.entries.sumOf { (we, list) ->
        list.sumOf { it.weight.coerceIn(0.0, 500.0) * it.reps.coerceIn(0, 100) }.also { we.totalVolume = it }
    }

    /** DB 의 완료 세트로 개인 기록 — 앱의 완료와 같은 규칙(그 종목 최고 무게를 넘으면 새 기록). (종목, 새 기록, 이전 최고) */
    private fun recordPersonalRecords(
        user: com.richjun.liftupai.domain.auth.entity.User,
        done: Map<WorkoutExercise, List<ExerciseSet>>,
        fallbackAt: LocalDateTime,
    ): List<Triple<Exercise, com.richjun.liftupai.domain.workout.entity.PersonalRecord, Double>> {
        val sorted = done.entries.flatMap { (we, sets) -> sets.map { we to it } }
            .sortedWith(compareBy({ it.second.completedAt ?: fallbackAt }, { it.second.setNumber }))
        return sorted.mapNotNull { (we, set) ->
            val weight = set.weight.coerceIn(0.0, 500.0)
            val previous = personalRecordRepository.findTopByUserAndExerciseOrderByWeightDesc(user = user, exercise = we.exercise)
            if (weight <= 0 || (previous != null && weight <= previous.weight) ||
                SetValueRules.suspicious(weight, previous?.weight)) return@mapNotNull null
            val record = personalRecordRepository.save(com.richjun.liftupai.domain.workout.entity.PersonalRecord(
                user = user, exercise = we.exercise, weight = weight, reps = set.reps.coerceIn(0, 100), date = set.completedAt ?: fallbackAt,
            ))
            Triple(we.exercise, record, previous?.weight ?: 0.0)
        }
    }

    /**
     * 끝내기를 안 누른 세션을 완료로 닫는다([IdleSessionPolicy] — 마지막 세트 뒤 3시간 무활동, 처방 세트 절반 이상, 정상 속도).
     * 한 번 닫혔다가 앱이 다시 연 세션은 이미 '한 것'이라 3시간 무활동만 본다.
     * @return 닫았으면 true
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun autoCloseIfIdle(sessionId: Long, now: LocalDateTime = AppTime.utcNow()): Boolean {
        val session = workoutSessionRepository.findByIdForUpdate(sessionId).orElse(null) ?: return false
        if (session.status != SessionStatus.IN_PROGRESS) return false
        val sets = setsOf(session)
        val planned = sets.values.sumOf { it.size }
        val done = sets.values.flatten().filter { it.completed }
        val lastAt = done.mapNotNull { it.completedAt }.maxOrNull()
        val eligible = if (session.closeReason == CLOSE_REOPENED) {
            lastAt != null && !lastAt.isAfter(now.minusHours(com.richjun.liftupai.domain.workout.util.IdleSessionPolicy.IDLE_HOURS))
        } else com.richjun.liftupai.domain.workout.util.IdleSessionPolicy.shouldComplete(session.startTime, lastAt, now, done.size, planned)
        if (!eligible) return false
        closeAsCompleted(session, sets, now)
        return true
    }

    /**
     * 앱의 '완료'와 같은 기록을 남기고 닫는다(close_reason AUTO_IDLE): 볼륨·개인 기록·마지막 운동일·근육 회복·연속 기록·업적·
     * 트레이너 반응·프로그램 진행·처방 연결. 운동 완료 푸시는 보내지 않는다. 플랜 Day 는 v3 가 세션 기록으로 넘긴다.
     * 시각은 마지막 세트 완료 시각 — 시간·날짜가 실제 운동과 같게. 세션 행을 잠근 상태에서, 완료 세트가 있을 때만 부른다.
     */
    private fun closeAsCompleted(session: WorkoutSession, sets: Map<WorkoutExercise, List<ExerciseSet>>, now: LocalDateTime) {
        val done = sets.mapValues { (_, list) -> list.filter { it.completed } }.filterValues { it.isNotEmpty() }
        val doneCount = done.values.sumOf { it.size }
        val planned = sets.values.sumOf { it.size }
        val lastAt = done.values.flatten().mapNotNull { it.completedAt }.maxOrNull() ?: now
        val alreadyCounted = session.closeReason == CLOSE_REOPENED
        val implausible = com.richjun.liftupai.domain.workout.util.SessionQuality.implausible(session.startTime, lastAt, doneCount)

        val user = session.user
        val userId = user.id
        val duration = ChronoUnit.MINUTES.between(session.startTime, lastAt).toInt().coerceAtLeast(1)
        val totalVolume = applyVolume(done)
        session.endTime = lastAt
        session.duration = duration
        session.totalVolume = totalVolume
        session.caloriesBurned = calculateCaloriesBurned(duration, totalVolume)
        session.status = SessionStatus.COMPLETED
        session.closeReason = com.richjun.liftupai.domain.workout.util.IdleSessionPolicy.CLOSE_AUTO_IDLE
        if (implausible) session.dataQuality = com.richjun.liftupai.domain.workout.util.SessionQuality.IMPLAUSIBLE_SPEED
        workoutSessionRepository.save(session)

        if (!implausible) recordPersonalRecords(user, done, lastAt)

        userProfileRepository.findByUser_Id(userId).ifPresent { p ->
            if (p.lastWorkoutDate == null || p.lastWorkoutDate!!.isBefore(lastAt)) {
                p.lastWorkoutDate = lastAt
                userProfileRepository.save(p)
            }
        }
        updateMuscleRecoveryAfterWorkout(user, done.keys.map { it.exercise.id }, lastAt)
        updateWorkoutStreak(user, AppTime.toUserLocalDate(lastAt, sharedSupport.resolveTimeZone(userId)))
        checkMilestones(user, session)
        // 처방 연결(세션 Day 번호)이 먼저 — 트레이너 반응의 '다음 Day'(v3 회전)가 이 세션의 Day 를 보게
        reco3Linker?.afterSave(userId, session.id)
        if (!alreadyCounted) {
            // 반응은 따로 커밋되므로 닫기가 커밋된 뒤에 — 새 운동 시작이 실패해 되돌아가면 남기지 않는다
            afterCommit {
                try {
                    trainerMessageService?.onWorkoutCompleted(user, doneCount, totalVolume, duration, implausible)
                } catch (e: Exception) {
                    logger.warn("Trainer feedback (auto close) failed for user {}: {}", userId, e.message)
                }
            }
            try {
                userProgramEnrollmentRepository.findFirstByUserAndStatusOrderByStartDateDesc(user, EnrollmentStatus.ACTIVE)?.let {
                    it.totalCompletedWorkouts += 1
                    it.lastActiveDate = now
                    userProgramEnrollmentRepository.save(it)
                }
            } catch (e: Exception) {
                logger.warn("Program enrollment (auto close) failed for user {}: {}", userId, e.message)
            }
        }
        runCatching {
            appEventService?.recordServer(userId, "workout_auto_closed", mapOf("sets" to doneCount, "planned" to planned, "minutes" to duration,
                "idle_min" to ChronoUnit.MINUTES.between(lastAt, now)))
        }
        logger.info("[AutoClose] session {} user {} completed: {} / {} sets, {} min, volume {}", session.id, userId, doneCount, planned, duration, totalVolume)
    }

    private fun afterCommit(block: () -> Unit) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return block()
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() = block()
        })
    }

    private fun isAutoClosed(session: WorkoutSession): Boolean =
        session.status == SessionStatus.COMPLETED &&
            session.closeReason == com.richjun.liftupai.domain.workout.util.IdleSessionPolicy.CLOSE_AUTO_IDLE

    /** 서버가 무활동으로 닫은 세션에 앱이 이어서 기록하면(휴대폰을 오래 두었다 돌아옴) 다시 진행 중으로 — 앱에 오류를 보이지 않는다 */
    private fun reopenIfAutoClosed(session: WorkoutSession) {
        if (!isAutoClosed(session)) return
        // 그 뒤에 새 운동을 시작했으면 다시 열지 않는다(진행 중이 둘이 되고 옛 운동이 24시간 정리에 ABANDONED 가 된다).
        // 완료 상태 그대로 기록만 받는다.
        if (workoutSessionRepository.findFirstByUserAndStatusOrderByStartTimeDesc(session.user, SessionStatus.IN_PROGRESS).isPresent) return
        session.status = SessionStatus.IN_PROGRESS
        session.endTime = null
        session.closeReason = CLOSE_REOPENED
        workoutSessionRepository.save(session)
        logger.info("[AutoClose] session {} reopened by app update", session.id)
    }

    // 세션 행 잠금 + READ COMMITTED: 앱이 같은 세트를 다시 보내도 행이 늘지 않게 차례로 처리한다
    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun updateSet(userId: Long, sessionId: Long, request: UpdateSetRequest): UpdateSetResponse {
        val session = sharedSupport.findUserSessionForUpdate(userId, sessionId)
        SetValueRules.check(request.weight, request.reps)
        reopenIfAutoClosed(session)

        if (session.status != SessionStatus.IN_PROGRESS && !isAutoClosed(session)) {
            throw IllegalStateException("Workout session is not in progress")
        }

        val exercise = exerciseRepository.findById(request.exerciseId)
            .orElseThrow { ResourceNotFoundException("Exercise not found") }

        // WorkoutExercise를 repository에서 찾기
        val workoutExercises = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id)
        val workoutExercise = workoutExercises.find { it.exercise.id == request.exerciseId }
            ?: WorkoutExercise(
                session = session,
                exercise = exercise,
                orderInSession = workoutExercises.size
            ).also {
                workoutExerciseRepository.save(it)
            }

        linkPrescription(workoutExercise, request.prescriptionId)

        // 운동 행·세트 번호마다 한 행 — 다시 보낸 요청은 그 행을 고친다
        val same = exerciseSetRepository.findByWorkoutExerciseId(workoutExercise.id).filter { it.setNumber == request.setNumber }
        val old = same.firstOrNull()
        val completedAt = if (!request.completed) null
            else old?.completedAt ?: AppTime.parseClientDateTime(request.completedAt, sharedSupport.resolveTimeZone(userId))
        val exerciseSet = old?.copy(weight = request.weight, reps = request.reps, rpe = request.rpe ?: old.rpe,
            completed = request.completed, completedAt = completedAt)
            ?: ExerciseSet(
                workoutExercise = workoutExercise,
                setNumber = request.setNumber,
                weight = request.weight,
                reps = request.reps,
                rpe = request.rpe,  // RPE 추가
                completed = request.completed,
                completedAt = completedAt
            )
        if (same.size > 1) exerciseSetRepository.deleteAll(same.drop(1))

        val savedSet = exerciseSetRepository.save(exerciseSet)
        workoutExercise.sets.removeIf { it.setNumber == request.setNumber }
        workoutExercise.sets.add(savedSet)

        // 개인 기록 확인
        val previousRecord = personalRecordRepository.findTopByUserAndExerciseOrderByWeightDesc(
            session.user,
            exercise
        )

        // 운동 중 세트 기록도 같은 판정 — 시작부터 지금까지 사람이 할 수 없는 속도로 세트가 쌓이면 PR 을 만들지 않는다
        val setsSoFar = workoutExercises.sumOf { we -> we.sets.count { it.completed } } + if (workoutExercises.none { it === workoutExercise }) workoutExercise.sets.count { it.completed } else 0
        val tooFast = com.richjun.liftupai.domain.workout.util.SessionQuality.implausible(session.startTime, AppTime.utcNow(), setsSoFar)
        val isPersonalRecord = request.completed && !tooFast && !SetValueRules.suspicious(request.weight, previousRecord?.weight) && (previousRecord == null || request.weight > previousRecord.weight)

        if (isPersonalRecord) {
            val newRecord = com.richjun.liftupai.domain.workout.entity.PersonalRecord(
                user = session.user,
                exercise = exercise,
                weight = request.weight,
                reps = request.reps,
                date = AppTime.utcNow()
            )
            personalRecordRepository.save(newRecord)
        }

        reco3Linker?.afterSave(userId, session.id)

        return UpdateSetResponse(
            success = true,
            setId = savedSet.id,
            isPersonalRecord = isPersonalRecord,
            previousBest = previousRecord?.let {
                PreviousBest(
                    weight = it.weight,
                    reps = it.reps,
                    date = it.date.format(DateTimeFormatter.ISO_LOCAL_DATE)
                )
            }
        )
    }

    // 세트 완료를 빠르게 연달아 누르면 업데이트가 겹쳐 서로 지운 세트를 다시 지우다 500(낙관적 락 실패)이 났다.
    // 세션 행을 먼저 잠그고(READ COMMITTED) 차례로 처리한다.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun updateSession(userId: Long, sessionId: Long, request: UpdateSessionRequest, localeOverride: String? = null): UpdateSessionResponse {
        // 세션 조회(잠금) — 트랜잭션의 첫 읽기여야 한다
        val session = workoutSessionRepository.findByIdForUpdate(sessionId)
            .orElseThrow { ResourceNotFoundException("Workout session not found") }
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }
        val locale = sharedSupport.resolveLocale(userId, localeOverride)

        if (session.user.id != userId) {
            throw org.springframework.security.access.AccessDeniedException("Access denied")
        }

        // 진행 중인 세션만 업데이트 가능 — 서버가 무활동으로 닫은 세션에 앱이 이어서 기록하면 다시 연다
        reopenIfAutoClosed(session)
        if (session.status != SessionStatus.IN_PROGRESS && !isAutoClosed(session)) {
            throw IllegalStateException("Only sessions in progress can be updated")
        }

        request.exercises.forEach { e -> e.sets.forEach { SetValueRules.check(it.weight, it.reps) } }

        var totalSets = 0
        var completedSets = 0
        var updatedExercises = 0

        // 각 운동별로 업데이트
        val fallbackCompletedAt = request.lastUpdated?.let {
            AppTime.parseClientDateTime(it, sharedSupport.resolveTimeZone(userId))
        } ?: AppTime.utcNow()

        val matched = matchExercises(sessionId, request.exercises.map { it.exerciseId })
        val listed = HashSet<Long>()
        request.exercises.forEachIndexed { index, exerciseData ->
            // 운동 존재 확인
            val exercise = exerciseRepository.findById(exerciseData.exerciseId)
                .orElseThrow { ResourceNotFoundException("Exercise not found: ${exerciseData.exerciseId}") }

            // WorkoutExercise 조회 또는 생성
            val existingWorkoutExercise = matched[index]

            val workoutExercise = if (existingWorkoutExercise == null) {
                // 새로운 운동 추가
                val newWorkoutExercise = WorkoutExercise(
                    session = session,
                    exercise = exercise,
                    orderInSession = exerciseData.orderIndex
                )
                workoutExerciseRepository.save(newWorkoutExercise)
            } else {
                // 앱(1.1.28+)은 운동 중 순서를 바꿀 수 있다 — 보낸 순서를 그대로 따른다
                existingWorkoutExercise.also { it.orderInSession = exerciseData.orderIndex }
            }

            listed.add(workoutExercise.id)
            linkPrescription(workoutExercise, exerciseData.prescriptionId)

            // 기존 세트 삭제
            val existingSets = exerciseSetRepository.findByWorkoutExerciseId(workoutExercise.id)
            exerciseSetRepository.deleteAll(existingSets)

            // 새로운 세트 추가
            var totalVolume = 0.0
            exerciseData.sets.forEach { setData ->
                val exerciseSet = ExerciseSet(
                    workoutExercise = workoutExercise,
                    setNumber = setData.setNumber,
                    weight = setData.weight,
                    reps = setData.reps,
                    rpe = setData.rpe,
                    restTime = setData.restTime,
                    completed = setData.completed,
                    completedAt = if (setData.completed) {
                        setData.completedAt?.let { AppTime.parseClientDateTime(it, sharedSupport.resolveTimeZone(userId)) }
                            ?: fallbackCompletedAt
                    } else null
                )
                exerciseSetRepository.save(exerciseSet)

                totalSets++
                if (setData.completed) {
                    completedSets++
                    totalVolume += setData.weight * setData.reps
                }
            }

            // WorkoutExercise 볼륨 업데이트
            workoutExercise.totalVolume = totalVolume
            workoutExercise.sets.clear()
            workoutExercise.sets.addAll(exerciseSetRepository.findByWorkoutExerciseId(workoutExercise.id))
            workoutExerciseRepository.save(workoutExercise)

            updatedExercises++
        }

        if (request.finalList == true) removeUnlisted(sessionId, listed, request.seenCoachAddedIds.orEmpty().toSet())

        // 세션의 마지막 업데이트 시간 갱신
        session.totalVolume = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sessionId)
            .sumOf { it.totalVolume ?: 0.0 }
        workoutSessionRepository.save(session)

        reco3Linker?.afterSave(userId, sessionId)

        return UpdateSessionResponse(
            success = true,
            message = com.richjun.liftupai.domain.workout.util.WorkoutLocalization.message("session.update.success", locale),
            sessionId = sessionId,
            updatedExercises = updatedExercises,
            totalSets = totalSets,
            completedSets = completedSets
        )
    }

    /** 앱이 뺀 종목 행을 지운다. 한 세트라도 한 행과, 앱이 아직 받지 못한 코치 종목은 남긴다 */
    private fun removeUnlisted(sessionId: Long, listed: Set<Long>, seenCoachIds: Set<Long>) {
        workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sessionId)
            .filter { it.id !in listed && (it.addedBy != WorkoutExercise.ADDED_BY_COACH || it.id in seenCoachIds) && untouched(it) }
            .forEach {
                exerciseSetRepository.deleteAll(exerciseSetRepository.findByWorkoutExerciseId(it.id))
                workoutExerciseRepository.delete(it)
            }
    }

    private fun normalizeDuration(clientDuration: Int, serverDuration: Int): Int {
        if (serverDuration <= 0) {
            return clientDuration.coerceAtLeast(0)
        }

        if (clientDuration <= 0) {
            return serverDuration
        }

        return if (abs(clientDuration - serverDuration) <= 5) clientDuration else serverDuration
    }

    private fun toExerciseDto(
        exercise: Exercise,
        locale: String,
        translations: Map<Long, ExerciseTranslation>
    ): ExerciseDto {
        return ExerciseDto(
            id = exercise.id,
            name = sharedSupport.localizedName(exercise, locale, translations),
            category = exercise.category.name,
            muscleGroups = exercise.muscleGroups.map { com.richjun.liftupai.domain.workout.util.WorkoutLocalization.muscleGroupName(it, locale) },
            equipment = exercise.equipment?.let { com.richjun.liftupai.domain.workout.util.WorkoutLocalization.equipmentName(it.name, locale) },
            instructions = sharedSupport.localizedInstructions(exercise, locale, translations)
        )
    }

    private fun calculateCaloriesBurned(duration: Int, totalVolume: Double): Int {
        val baseCalories = duration * 5
        val volumeBonus = (totalVolume / 1000) * 2
        return (baseCalories + volumeBonus).toInt()
    }

    private fun updateWorkoutStreak(
        user: com.richjun.liftupai.domain.auth.entity.User,
        day: java.time.LocalDate? = null,
    ): WorkoutStreak {
        val zoneId = sharedSupport.resolveTimeZone(user.id)
        val today = day ?: AppTime.currentUserDate(zoneId)
        val existingStreak = workoutStreakRepository.findByUserAndDate(user, today)

        return if (existingStreak == null) {
            val yesterday = workoutStreakRepository.findByUserAndDate(user, today.minusDays(1))
            val currentStreak = (yesterday?.currentStreak ?: 0) + 1

            workoutStreakRepository.save(WorkoutStreak(
                user = user,
                date = today,
                currentStreak = currentStreak,
                longestStreak = maxOf(currentStreak, yesterday?.longestStreak ?: 0)
            ))
        } else {
            existingStreak
        }
    }

    private fun checkMilestones(user: com.richjun.liftupai.domain.auth.entity.User, session: WorkoutSession): List<String> {
        val milestones = mutableListOf<String>()
        val unlockedAchievements = mutableListOf<Achievement>()

        val totalWorkouts = workoutSessionRepository.countByUserAndStatus(user, SessionStatus.COMPLETED)

        when (totalWorkouts) {
            1L -> unlockAchievement(user, "first_workout", milestones, unlockedAchievements)
            10L -> unlockAchievement(user, "workout_10", milestones, unlockedAchievements)
            50L -> unlockAchievement(user, "workout_50", milestones, unlockedAchievements)
            100L -> unlockAchievement(user, "workout_100", milestones, unlockedAchievements)
            200L -> unlockAchievement(user, "workout_200", milestones, unlockedAchievements)
        }

        val currentStreak = workoutStatsService.calculateCurrentStreak(user, sharedSupport.resolveTimeZone(user.id))
        when (currentStreak) {
            7 -> unlockAchievement(user, "week_streak_7", milestones, unlockedAchievements)
            14 -> unlockAchievement(user, "week_streak_14", milestones, unlockedAchievements)
            30 -> unlockAchievement(user, "month_streak_30", milestones, unlockedAchievements)
            60 -> unlockAchievement(user, "month_streak_60", milestones, unlockedAchievements)
        }

        val totalVolume = session.totalVolume ?: 0.0
        if (totalVolume >= 10000) unlockAchievement(user, "volume_10000", milestones, unlockedAchievements)
        if (totalVolume >= 20000) unlockAchievement(user, "volume_20000", milestones, unlockedAchievements)

        val duration = session.duration ?: 0
        if (duration >= 60) unlockAchievement(user, "duration_60", milestones, unlockedAchievements)
        if (duration >= 90) unlockAchievement(user, "duration_90", milestones, unlockedAchievements)

        unlockedAchievements.forEach { achievement ->
            achievementRepository.save(achievement)
        }

        return milestones
    }

    private fun unlockAchievement(
        user: com.richjun.liftupai.domain.auth.entity.User,
        code: String,
        milestones: MutableList<String>,
        unlockedAchievements: MutableList<Achievement>
    ) {
        milestones.add(code)
        if (!achievementRepository.existsByUserAndCode(user, code)) {
            unlockedAchievements.add(createAchievement(user, code))
        }
    }

    private fun createAchievement(
        user: com.richjun.liftupai.domain.auth.entity.User,
        code: String
    ): Achievement {
        val definition = WorkoutAchievementCatalog.definition(code)
            ?: throw IllegalArgumentException("Unknown achievement code: $code")

        val locale = sharedSupport.resolveLocale(user.id)
        return Achievement(
            user = user,
            code = code,
            name = WorkoutAchievementCatalog.name(code, locale),
            description = WorkoutAchievementCatalog.description(code, locale),
            icon = definition.icon,
            type = definition.type,
            unlockedAt = AppTime.utcNow()
        )
    }

    /**
     * 운동 완료 후 근육 회복 데이터를 업데이트합니다.
     * MuscleRecovery 엔티티에 각 근육별로 마지막 운동 시간을 기록합니다.
     */
    private fun updateMuscleRecoveryAfterWorkout(
        user: com.richjun.liftupai.domain.auth.entity.User,
        exerciseIds: List<Long>,
        completedAt: LocalDateTime
    ) {
        val now = completedAt
        val muscleGroupsWorked = mutableSetOf<String>()

        // 완료된 운동들에서 근육 그룹 추출
        exerciseIds.distinct().forEach { exerciseId ->
            val exercise = exerciseRepository.findById(exerciseId).orElse(null)
            if (exercise != null) {
                logger.debug("Exercise {} (ID: {})", exercise.name, exercise.id)
                logger.debug("- Category: {}", exercise.category)
                logger.debug("- MuscleGroups: {}", exercise.muscleGroups.map { it.name })

                // Exercise의 muscleGroups에서 canonical key 가져오기
                exercise.muscleGroups.forEach { muscleGroup ->
                    val muscleKey = muscleGroup.name.lowercase()
                    muscleGroupsWorked.add(muscleKey)
                    logger.debug("Added muscle group: {} -> {}", muscleGroup.name, muscleKey)
                }

                // Exercise의 category를 기본 target key로도 추가
                val categoryMuscle = WorkoutTargetResolver.focusForCategory(exercise.category)
                    ?.let { WorkoutTargetResolver.key(it) }
                categoryMuscle?.let {
                    muscleGroupsWorked.add(it)
                    logger.debug("Added category muscle: {} -> {}", exercise.category, it)
                }
            }
        }

        logger.debug("Total muscle groups to save: {}", muscleGroupsWorked)

        // 각 근육 그룹에 대해 MuscleRecovery 업데이트
        muscleGroupsWorked.forEach { muscleGroup ->
            logger.debug("Processing muscle group: {}", muscleGroup)

            val muscleRecovery = muscleRecoveryRepository.findByUserAndMuscleGroup(user, muscleGroup)
                .orElseGet {
                    logger.debug("Creating new MuscleRecovery for {}", muscleGroup)
                    MuscleRecovery(
                        user = user,
                        muscleGroup = muscleGroup,
                        lastWorked = now,
                        recoveryPercentage = 0,
                        feelingScore = 5,
                        soreness = 3
                    )
                }

            if (muscleRecovery.lastWorked?.isAfter(now) == true) return@forEach // 늦게 온 옛 운동이 최신 기록을 덮지 않는다
            muscleRecovery.lastWorked = now
            muscleRecovery.recoveryPercentage = 0  // 운동 직후는 0%
            muscleRecovery.soreness = 3  // 기본 근육통 레벨
            muscleRecovery.updatedAt = now

            val saved = muscleRecoveryRepository.save(muscleRecovery)
            logger.debug("Saved MuscleRecovery ID: {} for muscle: {}", saved.id, muscleGroup)
        }

        // UserProfile의 muscleRecovery JSON 업데이트 (하위 호환성)
        val profile = userProfileRepository.findByUser_Id(user.id)
        if (profile.isPresent) {
            val userProfile = profile.get()
            val muscleRecoveryJson = mutableMapOf<String, String>()
            muscleGroupsWorked.forEach { muscleGroup ->
                muscleRecoveryJson[muscleGroup] = now.toString()
            }
            userProfile.muscleRecovery = com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(muscleRecoveryJson)
            userProfileRepository.save(userProfile)
        }
    }
}
