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
    /** 아직 맞는 무게를 찾는 중(연달아 쉬웠다) — 첫 세트 확인을 계속 켠다. */
    val finding: Boolean = false,
    /** 이어진 "쉬웠다" 신호의 수(13장 6-1). */
    val signals: Int = 0,
)

/**
 * 지난번에서 한 걸음(이중 진행, DESIGN 4.2 [A]).
 * 목표를 채우면 1회 더, 범위 끝까지 채우면 한 칸 올리고 처음 횟수로.
 */
internal object Progression {
    const val MAX_TARGET = 30
    const val MIN_TARGET = 3
    const val LEGACY_WINDOW_DAYS = 120L

    /** 한 번에 낮추는 가장 큰 폭(쉰 뒤 감량의 최대치와 같다). */
    const val MAX_DROP = 0.25
    /** 다음 칸이 이 비율보다 무거우면 "쉬웠다"만으로는 올리지 않고 횟수를 먼저 늘린다. */
    const val COARSE_RATIO = 1.30
    const val COARSE_HOLD_MIN_REPS = 5
    /** "쉬웠다" 한 번: 이 비율 안에서 올린다(최소 한 칸). */
    const val EASY_RATIO = 1.10
    /** 연달아 쉬웠다(아직 무게를 찾는 중): 이 비율 안에서 올린다. */
    const val FINDING_RATIO = 1.35
    /** 초보의 스쿼트·데드리프트 첫 4회는 이 비율까지만. */
    const val GENTLE_RATIO = 1.15
    /** 못 든 무게가 기준의 이 배수를 넘으면 사이 값 탐색을 하지 않는다(첫 세트가 쉬웠던 경우 제외). */
    const val WILD_FAIL_RATIO = 1.5
    /** 표로 계산한 무게에 못 미치는 동안 "쉬웠다"가 이어지면 이 비율까지 올린다. */
    const val TOWARD_PRIOR_RATIO = 1.60
    /** 처방이 prior 의 이 비율보다 가벼우면 아직 찾는 중: "쉬웠다" 한 번으로 prior 쪽으로 간다(13장 7-1). */
    const val FAR_BELOW_PRIOR = 0.80
    /** 그때 한 번에 올리는 최대 비율. */
    const val FAR_BELOW_MAX_RATIO = 2.0
    /** 낮춘 무게가 쉬웠으면 이 비율 안에서 원래 무게로. */
    const val RETURN_EASY_RATIO = 1.25
    /** 미성년·60세 이상의 복합 종목은 이보다 적은 횟수로 처방하지 않는다(DESIGN 4.6). */
    const val COMPOUND_MIN_REPS = 8
    /** 피드백 없이 두 번 올린 뒤(조용형 보호)에도, 범위 끝보다 이만큼 더 하면 한 칸 올린다 — 조용한 사용자도 천천히 오른다(원칙 5). */
    const val QUIET_EXTRA_REPS = 4
    /** 최근에 못 채운 칸으로 다시 올리기 전에 범위 끝보다 이만큼 더 해 본다(5kg ↔ 10kg 핀을 오가던 것). */
    const val MISSED_EXTRA_REPS = 3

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
     * 한 번에 낮출 수 있는 가장 큰 폭 안에서, 계산값(want)에 맞는 아래 칸.
     * 계산값이 폭 밖이면 폭 안의 가장 가벼운 칸, 폭 안에 칸이 아예 없으면(5kg 핀에서 10kg → 5kg) null — 무게는 두고 횟수를 낮춘다.
     */
    fun lowerWithin(ladder: Ladder, load: Double, want: Double): Double? {
        val floor = load * (1 - MAX_DROP) - EPS
        val below = ladder.steps.filter { it < load - 0.005 && it >= floor }
        if (below.isEmpty()) return null
        return below.lastOrNull { it <= want * 1.03 + EPS } ?: below.first()
    }

    /** load 에서 비율 [ratio] 이내로 올릴 수 있는 가장 높은 칸. 그 안에 칸이 없으면 바로 위 칸. 맨 위면 null. */
    fun raiseWithin(ladder: Ladder, load: Double, ratio: Double): Double? =
        ladder.steps.lastOrNull { it > load + 0.005 && it <= load * ratio + EPS } ?: ladder.up(load)

