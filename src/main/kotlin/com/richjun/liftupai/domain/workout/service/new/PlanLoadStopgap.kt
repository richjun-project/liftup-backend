package com.richjun.liftupai.domain.workout.service.new

import java.time.LocalDateTime

/**
 * 2026-12-05 임시 수정 — 새 추천 엔진(docs/reco-v3)이 나올 때까지 플랜 무게가 엉뚱하게 깎이지 않게 하는 규칙 모음.
 *
 * 1. 완료 횟수로 센 '주차' 디로드를 끈다. 주차 = 플랜 Day 완료 합 ÷ 일수 + 1 이라 달력과 무관했고,
 *    세션을 '완료'로 안 끝내면 완료 수가 안 늘어 디로드 주(무게 ×0.55)에 갇혔다(대표 계정: 6주 쉬고 온 날 무게 반토막).
 * 2. 중단(ABANDONED)된 세션의 완료 세트도 무게 근거로 쓴다 — 단 [ABANDONED_COUNTED_SINCE] 이후 세션만.
 *    그 전 중단 세션에는 디로드로 깎인 무게를 그대로 누른 기록이 섞여 있어(대표 계정 11-28·12-03) 기준으로 삼으면 반토막 무게에 고정된다.
 * 3. 쉬었다 돌아오면 달력 기준으로 조금만 낮춘다(근력은 3~4주 쉬어도 대부분 유지된다).
 */
object PlanLoadStopgap {
    /** 완료 횟수 기반 디로드는 쓰지 않는다. 피로 신호 기반 디로드는 새 엔진에서. */
    fun isDeloadWeek(deloadEveryNWeeks: Int, weekNumber: Int): Boolean = false

    /** 이 시각(UTC) 이후 시작한 중단 세션만 무게 근거로 센다. */
    val ABANDONED_COUNTED_SINCE: LocalDateTime = LocalDateTime.of(2026, 12, 5, 0, 0)

    /** 마지막으로 이 운동을 한 뒤 지난 날수 → 무게 배수. 2주 미만 그대로, 2~4주 −5%, 4~8주 −10%, 8주 이상 −15%. */
    fun returnMultiplier(daysSinceLast: Long): Double = when {
        daysSinceLast < 14 -> 1.0
        daysSinceLast < 28 -> 0.95
        daysSinceLast < 56 -> 0.90
        else -> 0.85
    }
}
