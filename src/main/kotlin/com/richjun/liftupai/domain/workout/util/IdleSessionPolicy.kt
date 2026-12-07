package com.richjun.liftupai.domain.workout.util

import java.time.LocalDateTime
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 끝내기를 안 누른 운동 세션을 서버가 완료로 닫는 규칙(DESIGN reco-v3 6.1-7 "끝내기를 잊어도 됩니다", 2026-12-07).
 *
 * 근거(운영 DB 12-07): 세트 7개 이상 실제 운동 최근 5번 중 3번(대표 11-28·12-03, 378 12-06 — 61분 13세트)이 '운동 완료'를 누르지 않아
 * IN_PROGRESS 로 남았다가 24시간 뒤 ABANDONED 로 닫혔다. 그러면 통계·연속 기록·근육 회복·AI 트레이너의 '지난 운동'·알림 판단에서
 * 그 운동이 통째로 빠진다(전부 COMPLETED 세션만 본다). 운동을 마치면 휴대폰을 내려놓는 게 자연스럽다(11-26 324 도 완료 화면에서 그대로 닫음).
 *
 * '한 것'의 기준은 추천 v3 의 Day 회전과 같다(engine/Rotation: 처방 세트의 절반 이상 또는 6세트 이상) — 몇 세트 눌러 보고 나간 세션은
 * 예전처럼 ABANDONED 로 둔다(첫 세션 규칙·첫 운동 알림이 '아직 첫 운동 전'으로 계속 돕게).
 * 사람이 할 수 없는 속도로 눌러 넘긴 세션(SessionQuality)도 닫지 않는다.
 */
object IdleSessionPolicy {
    /** 마지막 세트 완료 뒤 이만큼 활동이 없으면 닫는다(DESIGN 6.1-7) */
    const val IDLE_HOURS = 3L

    /** '한 것'으로 치는 완료 세트 수의 상한(engine/Rotation.DONE_SETS 와 같은 값) */
    const val DONE_SETS = 6

    const val CLOSE_AUTO_IDLE = "AUTO_IDLE"
    const val CLOSE_USER_FINISH = "USER_FINISH"

    /** 처방(계획) 세트 수가 [plannedSets] 일 때 '한 것'에 필요한 완료 세트 수 */
    fun doneThreshold(plannedSets: Int): Int = min(DONE_SETS, ceil(plannedSets / 2.0).toInt()).coerceAtLeast(1)

    /**
     * @param plannedSets 세션에 있는 세트 행 수(완료 + 미완료). 앱은 시작 때 계획 세트를 미완료 행으로 만든다
     * @param lastSetAt 마지막 완료 세트 시각(UTC). 없으면 닫지 않는다(24시간 정리에 맡김)
     */
    fun shouldComplete(start: LocalDateTime, lastSetAt: LocalDateTime?, now: LocalDateTime, completedSets: Int, plannedSets: Int): Boolean {
        if (lastSetAt == null || completedSets <= 0) return false
        if (lastSetAt.isAfter(now.minusHours(IDLE_HOURS))) return false
        if (completedSets < doneThreshold(max(plannedSets, completedSets))) return false
        return !SessionQuality.implausible(start, lastSetAt, completedSets)
    }
}
