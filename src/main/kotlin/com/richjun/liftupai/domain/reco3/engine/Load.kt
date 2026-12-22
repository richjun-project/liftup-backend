package com.richjun.liftupai.domain.reco3.engine

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln

internal const val EPS = 1e-6

/** kg 을 소수 둘째 자리로 정리(부동소수 오차 제거). */
internal fun r2(x: Double): Double = Math.round(x * 100.0) / 100.0

internal fun same(a: Double, b: Double) = abs(a - b) < 0.005

/**
 * 한 종목의 무게 칸(오름차순). 값은 "실제로 드는 무게" 기준이다 —
 * 보조 머신은 (체중 − 보조 무게)로 바꿔 넣어서, 위 칸이 항상 더 어려운 칸이 되게 한다.
 */
class Ladder(steps: Collection<Double>) {
    val steps: List<Double> = steps.map { r2(it) }.filter { it > 0 }.distinct().sorted()

    val min: Double? get() = steps.firstOrNull()
    val max: Double? get() = steps.lastOrNull()

    fun contains(x: Double) = steps.any { same(it, x) }

    /** 계산값의 103% 이하에서 가장 큰 칸. 위로 올림하지 않는다. 없으면 null. */
    fun snap(x: Double): Double? = steps.lastOrNull { it <= x * 1.03 + EPS }

    /** x 보다 n 칸 위. */
    fun up(x: Double, n: Int = 1): Double? = steps.filter { it > x + 0.005 }.getOrNull(n - 1)

    /** x 보다 n 칸 아래. */
    fun down(x: Double, n: Int = 1): Double? = steps.filter { it < x - 0.005 }.let { it.getOrNull(it.size - n) }

    /** x 의 pct 만큼 낮춘 값 아래 칸. 반드시 x 보다 낮은 칸(최소 1칸). 더 낮은 칸이 없으면 null. */
    fun lowerBy(x: Double, pct: Double): Double? {
        val s = snap(x * (1 - pct))
        return if (s != null && s < x - 0.005) s else down(x)
    }

    /** x 주변 칸: 아래 [below]개, 위 [above]개. */
    fun around(x: Double, below: Int = 4, above: Int = 3): List<Double> {
        val lows = steps.filter { it < x - 0.005 }.takeLast(below)
        val highs = steps.filter { it > x + 0.005 }.take(above)
        return lows + (if (contains(x)) listOf(r2(x)) else emptyList()) + highs
    }
}

/** 표기 무게(kg) ↔ 실제로 드는 무게. 보조 머신만 뒤집힌다. */
class LoadSpace(private val unit: LoadUnit, private val bodyWeight: Double) {
    fun toEff(kg: Double): Double = if (unit == LoadUnit.ASSIST) bodyWeight - kg else kg
    fun fromEff(eff: Double): Double = r2(if (unit == LoadUnit.ASSIST) bodyWeight - eff else eff)
}

object Load {
    /** 장비별 기본 칸(DESIGN 4.2). */
    fun baseSteps(kind: LadderKind): List<Double> = when (kind) {
        LadderKind.BARBELL -> range(20.0, 300.0, 2.5)
        LadderKind.EZ_BAR -> range(10.0, 120.0, 2.5)
        // 한 손 1~10kg 은 1kg, 12~40kg 은 2kg 간격. 40kg 위(케틀벨은 32kg 위)는 설계 표에 없다 — 헬스장마다 달라서
        // 짐작으로 만들지 않고 그 사람이 실제로 적은 무게에서만 배운다(13장 5-9).
        LadderKind.DUMBBELL -> range(1.0, 10.0, 1.0) + range(12.0, 40.0, 2.0)
        LadderKind.KETTLEBELL -> listOf(4.0, 6.0, 8.0, 10.0, 12.0, 16.0, 20.0, 24.0, 28.0, 32.0)
        LadderKind.STACK -> range(5.0, 300.0, 5.0)
        LadderKind.PLATE -> range(5.0, 500.0, 5.0)
        LadderKind.ASSIST -> range(0.0, 150.0, 5.0)
    }

    /** 장비별 가장 가벼운 칸(DESIGN 4.2 표의 '최소'). 이보다 가벼운 무게는 사용자가 처방을 보고 직접 고른 경우에만 칸으로 배운다. */
    fun minStep(kind: LadderKind): Double = baseSteps(kind).first()