    /** 초보 하체의 첫 네 번은 가장 작은 한 칸도 15%를 넘을 수 없다. 첫 세트와 다음 처방에 같이 적용한다. */
    fun capGentle(ladder: Ladder, load: Double, proposed: Double): Double? =
        if (proposed <= load * GENTLE_RATIO + EPS) proposed
        else ladder.steps.lastOrNull { it > load + 0.005 && it <= load * GENTLE_RATIO + EPS }

    /**
     * @param all 이 종목의 받아들인 기록 전부(날짜순)
     * @param gentle 초보의 스쿼트·데드리프트 첫 4회 — 크게 올리지 않는다
     * @param prior 표 기본값(자기 신고 수준 그대로)으로 계산한 무게. 연달아 쉬웠을 때 여기까지는 더 크게 올린다
     * @param minReps 이보다 적은 목표 횟수는 내지 않는다(미성년·60세 이상의 복합은 [COMPOUND_MIN_REPS], 그 밖은 [MIN_TARGET])
     */
    fun step(base: SessionEv, all: List<SessionEv>, lo: Int, ladder: Ladder, gentle: Boolean, prior: Double = 0.0, minReps: Int = MIN_TARGET): Step {
        val load = base.load
        val r = base.reps
        val r1 = base.firstReps
        val next = ladder.up(load)
        val hi = Load.repHi(lo, load, next)
        val rx = base.rx
        // 처방이 없으면(옛 기록·교체 종목·직접 입력) 실제로 한 횟수를 목표로 본다.
        val target = rx?.targetReps ?: r.coerceIn(lo, hi)
        fun out(code: ReasonCode, newLoad: Double, newTarget: Int, baseLoad: Double? = null, quiet: Boolean = false, variant: String? = null, finding: Boolean = false, signals: Int = 0): Step {
            val safe = if (gentle) capGentle(ladder, load, newLoad) else newLoad
            if (safe == null) return Step(ReasonCode.PROGRESS_REPS, load, min(MAX_TARGET, r + 1), load, r, hi, baseLoad, base.choseOwn)
            // 그 무게의 세트를 절반도 못 끝냈으면 올리지 않는다(1/3 세트만 하고 증량하던 것).
            if (base.underDone && safe > load + 0.005) {
                return Step(if (base.choseOwn) ReasonCode.USER_SET else ReasonCode.RETRY, load, r.coerceIn(minReps, hi), load, r, hi, null, base.choseOwn)
            }
            val shown = if (base.choseOwn && code in HOLD_CODES) ReasonCode.USER_SET else code
            return Step(shown, safe, newTarget, load, r, hi, baseLoad?.takeIf { it > safe + 0.005 }, base.choseOwn, quiet, variant, finding, signals)
        }
        if (base.workingWeight) {
            // 알려 준 그대로 처방한다. 1~2회짜리(최대 무게)는 그 무게로 여러 번 들 수 없으니 범위 시작 횟수의 무게로 바꾼다.
            // 미성년·60세 이상의 복합 종목은 8회 아래(30kg × 3회 등)도 같은 식으로 바꾼다(DESIGN 4.6).
            if (r >= max(MIN_TARGET, minReps)) return Step(ReasonCode.USER_SET, load, min(r, hi), load, r, hi, userSet = true, variant = "working")
            val w = workingFromMax(ladder, load, r, lo)
            return Step(ReasonCode.USER_SET, w, lo, load, r, Load.repHi(lo, w, ladder.up(w)), userSet = true, variant = "working_max")
        }

        // 모든 세트에서 목표보다 2회 넘게 더 했으면 "힘들었다"는 누름보다 횟수를 믿는다(잘못 누른 것).
        val effort = base.verdict?.takeIf { !(it == Effort.HARD && r >= target + 2) }
        val real = all.filter { !it.workingWeight }
        val reducedBase = base.rxBase?.takeIf { base.reduced }
        // 예전 프로필(근력 5회 등)에서 새 보호 대상이 되면 같은 무게로 목표만 8회로 올리지 않는다.
        if (target < minReps && r < minReps) {
            val w = workingFromMax(ladder, load, r, lo)
            return out(ReasonCode.TOO_HEAVY_DOWN, w, lo, variant = if (same(w, load)) "no_lower" else null)
        }
        val floorTarget = max(minReps, min(lo, target))
        val holdTarget = target.coerceIn(floorTarget, max(floorTarget, hi))

        // 같은 세션에서 된 무게와 안 된 무게가 둘 다 있다(첫 세트가 쉬워 올렸다가 못 채웠다): 맞는 무게는 그 사이다(13장 6-2).
        // 이때 종목 끝의 "힘들었다"는 올린 무게에 대한 말이다.
        val failed = base.failedAbove
        // 못 든 무게가 한참 위(1.5배)면 첫 세트가 쉬워 올린 경우에만 사이를 본다 — 40kg 를 하다 100kg 한 번 실패로 70kg 가 되던 것.
        if (failed != null && base.hitTarget && r1 >= target && base.firstSetEffort != Effort.HARD &&
            (failed <= load * WILD_FAIL_RATIO + EPS || base.firstSetEffort == Effort.EASY)) {
            val midCap = min((load + failed) / 2, max(load * FINDING_RATIO, next ?: load))
            val mid = ladder.steps.lastOrNull { it > load + 0.005 && it < failed - 0.005 && it <= midCap + 0.005 }
                ?: ladder.steps.firstOrNull { it > load + 0.005 && it < failed - 0.005 }
            if (mid != null && reducedBase == null) return out(ReasonCode.EASY_UP, mid, lo, variant = "between")
            if (r < hi) return out(ReasonCode.PROGRESS_REPS, load, (max(target, r) + 1).coerceIn(floorTarget, max(floorTarget, hi)), reducedBase)
        }

        // 너무 무거움은 첫 세트로 본다(13장 5-1): 지치기 전인데도 범위 시작보다 2회 넘게 모자랐거나, 힘들었고 첫 세트부터 목표를 못 채웠다.
        // 뒤 세트에서 1~2회 빠지는 것은 무게가 맞을 때도 생기는 피로다 — 같은 무게로 다시 한다.
        // 2회 모자란 것 한 번은 그날 컨디션일 수 있다 — 한 번은 다시 해 보고, 같은 무게에서 또 모자라면 낮춘다.
        val shortAgain = r1 < floorTarget - 1 && previousShort(real, base)
        if (r1 < floorTarget - 2 || shortAgain || (effort == Effort.HARD && r1 < target)) {
            // 첫 세트를 한계까지 했다고 보고, 범위 시작 횟수를 여유 2회로 할 무게를 계산한다. 한 번에 25% 넘게는 낮추지 않는다.
            val want = Evidence.e1rmOf(load, r1, 0.0) / (1 + (lo + Rules.RIR_DEFAULT) / 30.0)
            // 같은 세션에서 더 가벼운 무게로 목표를 채웠으면 그 무게는 증명된 무게다 — 그보다 더 낮추지 않는다.
            val proven = base.provenBelow?.let { pb -> ladder.steps.lastOrNull { it <= pb + 0.005 } }
            // 첫 세트가 쉬워서 그 자리에서 올렸다가 못 든 경우: 맞는 무게는 쉬웠던 무게와 못 든 무게 사이에 있다 — 가운데부터 본다.
            val between = base.rxLoad?.takeIf { base.adjusted && base.firstSetEffort == Effort.EASY && it < load - 0.005 }
                ?.let { a -> ladder.steps.lastOrNull { it <= (a + load) / 2 + 0.005 && it < load - 0.005 } }
            val lower = listOfNotNull(lowerWithin(ladder, load, want), proven, between).maxOrNull()
            if (lower != null) return out(ReasonCode.TOO_HEAVY_DOWN, lower, lo)
            // 아래 칸이 없거나 한 칸이 너무 크다(5kg 핀의 10kg → 5kg 은 절반이다): 무게는 두고, 첫 세트에 한 만큼만 목표로 한다.
            val down = ladder.down(load)
            // 첫 세트에 5회도 못 했으면 횟수를 낮춰 버틸 무게가 아니다 — 한 칸이 크더라도 내린다.
            // 미성년·60세 이상의 복합은 8회 아래로 버티게 하지 않는다(65세 머신 10kg 에 5회 → 10kg × 5회로 남던 것).
            if (down != null && (r1 < COARSE_HOLD_MIN_REPS || r1 < minReps)) return out(ReasonCode.TOO_HEAVY_DOWN, down, lo)
            return out(ReasonCode.TOO_HEAVY_DOWN, load, r1.coerceIn(minReps, floorTarget), reducedBase, variant = if (down == null) "no_lower" else "coarse")
        }
        // 정체: 같은 무게에서 3회 연속 첫 세트부터 목표에 모자라고 횟수도 안 늘었다. 낮춰 둔 무게에서는 다시 깎지 않는다.
        if (reducedBase == null && stalled(real, base)) {
            lowerWithin(ladder, load, load * 0.90)?.let { return out(ReasonCode.STALL_RESET, it, lo + 1) }
        }
        val finished = r >= target
        // 엔진이 낮춘 무게를 무리 없이 마침 → 원래 무게로 돌아간다. 어떤 경우에도 지난 무게보다 낮추지 않는다.
        if (reducedBase != null && finished && effort != Effort.HARD) {
            val full = snapBase(ladder, reducedBase)
            // 첫 세트에서 이미 한 번 올렸으면 다음 걸음은 평소 한도(10% 또는 한 칸) 안에서만.
            val back = if (base.adjusted) min(full, raiseWithin(ladder, load, EASY_RATIO) ?: load)
            else if (effort == Effort.EASY) min(full, raiseWithin(ladder, load, RETURN_EASY_RATIO) ?: load)
            else min(full, max(ladder.up(load, 2) ?: next ?: load, ladder.steps.lastOrNull { it <= load + (full - load) / 2 + 0.005 } ?: load))
            if (back > load + 0.005) {
                val code = if (effort == Effort.EASY) ReasonCode.EASY_UP else ReasonCode.RETURN_UP
                return out(code, back, lo, reducedBase, variant = if (code == ReasonCode.RETURN_UP && back < reducedBase - 0.005) "partial" else null)
            }
        }
        // 쉬웠음: 피드백 "쉬웠어요", 또는 횟수가 말해 준다(모든 세트에서 목표보다 더 했다).
        // 횟수로 계산한 무게 = 그 횟수를 여유 2회로 했다고 보고, 범위 시작 횟수를 여유 2회로 할 무게.
        // 처방 없는 옛 기록의 횟수는 앱이 채워 넣은 숫자일 수 있어 크기를 재는 데 쓰지 않는다 — 범위 끝 + 2회를 넘겼을 때 한 칸만 올린다.
        val byReps = if (rx != null && r > target) Evidence.e1rmOf(load, r, Rules.RIR_DEFAULT) / (1 + (lo + Rules.RIR_DEFAULT) / 30.0) / load else 1.0
        val repsUp = when {
            next == null -> null
            rx == null -> next.takeIf { r >= hi + 2 }
            // 초보의 스쿼트·데드리프트 첫 4회(gentle)는 횟수로 계산해도 15% 안이다(40kg 에 20회 → 50kg 으로 25% 뛰던 것).
            r >= target + 2 && next <= load * byReps * 1.03 + EPS -> raiseWithin(ladder, load, min(byReps * 1.03, if (gentle) GENTLE_RATIO else FINDING_RATIO))
            else -> null
        }
        val easy = effort == Effort.EASY && finished
        if (easy || repsUp != null) {
            if (next == null) return out(ReasonCode.PROGRESS_REPS, load, min(MAX_TARGET, r + 1), variant = "top")
            // 얼마나 쉬웠는지는 모른다. 신호 하나(누름 한 번)는 10%, 둘 이상 이어지면 아직 무게를 찾는 중이다 → 35%(표로 계산한 무게 쪽으로는 60%)까지(13장 6-1).
            // 셋·넷째 신호에 폭을 더 키우는 것은 측정에서 넘침만 늘렸다(13장 6-1 표).
            // 위쪽에 아직 유효한 천장(힘들었거나 못 채운 무게)이 있으면 그 무게를 넘지 않는다.
            // 가속은 아직 한 번도 확인되지 않은 무게에서만 한다: 이 근처에서 실제로 횟수를 못 채운 적이 있으면 맞는 무게는 멀지 않다.
            // "적당했다"·"힘들었다"가 이 근처에서 두 번 넘게 나왔어도 마찬가지다(한 번은 잘못 누른 것일 수 있어 두 번부터 믿는다).
            // 아직 기준 무게(prior — 고립 종목은 표 무게의 1.25배라 표의 약 94%)의 75% 아래인데 목표를 다 채웠다(16장 B2): "적당"·"힘듦" 한 번이 천장이 되지 않게.
            // 그 위 무게에서 실제로 못 든 기록이 있으면 천장은 그대로 둔다.
            val under = prior > 0 && load < prior * 0.75 && base.hitTarget && r1 >= target
            val settled = missedNear(real, base) || (!under && confirmedNear(real, base))
            val n = if (!easy) 0 else if (settled) 1 else easySignals(real, base)
            val cap = ceiling(real, base)?.takeIf { c -> !under || real.takeLast(4).any { s -> misses(s).any { it <= c + 0.02 && it > base.load + 0.005 } } }
            val twice = n >= 2
            // 아직 표로 계산한 무게(prior)에 한참 못 미친다: 첫 처방은 안전 때문에 prior 보다 가볍게 냈을 뿐이니
            // "쉬웠다" 한 번이면 그 여유를 돌려준다(13장 7-1). 근처에서 못 채웠거나 확인된 무게가 있으면 해당 없음. prior 는 넘지 않는다.
            val farBelow = easy && prior > 0 && load < prior * FAR_BELOW_PRIOR && !settled
            // 다음 칸이 한참 무거우면(5kg → 10kg) "쉬웠다" 한 번으로는 건너뛰지 않는다. 횟수를 범위 끝까지 먼저 늘린다.
            // 단 아직 찾는 중(prior 한참 아래)이고 그 큰 칸도 prior 를 10% 넘지 않으면 올린다 — 5kg 에서 17회를 하고 쉬웠다는 사람에게
            // 20회를 시키지 않는다. 다음 칸이 prior 보다 한참 무거우면 예전처럼 횟수부터(Gemini 리뷰 12-08: 5 → 10kg, prior 6.5kg).
            val bigStepOk = farBelow && next <= prior * 1.10 + EPS && next <= load * FAR_BELOW_MAX_RATIO + EPS
            if (!twice && !bigStepOk && repsUp == null && next > load * COARSE_RATIO + EPS && r < hi) {
                val t = min(hi, max(target, r) + max(1, (hi - lo) / 2))
                return out(ReasonCode.PROGRESS_REPS, load, t, reducedBase, variant = "coarse")
            }
            // 최근에 못 든 큰 칸으로는 어느 신호로도 바로 돌아가지 않는다 — 횟수를 범위 끝 위까지 채운 뒤에(10kg 4회 → 5kg 18회 "쉬웠다" → 다시 10kg 이던 것).
            if (next > load * COARSE_RATIO + EPS && r < hi + MISSED_EXTRA_REPS && missedAt(real, load, next)) {
                return out(ReasonCode.PROGRESS_REPS, load, min(MAX_TARGET, r + 1), reducedBase)
            }
            var up = next
            if (easy) {
                var ratio = when {
                    farBelow -> min(FAR_BELOW_MAX_RATIO, prior / load)
                    n <= 1 -> EASY_RATIO
                    else -> findingRatio(load, prior)
                }
                if (gentle) ratio = min(ratio, GENTLE_RATIO)
                up = raiseWithin(ladder, load, ratio) ?: next
                // 첫 세트가 힘들어 낮췄는데 낮춘 무게는 쉬웠다: 맞는 무게는 적어도 처방했던 무게다.
                val back = base.firstLoad.takeIf { base.firstSetEffort == Effort.HARD && it > load + 0.005 }
                if (back != null) up = max(up, ladder.steps.lastOrNull { it <= back + 0.005 } ?: up)
            }
            if (repsUp != null) up = max(up, repsUp)
            // 천장은 큰 걸음만 막는다. 한 칸 위는 언제나 다시 해 볼 수 있다(지난번 못 채운 무게라도 오늘 쉬웠으면 다시 간다).
            if (cap != null && up > cap + 0.005) up = max(next, ladder.steps.lastOrNull { it > load + 0.005 && it <= cap + 0.005 } ?: next)
            return out(ReasonCode.EASY_UP, up, lo, variant = if (easy) null else "by_reps", finding = twice && cap == null, signals = n)
        }
        if (effort == Effort.HARD) return out(ReasonCode.HARD_HOLD, load, holdTarget, reducedBase)
        // 범위 끝 달성 → 한 칸 위, 처음 횟수로
        if (r >= hi) {
            if (next == null) return out(ReasonCode.PROGRESS_REPS, load, min(MAX_TARGET, r + 1), variant = "top")
            // 피드백 없이 두 번 연속 올린 뒤에는 확인 전까지 횟수를 먼저 늘리되, 범위 끝 + 4회를 채우면 한 칸 올린다.
            // 예전에는 횟수만 30회까지 올라가 몇 달씩 같은 무게에 멈췄다(리뷰 12-15).
            val quiet = quietBlocked(real)
            // 다음 칸이 한참 무겁고(30% 넘게) 최근에 그 칸을 못 채웠으면 횟수를 조금 더 채운 뒤에 다시 간다
            // (5kg 에 18회 → 10kg 실패 → 5kg → 다시 18회에 10kg 를 되풀이하던 것). 칸이 촘촘하면 예전처럼 — 모든 칸에 걸면 추적 오차가 늘었다.
            val missed = next > load * COARSE_RATIO + EPS && missedAt(real, load, next)
            val need = hi + max(if (quiet) QUIET_EXTRA_REPS else 0, if (missed) MISSED_EXTRA_REPS else 0)
            if (r >= need) return out(ReasonCode.PROGRESS_LOAD, next, lo)
            return out(ReasonCode.PROGRESS_REPS, load, min(MAX_TARGET, r + 1), quiet = quiet, variant = if (quiet) "quiet" else null)
        }
        if (finished) return out(ReasonCode.PROGRESS_REPS, load, (r + 1).coerceIn(min(lo, r + 1), hi), reducedBase)
        // 뒤 세트에서 조금 모자랐다: 같은 무게로, 한 만큼을 다시 목표로.
        return out(ReasonCode.RETRY, load, r.coerceIn(floorTarget, max(floorTarget, hi)), reducedBase)
    }

