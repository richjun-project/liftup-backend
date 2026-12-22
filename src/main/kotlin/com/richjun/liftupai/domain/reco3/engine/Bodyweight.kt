package com.richjun.liftupai.domain.reco3.engine

import kotlin.math.max
import kotlin.math.min

/** 무게 없는 종목의 다음 처방. swap 이 있으면 단계 표의 더 쉬운/어려운 동작을 권한다. */
internal data class BwStep(
    val code: ReasonCode,
    val target: Int,
    val tempo: Boolean = false,
    val swap: SwapDirection? = null,
    val variant: String,
    val prevReps: Int? = null,
    val weeks: Int? = null,
)

/**
 * 맨몸 운동(DESIGN 4.8). 무게 대신 횟수 → 템포(내려갈 때 3초) → 다음 단계 동작 순으로 올린다.
 * 유지 동작(플랭크 등)은 20 → 60초, 5초씩.
 */
internal object Bodyweight {
    const val HOLD_LO = 20
    const val HOLD_HI = 60
    const val HOLD_STEP = 5
    const val BREAK_DAYS = 28L

    /** 횟수 범위. 기본 8 → 15회, 코어는 10 → 20회, 전신 컨디셔닝(버피·점프)은 15 → 30회. */
    fun range(role: Role): Pair<Int, Int> = when (role) {
        Role.CORE -> 10 to 20
        Role.CARDIO -> 15 to 30
        else -> 8 to 15
    }

    /**
     * 시작 단계(DESIGN 4.8-4). 온보딩 맨몸 횟수: 0~2회 → 2단계, 3~9회 → 3단계, 10~24회 → 4단계, 25회 이상 → 5단계.
     * 없으면 초보 3단계, 그 외 4단계. 단계 수가 적은 계열(엉덩이·코어·철봉 없는 당기기)은 그만큼 낮춰 맞춘다.
     */
    fun startRank(profile: ProfileSnapshot, ladder: BwLadder, maxRank: Int): Int {
        val count = when (ladder) {
            BwLadder.PUSH -> profile.pushupMax
            BwLadder.SQUAT, BwLadder.HIP -> profile.squatMax
            else -> null
        }
        val rank = when {
            count == null -> if (profile.level == Level.BEGINNER) 3 else 4
            count <= 2 -> 2
            count <= 9 -> 3
            count <= 24 -> 4
            else -> 5
        }
        val offset = when (ladder) {
            BwLadder.HIP -> -2
            BwLadder.CORE, BwLadder.PULL_NOBAR -> -1
            else -> 0
        }
        return (rank + offset).coerceIn(1, max(1, maxRank))
    }

    /** 횟수로 하는 맨몸 동작. */
    fun reps(last: SessionEv?, lo: Int, hi: Int, gapDays: Long?, hasEasier: Boolean, hasHarder: Boolean): BwStep {
        if (last == null) return BwStep(ReasonCode.COLD_START, lo, variant = "bw")
        val r = last.reps
        val target = last.rx?.targetReps ?: r.coerceIn(lo, hi)
        val tempo = last.rx?.tempo == true
        val effort = last.effort ?: last.firstSetEffort
        if (gapDays != null && gapDays > BREAK_DAYS) {
            return BwStep(ReasonCode.RETURN_AFTER_BREAK, (min(r, target) - 2).coerceIn(lo, hi), variant = "bw", weeks = Break.weeks(gapDays))
        }
        // 범위 시작의 2회 아래도 못 채움 → 템포를 풀거나 이전 단계로
        // 무게를 얹고 한 적은 횟수는 동작이 어려운 것이 아니다 — 더 쉬운 동작을 권하지 않는다.
        if (r < lo - 2 && last.addedKg > 0) return BwStep(ReasonCode.RETRY, max(3, r), tempo, variant = "bw", prevReps = r)
        if (r < lo - 2) {
            return when {
                tempo -> BwStep(ReasonCode.TOO_HEAVY_DOWN, lo, variant = "bw_tempo_off", prevReps = r)
                hasEasier -> BwStep(ReasonCode.TOO_HEAVY_DOWN, lo, swap = SwapDirection.EASIER, variant = "bw_down", prevReps = r)
                else -> BwStep(ReasonCode.RETRY, max(3, r), variant = "bw", prevReps = r)
            }
        }
        if (effort == Effort.HARD) {
            // 힘들었고 목표도 못 채웠으면 같은 목표(10회 목표에 6회 → 다시 10회)가 아니라 한 만큼에서 다시 도전한다. 범위 시작보다 낮추지는 않는다.
            if (r < target) return BwStep(ReasonCode.RETRY, max(r, min(lo, target)).coerceIn(min(lo, r), hi), tempo, variant = "bw", prevReps = r)
            return BwStep(ReasonCode.HARD_HOLD, target.coerceIn(min(lo, r), hi), tempo, variant = "bw", prevReps = r)
        }
        if (r >= hi) {
            return when {
                !tempo -> BwStep(ReasonCode.PROGRESS_LOAD, lo, tempo = true, variant = "bw_tempo", prevReps = r)
                hasHarder -> BwStep(ReasonCode.PROGRESS_LOAD, lo, swap = SwapDirection.HARDER, variant = "bw_up", prevReps = r)
                else -> BwStep(ReasonCode.PROGRESS_REPS, hi, tempo = true, variant = "bw_top", prevReps = r)
            }
        }
        if (effort == Effort.EASY && r >= target) return BwStep(ReasonCode.EASY_UP, min(hi, r + 3), tempo, variant = "bw", prevReps = r)
        if (r >= target) return BwStep(ReasonCode.PROGRESS_REPS, (r + 1).coerceIn(lo, hi), tempo, variant = "bw", prevReps = r)
        return BwStep(ReasonCode.RETRY, max(lo, r), tempo, variant = "bw", prevReps = r)
    }

