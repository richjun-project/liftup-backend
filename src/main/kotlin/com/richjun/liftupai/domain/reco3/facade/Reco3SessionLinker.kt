package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.workout.repository.ExerciseSetRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutExerciseRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutSessionRepository
import com.richjun.liftupai.global.time.AppTime
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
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
) {
    private val log = LoggerFactory.getLogger(Reco3SessionLinker::class.java)

    fun afterSave(userId: Long, sessionId: Long) {
        try {
            if (!switch.isV3(userId)) return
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
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun link(userId: Long, sessionId: Long): Reco3LinkResult {
        val session = sessionRepository.findById(sessionId).orElse(null) ?: return Reco3LinkResult(0, 0, 0)
        if (session.user.id != userId) return Reco3LinkResult(0, 0, 0)
        val wes = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sessionId)
        if (wes.isEmpty()) return Reco3LinkResult(0, 0, 0)

        val start = session.startTime
        val now = AppTime.utcNow()
        val to = listOfNotNull(now, session.endTime).max()
        val exerciseIds = wes.map { it.exercise.id }.toSet()
        val candidates = prescriptionRepository.findLinkCandidates(userId, exerciseIds, start.minusHours(LOOKBACK_HOURS), to)
            .groupBy { it.exerciseId }
        val already = wes.mapNotNull { it.prescriptionId }.toSet()
        val linkedRows = if (already.isEmpty()) emptyMap()
            else prescriptionRepository.findIssuedByIds(already).filter { it.userId == userId }.associateBy { it.id }

        var linked = 0
        val rxByWe = HashMap<Long, RecoPrescription>()
        for (we in wes) {
            var rx = we.prescriptionId?.let { linkedRows[it] }
            if (rx == null) {
                // 다른 세션이 이미 가져간 처방은 후보가 아니다(같은 날 두 번째 운동에 오전 처방·Day 가 붙던 것). 처방이 없으면 처방 없는 기록으로 둔다.
                val list = candidates[we.exercise.id].orEmpty().filter { it.sessionId == null || it.sessionId == sessionId }
                rx = list.lastOrNull { !it.issuedAt.isAfter(start.plusMinutes(START_SLACK_MINUTES)) } ?: list.firstOrNull()
                if (rx != null) {
                    we.prescriptionId = rx.id
                    if (rx.sessionId == null) rx.sessionId = sessionId
                    linked++
                }
            }
            if (rx != null) rxByWe[we.id] = rx
        }

        var filled = 0
        if (rxByWe.isNotEmpty()) {
            for (set in exerciseSetRepository.findByWorkoutExerciseIdIn(rxByWe.keys.toList())) {
                val rx = rxByWe[set.workoutExercise.id] ?: continue
                set.prescribedWeight = rx.loadKg
                set.prescribedReps = rx.targetReps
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

        var applied = 0
        val pending = feedbackRepository.findByUserIdAndAppliedFalseAndCreatedAtGreaterThanEqualOrderByCreatedAtAsc(userId, start.minusHours(1))
        for (fb in pending) {
            if (fb.sessionId != null && fb.sessionId != sessionId) continue
            val target = wes.lastOrNull { it.exercise.id == fb.exerciseId } ?: continue
            store.apply(target, fb)
            fb.applied = true
            fb.sessionId = sessionId
            applied++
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