    private val HOLD_CODES = setOf(ReasonCode.PROGRESS_REPS, ReasonCode.RETRY, ReasonCode.HARD_HOLD)

    /** 1~2회 최대 무게(또는 범위보다 적은 횟수)를 알려 줬을 때, 범위 시작 횟수를 여유 2회로 할 무게. 그 무게보다 무겁지 않다. */
    fun workingFromMax(ladder: Ladder, load: Double, reps: Int, lo: Int): Double =
        ladder.snap(Evidence.e1rmOf(load, reps, 0.0) / (1 + (lo + Rules.RIR_DEFAULT) / 30.0))?.takeIf { it <= load + 0.005 } ?: ladder.min ?: load

    /** 최근 4세션 안에 [load] 보다 무겁고 [next] 이하인 무게에서 횟수를 실제로 못 채운 적이 있는가. */
    private fun missedAt(real: List<SessionEv>, load: Double, next: Double): Boolean =
        real.takeLast(4).any { s -> misses(s).any { it > load + 0.005 && it <= next + 0.005 } }

    private fun snapBase(ladder: Ladder, base: Double): Double = if (ladder.contains(base)) base else ladder.snap(base) ?: base

    /**
     * 무게를 찾는 중에 "쉬웠다"가 이어질 때 올리는 비율. 표로 계산한 무게(prior)까지는 크게, 그 위로는 조금 덜 크게.
     * 가볍게 낸 첫 처방이 쉬웠다는 것은 표가 맞거나 그보다 센 사람이라는 뜻이다.
     */
    fun findingRatio(load: Double, prior: Double): Double =
        if (load <= 0) FINDING_RATIO else max(FINDING_RATIO, min(TOWARD_PRIOR_RATIO, prior / load))

