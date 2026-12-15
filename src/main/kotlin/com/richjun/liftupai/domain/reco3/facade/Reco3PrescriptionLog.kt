package com.richjun.liftupai.domain.reco3.facade

import com.fasterxml.jackson.databind.ObjectMapper
import com.richjun.liftupai.domain.reco3.engine.ExerciseRx
import com.richjun.liftupai.domain.reco3.engine.RECO3_ENGINE_VERSION
import com.richjun.liftupai.global.time.AppTime
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import kotlin.math.abs

/**
 * 처방 기록(reco_prescriptions). 자기 트랜잭션(REQUIRES_NEW)으로 바로 커밋한다 — 부른 쪽의 트랜잭션과 묶이지 않는다.
 * 같은 사용자·종목·날짜(사용자 시간대)·shadow 여부에 값이 모두 같은 줄이 있으면 새로 쓰지 않고 그 id 를 돌려준다
 * (화면을 다시 열 때마다 줄이 쌓이지 않게). 값이 하나라도 다르면 새 줄 — 저장 때는 세션 시작 무렵의 줄을 고른다.
 */
@Component
class Reco3PrescriptionLog(
    private val repository: RecoPrescriptionRepository,
) {
    private val mapper = ObjectMapper()

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun record(userId: Long, planId: Long?, dayNumber: Int?, today: LocalDate, list: List<ExerciseRx>, shadow: Boolean): Map<Long, Long> {
        if (list.isEmpty()) return emptyMap()
        val existing = repository.findByUserIdAndIssuedDateAndShadow(userId, today, shadow).groupBy { it.exerciseId }
        val now = AppTime.utcNow()
        val out = LinkedHashMap<Long, Long>()
        for (rx in list) {
            // 이미 다른 세션에 붙은 처방은 다시 쓰지 않는다 — 같은 날 두 번째 운동이 오전 처방을 가져가던 것(리뷰 12-15).
            val same = existing[rx.exerciseId].orEmpty().filter { it.sessionId == null && sameValue(it, rx, planId, dayNumber) }.maxByOrNull { it.id }
            if (same != null) {
                out[rx.exerciseId] = same.id
                continue
            }
            val saved = repository.save(
                RecoPrescription(
                    userId = userId, exerciseId = rx.exerciseId, issuedAt = now, issuedDate = today,
                    planId = planId, planDayNumber = dayNumber, engineVersion = RECO3_ENGINE_VERSION,
                    loadKg = rx.loadKg, loadUnit = rx.loadUnit.name, targetReps = rx.targetReps, repLo = rx.repLo, repHi = rx.repHi,
                    targetSeconds = rx.targetSeconds, sets = rx.sets, restSeconds = rx.restSeconds, rirTarget = rx.rirTarget,
                    reasonCode = rx.reason.code.name, reasonParams = params(rx), baseLoadKg = rx.baseLoadKg, estE1rm = rx.estE1rm,
                    confidence = rx.confidence, adjustEasyKg = rx.adjust?.easyKg, adjustHardKg = rx.adjust?.hardKg,
                    askFirstSet = rx.askFirstSet, tempo = rx.tempo, catchUp = rx.catchUp, shadow = shadow,
                )
            )
            out[rx.exerciseId] = saved.id
        }
        return out
    }

    private fun params(rx: ExerciseRx): String? =
        rx.reason.params.takeIf { it.isNotEmpty() }?.let { mapper.writeValueAsString(it) }

    companion object {
        private fun eq(a: Double?, b: Double?): Boolean = if (a == null || b == null) a == b else abs(a - b) < 0.0005

        /** 처방 값이 같은가(재사용 판정). 이유 문장 변수(params)는 날짜·언어로 달라질 수 있어 보지 않는다. */
        fun sameValue(p: RecoPrescription, rx: ExerciseRx, planId: Long?, dayNumber: Int?): Boolean =
            p.engineVersion == RECO3_ENGINE_VERSION &&
                p.planId == planId && p.planDayNumber == dayNumber &&
                eq(p.loadKg, rx.loadKg) && p.loadUnit == rx.loadUnit.name &&
                p.targetReps == rx.targetReps && p.repLo == rx.repLo && p.repHi == rx.repHi &&
                p.targetSeconds == rx.targetSeconds && p.sets == rx.sets && p.restSeconds == rx.restSeconds &&
                p.reasonCode == rx.reason.code.name && eq(p.baseLoadKg, rx.baseLoadKg) &&
                eq(p.adjustEasyKg, rx.adjust?.easyKg) && eq(p.adjustHardKg, rx.adjust?.hardKg) &&
                p.askFirstSet == rx.askFirstSet && p.tempo == rx.tempo && p.catchUp == rx.catchUp
    }
}
