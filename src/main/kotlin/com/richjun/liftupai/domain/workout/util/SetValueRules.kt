package com.richjun.liftupai.domain.workout.util

import com.richjun.liftupai.global.exception.InvalidSetValueException

/** 저장하는 세트 값의 규칙(12-23). 말이 안 되는 값은 잘라 넣지 않고 거절하고, 의심스러운 값은 적은 대로 남기되 개인 기록으로 삼지 않는다. */
object SetValueRules {
    const val MAX_WEIGHT_KG = 500.0
    /** 시간 종목의 초가 reps 자리에 온다 */
    const val MAX_REPS = 7200

    private const val SUSPICIOUS_KG = 400.0
    private const val SUSPICIOUS_FACTOR = 3.0
    /** 이 무게까지는 몇 배든 의심하지 않는다(가벼운 첫 기록 뒤의 정상적인 증가) */
    private const val SUSPICIOUS_FLOOR_KG = 60.0

    fun check(weight: Double, reps: Int) {
        if (!(weight >= 0.0 && weight <= MAX_WEIGHT_KG) || reps !in 0..MAX_REPS) throw InvalidSetValueException()
    }

    /** 400kg 을 넘거나, 그 종목 최고 기록의 3배(최소 60kg)를 넘는 무게 */
    fun suspicious(weight: Double, previousBest: Double?): Boolean =
        weight > SUSPICIOUS_KG || (previousBest != null && previousBest > 0 && weight > maxOf(previousBest * SUSPICIOUS_FACTOR, SUSPICIOUS_FLOOR_KG))
}