    private fun range(from: Double, to: Double, step: Double): List<Double> {
        val out = ArrayList<Double>()
        var i = 0
        while (from + i * step <= to + EPS) { out += r2(from + i * step); i++ }
        return out
    }

    /**
     * 사용자의 실제 칸 = 기본 칸 + 그 종류 장비로 기록한 무게.
     * @param learnedKg 표기 단위 그대로의 kg(보조 머신은 보조 무게)
     * @param missingKg 기본 칸 중 그 사람 헬스장에 없는 것으로 보이는 칸
     */
    fun ladder(kind: LadderKind, learnedKg: Collection<Double>, space: LoadSpace, missingKg: Collection<Double> = emptyList()): Ladder {
        val base = if (missingKg.isEmpty()) baseSteps(kind) else baseSteps(kind).filter { b -> missingKg.none { same(it, b) } }
        val raw = base + learnedKg.filter { it.isFinite() && it >= 0 && it <= 600 }
        return Ladder(raw.map { space.toEff(it) })
    }

    /**
     * 이중 진행의 범위 끝. 칸이 크면 횟수를 더 늘린 뒤에 올린다.
     * hi = lo + clamp(올림(칸 비율 × (32 + lo)), 2, 8)
     */
    fun repHi(lo: Int, load: Double, next: Double?): Int {
        if (next == null || load <= 0) return lo + 8
        val ratio = (next - load) / load
        val span = ceil(ratio * (32 + lo) - 1e-9).toInt().coerceIn(2, 8)
        return lo + span
    }

    /**
     * 쉰 뒤 낮춘 무게를 칸에 맞춘다(DESIGN 4.4). 원래 무게(base)보다 가벼운 칸 중에서 고른다.
     * - 목표(target) ± 원래 무게의 5% 안에 칸이 있으면 그중 목표에 가장 가까운 칸(같으면 가벼운 쪽).
     * - 없으면 목표에 가장 가까운 칸. 칸이 커서 그 칸이 원래 무게보다도 목표에서 멀면(머신 20kg → 15kg) 원래 무게를 지킨다.
     * 평소 무게보다 올라가지 않고, 큰 칸 때문에 한 번에 [maxDrop](기본 25%, 4.6) 넘게 내리지 않는다. 1년 넘는 공백은 감량표 비율까지.
     */
    fun snapReturn(ladder: Ladder, target: Double, base: Double, maxDrop: Double = Progression.MAX_DROP): Double {
        val below = ladder.steps.filter { it < base - 0.005 && it >= base * (1 - maxDrop) - EPS }
        val near = compareBy<Double>({ abs(ln(it / target)) }, { it })
        below.filter { abs(it - target) <= 0.05 * base + EPS }.minWithOrNull(near)?.let { return it }
        val best = below.minWithOrNull(near) ?: return base
        return if (abs(ln(best / target)) <= abs(ln(base / target))) best else base
    }

    /**
     * 웜업(DESIGN 4.7). 바벨: 빈 봉 → 50% → 70% → 85%, 그 외: 40% → 65%. 가벼우면 생략.
     * 모든 무게는 그 사람 칸 위의 값이고 본 세트보다 가볍다.
     */
    fun warmups(profile: LoadProfile, ladder: Ladder, work: Double, age: Int?): List<Pair<Double, Int>> {
        if (profile.loadUnit == LoadUnit.ASSIST || !profile.weighted) return emptyList()
        val out = ArrayList<Pair<Double, Int>>()
        fun add(target: Double, reps: Int) {
            val s = ladder.snap(target) ?: return
            if (s < work - 0.005 && out.none { same(it.first, s) }) out += s to reps
        }
        val older = age != null && age >= 50
        if (profile.ladder == LadderKind.BARBELL) {
            val bar = ladder.min ?: return emptyList()
            if (work <= bar + 0.005) return emptyList()
            out += bar to 10
            if (work > 40.0) add(work * 0.50, 8)
            if (work > 60.0) add(work * 0.70, 5)
            if (work > 80.0) add(work * 0.85, 3)
        } else {
            val light = if (profile.loadUnit == LoadUnit.PER_HAND) 6.0 else 10.0
            if (work <= light + 0.005) return emptyList()
            if (older) add(work * 0.20, 15)
            add(work * 0.40, 10)
            if (work > 25.0) add(work * 0.65, 6)
        }
        return out.sortedBy { it.first }
    }
}
