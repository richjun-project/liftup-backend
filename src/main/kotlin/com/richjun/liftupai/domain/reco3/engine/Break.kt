package com.richjun.liftupai.domain.reco3.engine

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 쉬고 돌아왔을 때(DESIGN 4.4). 같은 계열을 마지막으로 한 날부터 달력 일수로 센다.
 * 줄인 무게는 임시다 — 원래 무게를 처방에 같이 적어 두고(baseLoadKg), 무리 없이 마치면 RETURN_UP 으로 돌아간다.
 */
object Break {
    /** 224일 이상 공백의 감량 비율. 이 이상 쉰 초보는 표 기본값 아래로 내리지 않는다(DESIGN 4.4). */
    const val LONGEST_PCT = 0.25
    /**
     * 쉰 날 수 → 감량 비율. 13일 이하 0, 14~27 −5%, 28~55 −10%, 56~111 −15%, 112~223 −20%, 224~364 −25%,
     * 365~729 −30%, 730일 이상 −35%. 기록을 3년(1095일)까지 읽게 되면서(16장 #17) 2~3년 쉰 사람에게도 −25%가 나가던 것을 나눴다.
     */
    fun pct(days: Long?): Double = when {
        days == null || days <= 13 -> 0.0
        days <= 27 -> 0.05
        days <= 55 -> 0.10
        days <= 111 -> 0.15
        days <= 223 -> 0.20
        days <= 364 -> LONGEST_PCT
        days <= 729 -> 0.30
        else -> 0.35
    }

    /** 28일 이상 쉬었으면 첫 세션은 세트 −1(최소 2). */
    fun sets(sets: Int, days: Long?): Int = if (days != null && days >= 28) max(2, sets - 1) else sets

    /** 56일 이상 쉬었으면 첫 세트 확인을 켠다. */
    fun askFirstSet(days: Long?): Boolean = days != null && days >= 56

    /** 이유 문장의 "N주 만". */
    fun weeks(days: Long): Int = max(1, (days / 7.0).roundToInt())
}