    /** 버티는 동작(초). */
    fun hold(last: SessionEv?, gapDays: Long?, hasEasier: Boolean, hasHarder: Boolean): BwStep {
        if (last == null) return BwStep(ReasonCode.COLD_START, HOLD_LO, variant = "hold")
        val r = last.reps
        fun floor5(x: Int) = x / HOLD_STEP * HOLD_STEP
        val target = (last.rx?.targetSeconds ?: last.rx?.targetReps ?: floor5(r)).coerceIn(HOLD_LO, HOLD_HI)
        val effort = last.effort ?: last.firstSetEffort
        if (gapDays != null && gapDays > BREAK_DAYS) {
            return BwStep(ReasonCode.RETURN_AFTER_BREAK, (floor5(min(r, target)) - 10).coerceIn(HOLD_LO, HOLD_HI), variant = "hold", weeks = Break.weeks(gapDays))
        }
        if (r < HOLD_LO - HOLD_STEP) {
            return if (hasEasier) BwStep(ReasonCode.TOO_HEAVY_DOWN, HOLD_LO, swap = SwapDirection.EASIER, variant = "bw_down", prevReps = r)
            else BwStep(ReasonCode.RETRY, max(10, floor5(r)), variant = "hold", prevReps = r)
        }
        // 첫 세트부터 한 단계(5초) 넘게 모자랐다면 실제로 버틴 시간부터 다시 시작한다.
        // 한 단계 안의 차이나 뒤 세트의 피로만으로는 목표를 바꾸지 않는다.
        if (effort == Effort.HARD && last.firstReps >= target - HOLD_STEP) {
            return BwStep(ReasonCode.HARD_HOLD, target, variant = "hold", prevReps = r)
        }
        if (r >= HOLD_HI && target >= HOLD_HI) {
            return if (hasHarder) BwStep(ReasonCode.PROGRESS_LOAD, HOLD_LO, swap = SwapDirection.HARDER, variant = "hold_up", prevReps = r)
            else BwStep(ReasonCode.PROGRESS_REPS, HOLD_HI, variant = "hold_top", prevReps = r)
        }
        if (effort == Effort.EASY && r >= target) return BwStep(ReasonCode.EASY_UP, min(HOLD_HI, floor5(r) + 2 * HOLD_STEP), variant = "hold", prevReps = r)
        if (r >= target) return BwStep(ReasonCode.PROGRESS_REPS, min(HOLD_HI, floor5(r) + HOLD_STEP), variant = "hold", prevReps = r)
        return BwStep(ReasonCode.RETRY, floor5(r).coerceIn(HOLD_LO, HOLD_HI), variant = "hold", prevReps = r)
    }
}
