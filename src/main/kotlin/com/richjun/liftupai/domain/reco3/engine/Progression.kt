package com.richjun.liftupai.domain.reco3.engine

import java.time.LocalDate
import kotlin.math.max
import kotlin.math.min

/** [A] 표가 고른 다음 처방(무게는 실제로 드는 무게 기준). */
internal data class Step(
    val code: ReasonCode,
    val load: Double,
    val target: Int,
    /** 지난 세션의 무게·횟수·범위 끝(이유 문장용). */
    val prevLoad: Double,
    val prevReps: Int,
    val hi: Int,
    /** 아직 돌아가지 못한 원래 무게. */
    val baseLoad: Double? = null,
    val userSet: Boolean = false,
    val quietCheck: Boolean = false,
    val variant: String? = null,
)

/**
 * 지난번에서 한 걸음(이중 진행, DESIGN 4.2 [A]).
 * 목표를 채우면 1회 더, 범위 끝까지 채우면 한 칸 올리고 처음 횟수로.
 */
internal object Progression {
    const val MAX_TARGET = 30
    const val MIN_TARGET = 3
    const val LEGACY_WINDOW_DAYS = 120L

    /**
     * 기준이 되는 세션.
     * 처방·피드백이 있는 기록이면 가장 최근 세션. 처방 없는 옛 기록이면 깎인 무게(디로드)가 섞여 있으므로
     * 최근 3개 세션(120일 이내) 중 목표 횟수 하한 이상을 채운 가장 무거운 세션(2.4).
     */
    fun baseSession(sessions: List<SessionEv>, lo: Int, today: LocalDate): SessionEv? {
        val last = sessions.lastOrNull() ?: return null
        if (last.anchored) return last
        val tail = sessions.takeLastWhile { !it.anchored }.takeLast(3)
        val recent = tail.filter { daysBetween(it.date, today) <= LEGACY_WINDOW_DAYS }.ifEmpty { tail }
        val pool = recent.filter { it.reps >= lo }.ifEmpty { recent }
        return pool.maxWithOrNull(compareBy<SessionEv> { it.load }.thenBy { it.date }.thenBy { it.sessionId })
    }

    /** 엔진이 낮춘 무게를 무리 없이 마쳤으면 원래 무게가 기준이고, 아니면 실제로 한 무게가 기준이다. */
    fun effectiveBase(s: SessionEv): Double {
        val rx = s.rx
        return if (s.reduced && rx != null && s.effort != Effort.HARD && s.reps >= rx.targetReps) s.rxBase!! else s.load
    }