    /**
     * 이어진 "쉬웠다" 신호의 수. 기준 세션에서 거슬러 올라가며, 목표를 다 채우고 쉬웠다고 한 세션이 이어지는 동안
     * 누름 하나를 신호 하나로 센다(첫 세트 "쉬웠다" + 종목 끝 "쉬웠다" = 둘). "적당했다"·"힘들었다"·못 채움이 나오면 거기서 끊는다.
     */
    fun easySignals(real: List<SessionEv>, base: SessionEv): Int {
        var i = real.indexOfFirst { it === base }
        var n = 0
        var later = base
        while (i >= 0) {
            val s = real[i]
            if (s !== base && (daysBetween(s.date, later.date) > 28 || s.load > later.load + 0.005)) break
            if (!s.hitTarget || s.failedAbove != null || s.effort == Effort.OK || s.effort == Effort.HARD) break
            val e = (if (s.effort == Effort.EASY) 1 else 0) + (if (s.firstSetEffort == Effort.EASY) 1 else 0)
            if (e == 0) break
            n += e
            if (s.firstSetEffort == Effort.OK || s.firstSetEffort == Effort.HARD) break
            later = s
            i--
        }
        return n
    }

    /**
     * 아직 유효한 천장들: 최근 4개 세션에서 힘들었거나 못 채운 무게.
     * 그 뒤에(같은 세션의 종목 끝 포함) 그 무게 이상을 다 채우고 쉬웠다고 했으면 그 천장은 지워진다 —
     * 잘못 누른 "힘들었다" 한 번이 계속 발목을 잡지 않게.
     */
    fun ceilings(real: List<SessionEv>): List<Double> {
        val tail = real.takeLast(4)
        val out = ArrayList<Double>()
        for ((i, s) in tail.withIndex()) {
            val marks = ArrayList<Double>()
            s.failedAbove?.let { marks += it }
            if (!s.hitTarget || (s.rx != null && s.firstReps < s.rx.targetReps) || s.effort == Effort.HARD) marks += s.load
            if (s.firstSetEffort == Effort.HARD) marks += s.firstLoad
            for (m in marks) if (tail.drop(i).none { l -> l.load >= m - 0.005 && l.effort == Effort.EASY && l.hitTarget }) out += m
        }
        return out
    }

