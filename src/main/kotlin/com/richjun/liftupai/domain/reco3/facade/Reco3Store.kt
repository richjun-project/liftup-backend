package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.reco3.engine.Effort
import com.richjun.liftupai.domain.reco3.engine.LoadUnit
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.domain.workout.entity.WorkoutExercise
import com.richjun.liftupai.domain.workout.repository.ExerciseRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutExerciseRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutSessionRepository
import com.richjun.liftupai.domain.workout.service.ExerciseCatalogCache
import com.richjun.liftupai.global.exception.BadRequestException
import com.richjun.liftupai.global.exception.ResourceNotFoundException
import com.richjun.liftupai.global.time.AppTime
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.ZoneId

/**
 * 추천 v3 의 사용자 입력 저장: 피드백, 내 무게, 보충 빼기.
 * 검사는 [check*] 가 예외 없이 먼저 한다 — 채팅 도구는 그 결과로 실패를 돌려주고(채팅 트랜잭션을 rollback-only 로 만들지 않게),
 * API 는 실패면 400/404 로 바꾼다. 저장 메서드는 바깥 트랜잭션에 참여한다(채팅에서 저장한 값을 같은 답에서 바로 읽을 수 있게).
 */
@Service
class Reco3Store(
    private val exerciseRepository: ExerciseRepository,
    private val catalogCache: ExerciseCatalogCache,
    private val reco3Catalog: Reco3Catalog,
    private val userSettingsRepository: UserSettingsRepository,
    private val sessionRepository: WorkoutSessionRepository,
    private val workoutExerciseRepository: WorkoutExerciseRepository,
    private val prescriptionRepository: RecoPrescriptionRepository,
    private val workingWeightRepository: RecoWorkingWeightRepository,
    private val dismissalRepository: RecoCatchUpDismissalRepository,
    private val feedbackRepository: RecoFeedbackRepository,
) {
    @PersistenceContext
    private lateinit var em: EntityManager

    fun zoneOf(userId: Long): ZoneId = AppTime.resolveZoneId(userSettingsRepository.findByUser_Id(userId).orElse(null)?.timeZone)

    fun today(userId: Long): LocalDate = AppTime.currentUserDate(zoneOf(userId))

    fun exerciseExists(exerciseId: Long): Boolean =
        catalogCache.get().byId.containsKey(exerciseId) || exerciseRepository.existsById(exerciseId)

    /** 이 종목의 무게 표기 단위(카탈로그에 없으면 null) */
    fun loadUnitOf(exerciseId: Long): LoadUnit? {
        val ex = catalogCache.get().byId[exerciseId] ?: exerciseRepository.findById(exerciseId).orElse(null) ?: return null
        return reco3Catalog.catalog.resolve(with(Reco3InputLoader) { ex.toRef(ex.name) }).loadUnit
    }

    // ── 내 무게 ─────────────────────────────────────────────────────

    /** 문제가 없으면 null, 있으면 실패 코드(unknown_exercise / no_load / bad_load / bad_reps) */
    fun checkWorkingWeight(exerciseId: Long, loadKg: Double?, reps: Int?): String? {
        val unit = loadUnitOf(exerciseId) ?: return "unknown_exercise"
        if (unit == LoadUnit.NONE || unit == LoadUnit.TIME) return "no_load"
        val min = if (unit == LoadUnit.ASSIST) 0.0 else MIN_LOAD
        if (loadKg == null || !loadKg.isFinite() || loadKg < min || loadKg > MAX_LOAD) return "bad_load"
        if (reps == null || reps !in 1..MAX_REPS) return "bad_reps"
        return null
    }

    /** 사용자·종목·오늘(사용자 시간대)마다 한 줄 — 같은 날 다시 고치면 덮어쓴다. 먼저 [checkWorkingWeight] 를 통과해야 한다. */
    @Transactional
    fun saveWorkingWeight(userId: Long, exerciseId: Long, loadKg: Double, reps: Int): RecoWorkingWeight {
        val today = today(userId)
        val now = AppTime.utcNow()
        val row = workingWeightRepository.findFirstByUserIdAndExerciseIdAndSetDate(userId, exerciseId, today)
        if (row != null) {
            row.loadKg = loadKg
            row.reps = reps
            row.createdAt = now
            return workingWeightRepository.save(row)
        }
        return workingWeightRepository.save(
            RecoWorkingWeight(userId = userId, exerciseId = exerciseId, loadKg = loadKg, reps = reps, setDate = today, createdAt = now)
        )
    }

    /** API 용: 검사 실패를 400/404 로 */
    @Transactional
    fun setWorkingWeight(userId: Long, exerciseId: Long, loadKg: Double?, reps: Int?): RecoWorkingWeight {
        when (checkWorkingWeight(exerciseId, loadKg, reps)) {
            null -> {}
            "unknown_exercise" -> throw ResourceNotFoundException("Exercise $exerciseId not found")
            "no_load" -> throw BadRequestException("Exercise $exerciseId has no load")
            "bad_load" -> throw BadRequestException("load_kg must be between 0 and $MAX_LOAD")
            else -> throw BadRequestException("reps must be between 1 and $MAX_REPS")
        }
        return saveWorkingWeight(userId, exerciseId, loadKg!!, reps!!)
    }

    // ── 보충 빼기 ───────────────────────────────────────────────────

    /** 오늘(사용자 시간대) 이 보충 종목을 뺐다. 같은 날 두 번 눌러도 한 줄. 뺀 날짜를 돌려준다. */
    @Transactional
    fun dismissCatchUp(userId: Long, exerciseId: Long?): LocalDate {
        if (exerciseId == null || exerciseId <= 0) throw BadRequestException("exercise_id is required")
        if (!exerciseExists(exerciseId)) throw BadRequestException("Exercise $exerciseId not found")
        val today = today(userId)
        if (!dismissalRepository.existsByUserIdAndExerciseIdAndDismissedDate(userId, exerciseId, today)) {
            dismissalRepository.save(
                RecoCatchUpDismissal(userId = userId, exerciseId = exerciseId, dismissedDate = today, createdAt = AppTime.utcNow())
            )
        }
        return today
    }

    // ── 피드백 ──────────────────────────────────────────────────────

    class FeedbackResult(val row: RecoFeedback, val applied: Boolean)

    /**
     * 쉬움/적당/힘듦. session_id 가 있으면(내 세션일 때) 그 세션, 없으면 진행 중인 세션의 그 종목 행에 바로 적는다.
     * 세션·종목 행을 못 찾으면 원본만 남기고(applied=false) 다음 세션 저장 때 연결한다 — 어느 쪽이든 200.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun feedback(userId: Long, req: Reco3FeedbackRequest): FeedbackResult {
        val exerciseId = req.exerciseId?.takeIf { it > 0 } ?: throw BadRequestException("exercise_id is required")
        val effort = req.effort?.trim()?.uppercase()?.let { v -> Effort.values().firstOrNull { it.name == v } }
            ?: throw BadRequestException("effort must be EASY, OK or HARD")
        val stage = req.stage?.trim()?.uppercase()?.takeIf { it == STAGE_FIRST_SET || it == STAGE_EXERCISE }
            ?: throw BadRequestException("stage must be FIRST_SET or EXERCISE")
        if (!exerciseExists(exerciseId)) throw BadRequestException("Exercise $exerciseId not found")

        // /update와 첫 세트 피드백은 앱에서 동시에 올 수 있다. 연결부와 같은 순서(세션 → 처방)로 잠근다.
        val sessionId = req.sessionId?.let { id ->
            sessionRepository.findByIdForUpdate(id).orElse(null)?.takeIf { it.user.id == userId }?.id
        } ?: activeSessionId(userId)?.let { id ->
            sessionRepository.findByIdForUpdate(id).orElse(null)?.takeIf { it.status == SessionStatus.IN_PROGRESS }?.id
        }
        val rx = req.prescriptionId?.let { id ->
            prescriptionRepository.findForFeedback(id, userId, exerciseId)
                ?.takeIf { it.sessionId == null || it.sessionId == sessionId }
        }

        val row = feedbackRepository.save(
            RecoFeedback(
                userId = userId, sessionId = sessionId, exerciseId = exerciseId, effort = Reco3InputLoader.effortCode(effort),
                stage = stage, prescriptionId = rx?.id, createdAt = AppTime.utcNow(),
            )
        )
        val target = sessionId?.let { sid -> workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sid).lastOrNull { it.exercise.id == exerciseId } }
        if (target != null) {
            apply(target, row, rx)
            row.applied = true
        }
        return FeedbackResult(row, row.applied)
    }

    /** 피드백 한 줄을 세션의 종목 행에 적는다(처방 연결이 비어 있으면 함께). */
    fun apply(target: WorkoutExercise, row: RecoFeedback, rx: RecoPrescription?, pending: Boolean = false) {
        val first = row.stage == STAGE_FIRST_SET
        // 지금 막 저장한 답은 정정할 수 있다. 뒤늦게 연결한 대기 답은 비어 있는 단계만 채운다.
        if (pending && (if (first) target.firstSetEffort else target.effort) != null) return
        if (first) target.firstSetEffort = row.effort else target.effort = row.effort
        target.effortAt = maxOf(row.createdAt, target.effortAt ?: row.createdAt)
        if (target.prescriptionId == null && rx != null && (rx.sessionId == null || rx.sessionId == target.session.id)) {
            target.prescriptionId = rx.id
            rx.sessionId = target.session.id
        }
    }

    private fun activeSessionId(userId: Long): Long? = em.createQuery(
        "select s.id from WorkoutSession s where s.user.id = :uid and s.status = :st order by s.startTime desc, s.id desc",
        java.lang.Long::class.java,
    ).setParameter("uid", userId).setParameter("st", SessionStatus.IN_PROGRESS).setMaxResults(1).resultList.firstOrNull()?.toLong()

    companion object {
        const val STAGE_FIRST_SET = "FIRST_SET"
        const val STAGE_EXERCISE = "EXERCISE"
        const val MIN_LOAD = 0.5
        const val MAX_LOAD = 600.0
        const val MAX_REPS = 50
    }
}
