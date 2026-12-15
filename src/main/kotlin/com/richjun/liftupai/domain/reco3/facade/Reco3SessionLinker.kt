package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.reco3.engine.Evidence
import com.richjun.liftupai.domain.reco3.engine.LoadUnit
import com.richjun.liftupai.domain.workout.repository.ExerciseSetRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutExerciseRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutSessionRepository
import com.richjun.liftupai.global.time.AppTime
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import kotlin.math.abs

/**
 * 세션 저장(/update, /complete, /sets/update) 뒤에 처방을 연결한다. 앱은 저장 때 prescription_id 를 보내지 않는다.
 * - v3 사용자만. 저장 트랜잭션이 커밋된 뒤 따로(REQUIRES_NEW) 돈다 — 실패해도 저장은 그대로(WARN), 다음 저장 때 다시 연결한다.
 * - 규칙은 [Reco3LinkWriter.link].
 */
@Component
class Reco3SessionLinker(
    private val switch: Reco3Switch,
    private val writer: Reco3LinkWriter,
    private val store: Reco3Store,
) {
    private val log = LoggerFactory.getLogger(Reco3SessionLinker::class.java)

    fun enabled(userId: Long) = switch.isV3(userId)

    /** 앱은 시간 종목에서만 reps에 분이 아닌 초(target_seconds)를 저장한다. */
    fun secondsLimit(exerciseId: Long): Int? =
        if (store.loadUnitOf(exerciseId) == LoadUnit.TIME) Evidence.MAX_SECONDS else null

    fun afterSave(userId: Long, sessionId: Long) {
        try {
            if (!enabled(userId)) return
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                    override fun afterCommit() = run(userId, sessionId)
                })
            } else {
                run(userId, sessionId)
            }
        } catch (e: Exception) {
            log.warn("[RECO3] link schedule failed user={} session={}: {}", userId, sessionId, e.toString())
        }
    }

    private fun run(userId: Long, sessionId: Long) {
        try {
            writer.link(userId, sessionId)
        } catch (e: Exception) {
            log.warn("[RECO3] link failed user={} session={}: {}", userId, sessionId, e.toString())
        }
    }
}

/** 연결 결과(테스트·로그용) */
class Reco3LinkResult(val linkedExercises: Int, val filledSets: Int, val appliedFeedback: Int)