    /** 횟수를 실제로 못 채운 무게들(누름이 아니라 숫자로 확인된 것). */
    private fun misses(s: SessionEv): List<Double> =
        listOfNotNull(s.failedAbove, s.load.takeIf { _ -> s.rx != null && (!s.hitTarget || s.firstReps < s.rx.targetReps) })

    /** 지금 무게 위에 남아 있는 가장 가까운 천장. 못 채운 무게는 그 아래 칸까지만, "힘들었다"고만 한 무게는 그 무게까지. */
    fun ceiling(real: List<SessionEv>, base: SessionEv): Double? {
        val open = ceilings(real).filter { it > base.load + 0.005 }
        if (open.isEmpty()) return null
        val missed = real.takeLast(4).flatMap { misses(it) }
        return open.minOf { m -> if (missed.any { same(it, m) }) m - 0.01 else m }
    }

    /** 최근 90일 안에, 지금 무게 근처(1.6배 이내 아래쪽 포함)에서 "적당했다"·"힘들었다"는 답이 두 번 이상 있었는가. */
    fun confirmedNear(real: List<SessionEv>, base: SessionEv): Boolean {
        var n = 0
        for (s in real) {
            if (daysBetween(s.date, base.date) !in 0..90) continue
            if ((s.effort == Effort.OK || s.effort == Effort.HARD) && s.load >= base.load / TOWARD_PRIOR_RATIO - EPS) n++
            if ((s.firstSetEffort == Effort.OK || s.firstSetEffort == Effort.HARD) && s.firstLoad >= base.load / TOWARD_PRIOR_RATIO - EPS) n++
        }
        return n >= 2
    }