    /**
     * @param all 이 종목의 받아들인 기록 전부(날짜순)
     * @param gentle 초보의 스쿼트·데드리프트 첫 4회 — 두 칸씩 올리지 않는다
     */
    fun step(base: SessionEv, all: List<SessionEv>, lo: Int, ladder: Ladder, gentle: Boolean): Step {
        val load = base.load
        val r = base.reps
        val next = ladder.up(load)
        val hi = Load.repHi(lo, load, next)
        val rx = base.rx
        // 처방이 없으면(옛 기록·교체 종목·직접 입력) 실제로 한 횟수를 목표로 본다.
        val target = rx?.targetReps ?: r.coerceIn(lo, hi)
        fun out(code: ReasonCode, newLoad: Double, newTarget: Int, baseLoad: Double? = null, quiet: Boolean = false, variant: String? = null): Step {
            val shown = if (base.loadEdited && code in HOLD_CODES) ReasonCode.USER_SET else code
            return Step(shown, newLoad, newTarget, load, r, hi, baseLoad?.takeIf { it > newLoad + 0.005 }, base.loadEdited, quiet, variant)
        }
        if (base.workingWeight) {
            // 알려 준 그대로 처방한다. 1~2회짜리(최대 무게)는 그 무게로 여러 번 들 수 없으니 범위 시작 횟수의 무게로 바꾼다.
            if (r >= MIN_TARGET) return Step(ReasonCode.USER_SET, load, min(r, hi), load, r, hi, userSet = true, variant = "working")
            val w = ladder.snap(Evidence.e1rmOf(load, r, 0.0) / (1 + (lo + Rules.RIR_DEFAULT) / 30.0))?.takeIf { it <= load } ?: ladder.min ?: load
            return Step(ReasonCode.USER_SET, w, lo, load, r, Load.repHi(lo, w, ladder.up(w)), userSet = true, variant = "working_max")
        }

        // 첫 세트 답은 앱이 이미 무게를 바꿔 반영했으면 다시 쓰지 않는다.
        val effort = base.effort ?: base.firstSetEffort?.takeIf { !base.loadEdited }
        val real = all.filter { !it.workingWeight }
        val calibrating = real.size <= 2
        val reducedBase = base.rxBase?.takeIf { base.reduced }

        // 너무 무거움: 범위 시작보다 2회 넘게 모자람, 또는 힘들었는데 목표도 못 채움
        // (지난 목표가 범위 시작보다 낮았으면 — 직접 알려 준 횟수 등 — 그 목표를 기준으로 본다.)
        if (r < min(lo, target) - 1 || (effort == Effort.HARD && r < target)) {
            val lower = ladder.lowerBy(load, 0.10)
            return if (lower != null) out(ReasonCode.TOO_HEAVY_DOWN, lower, lo) else out(ReasonCode.TOO_HEAVY_DOWN, load, lo, variant = "no_lower")
        }
        // 정체: 같은 무게에서 3회 연속 횟수가 안 늘고 그중 2회 이상 힘듦/모자람
        if (stalled(real, base)) {
            ladder.lowerBy(load, 0.10)?.let { return out(ReasonCode.STALL_RESET, it, lo + 1) }
        }
        // 쉬웠음: 피드백 "쉬웠어요", 또는 모든 세트가 범위 끝 + 2회 이상
        val easyByReps = r >= hi + 2
        if ((effort == Effort.EASY && r >= target) || easyByReps) {
            var up = next
            if (up != null) {
                if (reducedBase != null) {
                    // 낮춰 둔 무게였으면 원래 무게까지만(두 칸 이내) 돌아간다. 원래 무게를 넘기지 않는다.
                    up = max(up!!, min(snapBase(ladder, reducedBase), ladder.up(load, 2) ?: up!!))
                } else if (calibrating && !gentle) {
                    ladder.up(load, 2)?.takeIf { it <= load * 1.2 + EPS }?.let { up = it }
                }
                return out(ReasonCode.EASY_UP, up!!, lo, reducedBase, variant = if (effort == Effort.EASY) null else "by_reps")
            }
            return out(ReasonCode.PROGRESS_REPS, load, min(MAX_TARGET, r + 1), variant = "top")
        }
        // 엔진이 낮춘 무게를 조용히 마침 → 원래 무게와 (지금 + 2칸) 중 작은 쪽으로
        if (reducedBase != null && r >= target &&
            (effort == null || (effort == Effort.OK && rx?.reasonCode == ReasonCode.RETURN_AFTER_BREAK))
        ) {
            val cap = ladder.up(load, 2) ?: next ?: load
            val back = min(snapBase(ladder, reducedBase), cap)
            return out(ReasonCode.RETURN_UP, back, lo, reducedBase, variant = if (back < reducedBase - 0.005) "partial" else null)
        }
        if (effort == Effort.HARD) return out(ReasonCode.HARD_HOLD, load, target.coerceIn(lo, max(lo, hi)), reducedBase)
        // 범위 끝 달성 → 한 칸 위, 처음 횟수로
        if (r >= hi) {
            if (next != null && !quietBlocked(real)) return out(ReasonCode.PROGRESS_LOAD, next, lo)
            // 맨 위 칸이거나, 피드백 없이 두 번 연속 올린 뒤라 확인 전까지는 횟수만 올린다.
            return out(ReasonCode.PROGRESS_REPS, load, min(MAX_TARGET, r + 1), quiet = next != null, variant = if (next != null) "quiet" else "top")
        }
        if (r >= target) return out(ReasonCode.PROGRESS_REPS, load, (r + 1).coerceIn(min(lo, r + 1), hi))
        return out(ReasonCode.RETRY, load, r.coerceIn(lo, hi), reducedBase)
    }

    private val HOLD_CODES = setOf(ReasonCode.PROGRESS_REPS, ReasonCode.RETRY, ReasonCode.HARD_HOLD)

    private fun snapBase(ladder: Ladder, base: Double): Double = if (ladder.contains(base)) base else ladder.snap(base) ?: base

    /** 같은 무게에서 3회 연속 횟수가 안 늘고, 그중 2회 이상 힘들었거나 목표에 모자랐다. 힘들다는 신호 없이는 깎지 않는다. */
    private fun stalled(real: List<SessionEv>, base: SessionEv): Boolean {
        val last3 = real.takeLast(3)
        if (last3.size < 3 || last3.last() !== base) return false
        if (last3.any { it.rx == null || !same(it.load, base.load) }) return false
        if (last3[1].reps > last3[0].reps || last3[2].reps > last3[1].reps) return false
        return last3.count { it.effort == Effort.HARD || it.reps < it.rx!!.targetReps } >= 2
    }

    /** 피드백도 수정도 없이 엔진이 두 번 연속 무게를 올렸는가(조용한 사용자 보호). */
    private fun quietBlocked(real: List<SessionEv>): Boolean {
        var raises = 0
        for (i in real.lastIndex downTo 1) {
            val cur = real[i]
            val rx = cur.rx ?: break
            if (cur.edited || cur.effort != null || cur.firstSetEffort != null) break
            if (cur.load > real[i - 1].load + 0.005 && (rx.reasonCode == ReasonCode.PROGRESS_LOAD || rx.reasonCode == ReasonCode.EASY_UP)) raises++
            if (raises >= 2) return true
        }
        return false
    }
}