@Component
class Reco3LinkWriter(
    private val sessionRepository: WorkoutSessionRepository,
    private val workoutExerciseRepository: WorkoutExerciseRepository,
    private val exerciseSetRepository: ExerciseSetRepository,
    private val prescriptionRepository: RecoPrescriptionRepository,
    private val feedbackRepository: RecoFeedbackRepository,
    private val store: Reco3Store,
) {
    /**
     * 연결 규칙(DESIGN 6.2·7):
     * 1. 종목마다 아직 연결이 없으면, 그 사용자·종목의 실제 처방(shadow 제외) 중 [세션 시작 − 16시간, 지금] 안에서
     *    세션 시작(+5분) 이전에 나온 가장 최근 것을, 없으면 시작 뒤 처음 나온 것(운동 중 교체·추가)을 고른다.
     *    이미 연결돼 있으면 바꾸지 않는다(운동 뒤 다시 연 화면의 다음 처방으로 덮이지 않게).
     * 2. 연결된 처방으로 세트마다 prescribed_weight / prescribed_reps 를 채우고, 완료 세트는 edited = 완료 무게 ≠ 처방 무게.
     * 3. 세션의 plan_id / plan_day_number 가 비어 있으면 연결된 처방(보충 종목 제외)의 Day 로 채운다(다수결).
     * 4. 아직 못 붙인 피드백(세션 없음 또는 이 세션, 시작 1시간 전 이후)을 이 세션의 종목 행에 적는다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    fun link(userId: Long, sessionId: Long): Reco3LinkResult {
        val session = sessionRepository.findByIdForUpdate(sessionId).orElse(null) ?: return Reco3LinkResult(0, 0, 0)
        if (session.user.id != userId) return Reco3LinkResult(0, 0, 0)
        val wes = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sessionId)
        if (wes.isEmpty()) return Reco3LinkResult(0, 0, 0)

        val start = session.startTime
        val now = AppTime.utcNow()
        val to = listOfNotNull(now, session.endTime).max()
        val exerciseIds = wes.map { it.exercise.id }.toSet()
        val candidates = prescriptionRepository.findLinkCandidates(userId, exerciseIds, start.minusHours(LOOKBACK_HOURS), to)
            .groupBy { it.exerciseId }

        // 교체 후 종목 행이 생기기 전 도착한 피드백도 명시된 처방이 시간 추정보다 우선한다.
        var applied = 0
        // 대기 중 여러 번 답했으면 단계별로 마지막 답을 쓴다. 이미 직접 반영한 답이 더 새롭다.
        val pending = feedbackRepository.findByUserIdAndAppliedFalseAndCreatedAtGreaterThanEqualOrderByCreatedAtDescIdDesc(userId, start.minusHours(1))
        for (fb in pending) {
            if (fb.sessionId != null && fb.sessionId != sessionId) continue
            val target = wes.lastOrNull { it.exercise.id == fb.exerciseId } ?: continue
            val rx = fb.prescriptionId?.let { prescriptionRepository.findForFeedback(it, userId, fb.exerciseId) }
            if (rx?.sessionId != null && rx.sessionId != sessionId) continue
            store.apply(target, fb, rx, pending = true)
            fb.applied = true
            fb.sessionId = sessionId
            applied++
        }
        val already = wes.mapNotNull { it.prescriptionId }.toSet()
        val linkedRows = if (already.isEmpty()) emptyMap()
            else prescriptionRepository.findIssuedByIds(already).filter { it.userId == userId }.associateBy { it.id }

        var linked = 0
        val rxByWe = HashMap<Long, RecoPrescription>()
        for (we in wes) {
            var rx = we.prescriptionId?.let { linkedRows[it] }
                ?.takeIf { it.exerciseId == we.exercise.id && (it.sessionId == null || it.sessionId == sessionId) }
            if (rx == null) {
                // 이미 다른 세션에 붙은 처방뿐 아니라 그보다 오래된 미사용 미리보기도 다시 꺼내지 않는다.
                val list = candidates[we.exercise.id].orEmpty()
                val before = list.lastOrNull { !it.issuedAt.isAfter(start.plusMinutes(START_SLACK_MINUTES)) }
                rx = before?.takeIf { it.sessionId == null || it.sessionId == sessionId }
                    ?: list.firstOrNull { it.issuedAt.isAfter(start.plusMinutes(START_SLACK_MINUTES)) && (it.sessionId == null || it.sessionId == sessionId) }
                we.prescriptionId = rx?.id
                if (rx != null) {
                    linked++
                }
            }
            if (rx != null) {
                rx.sessionId = sessionId
                rxByWe[we.id] = rx
            }
        }

        var filled = 0
        if (rxByWe.isNotEmpty()) {
            for (set in exerciseSetRepository.findByWorkoutExerciseIdIn(rxByWe.keys.toList())) {
                val rx = rxByWe[set.workoutExercise.id] ?: continue
                set.prescribedWeight = rx.loadKg
                set.prescribedReps = rx.targetSeconds ?: rx.targetReps
                set.edited = if (set.completed) abs(set.weight - (rx.loadKg ?: 0.0)) > EDIT_EPSILON else null
                filled++
            }
        }

        if (session.planId == null || session.planDayNumber == null) {
            val dayRows = rxByWe.values.filter { !it.catchUp && it.planDayNumber != null && it.planId != null }
            dayRows.groupingBy { it.planId!! to it.planDayNumber!! }.eachCount().maxByOrNull { it.value }?.key?.let { (planId, day) ->
                if (session.planId == null) session.planId = planId
                if (session.planDayNumber == null) session.planDayNumber = day
            }
        }

        return Reco3LinkResult(linked, filled, applied)
    }

    companion object {
        /** 아침에 화면을 열고 저녁에 운동해도 연결되게 */
        const val LOOKBACK_HOURS = 16L
        /** 세션을 만든 직후에 받은 처방도 '시작 전'으로 본다 */
        const val START_SLACK_MINUTES = 5L
        const val EDIT_EPSILON = 0.005
    }
}