    /** 최근 90일 안에, 크게 올리면 닿는 범위(1.6배) 이하의 무게에서 횟수를 못 채운 적이 있는가. */
    fun missedNear(real: List<SessionEv>, base: SessionEv): Boolean =
        real.withIndex().any { (i, s) ->
            daysBetween(s.date, base.date) in 0..90 && misses(s).any { m ->
                // 그 뒤에 그 무게 이상을 다 채우고 쉬웠다고 했으면 이미 넘어선 실패다.
                m <= base.load * TOWARD_PRIOR_RATIO + EPS && real.drop(i + 1).none { it.load >= m - 0.005 && it.effort == Effort.EASY && it.hitTarget }
            }
        }

    /** 바로 앞 세션(28일 안)도 같은 무게였고 첫 세트부터 목표에 모자랐는가. */
    private fun previousShort(real: List<SessionEv>, base: SessionEv): Boolean {
        val i = real.indexOfFirst { it === base }
        val prev = real.getOrNull(i - 1) ?: return false
        val t = prev.rx?.targetReps ?: return false
        return same(prev.load, base.load) && prev.firstReps < t && daysBetween(prev.date, base.date) <= 28
    }

    /** 같은 무게에서 3회 연속 첫 세트부터 목표에 모자랐고 횟수도 늘지 않았다. 뒤 세트만 빠진 것(피로)은 정체가 아니다. */
    private fun stalled(real: List<SessionEv>, base: SessionEv): Boolean {
        val last3 = real.takeLast(3)
        if (last3.size < 3 || last3.last() !== base) return false
        if (last3.any { it.rx == null || !same(it.load, base.load) || it.reduced }) return false
        if (last3[1].reps > last3[0].reps || last3[2].reps > last3[1].reps) return false
        return last3.all { it.firstReps < it.rx!!.targetReps }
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
