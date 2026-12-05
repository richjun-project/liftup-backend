package com.richjun.liftupai.domain.reco3.sim

import com.richjun.liftupai.domain.reco3.engine.Family
import com.richjun.liftupai.domain.reco3.engine.Goal
import com.richjun.liftupai.domain.reco3.engine.LadderKind
import com.richjun.liftupai.domain.reco3.engine.Level
import com.richjun.liftupai.domain.reco3.engine.Sex
import java.util.SplittableRandom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt

/*
 * 시뮬레이터의 "진짜 사람"(DESIGN 9.1, 13장 1번).
 * 이 파일은 엔진 코드를 한 줄도 부르지 않는다 — 엔진의 e1RM 식·표 기본값·무게 칸을 쓰지 않고,
 * 근력 기준표·횟수-무게 곡선·체육관 무게 칸을 따로 정한다. (엔진 패키지에서 가져오는 것은 enum 이름뿐.)
 */

/** 결정적 난수. 같은 씨앗이면 같은 수열. */
class Rng(seed: Long) {
    private val r = SplittableRandom(seed)
    fun u(): Double = r.nextDouble()
    fun u(a: Double, b: Double): Double = a + (b - a) * r.nextDouble()
    fun int(n: Int): Int = r.nextInt(n)
    fun chance(p: Double): Boolean = r.nextDouble() < p
    fun gauss(): Double {
        val u1 = max(r.nextDouble(), 1e-12)
        val u2 = r.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }
    fun normal(mu: Double, sd: Double): Double = mu + sd * gauss()
    /** 로그정규 배수(중앙값 1). */
    fun logn(sd: Double): Double = exp(sd * gauss())
    fun <T> pick(xs: List<T>): T = xs[int(xs.size)]
    fun <T> weighted(xs: List<Pair<T, Double>>): T {
        val total = xs.sumOf { it.second }
        var x = u() * total
        for ((v, w) in xs) { x -= w; if (x <= 0) return v }
        return xs.last().first
    }

    companion object {
        fun mix(a: Long, b: Long): Long {
            var z = a * -0x61c8864680b583ebL + b
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            return z xor (z ushr 31)
        }
        fun ofString(seed: Long, s: String): Long = mix(seed, s.hashCode().toLong())
    }
}

// ── 횟수-무게 곡선 ───────────────────────────────────────────────────

enum class CurveKind { BRZYCKI, EPLEY, LOMBARDI }

/**
 * 한 사람의 횟수-무게 곡선. p = 무게 ÷ 그날 1RM 에서 실패까지 몇 회 가능한가(연속값).
 * - 원식: Brzycki r = (1.0278 − p)/0.0278, Epley r = 30(1/p − 1), Lombardi r = p^−10. p ≤ 1 이면 최소 1회.
 * - 세 공식은 20회 넘는 구간에서 터무니없어진다(Lombardi 는 60% 에서 165회). 그래서 각 공식의 20회 점(p20)에서
 *   r = 20 × (1/p − 1)/(1/p20 − 1) 의 쌍곡선으로 이어 붙인다. 20회 이하는 원식 그대로.
 * - 개인차: 기울기 slope(0.85~1.15)를 (r − 1) 에 곱하고, 고립 운동은 같은 %1RM 에서 iso(1.2~1.4)배 더.
 * 엔진은 Epley+RIR 하나로 사람을 본다. 여기서는 세 모양 × 기울기 × 고립 보정이라 엔진과 같은 곡선인 사람은 사실상 없다.
 */
class RepCurve(val kind: CurveKind, val slope: Double, val iso: Double) {
    private val p20: Double = rawInv(20.0)

    private fun raw(p: Double): Double = when (kind) {
        CurveKind.BRZYCKI -> (1.0278 - p) / 0.0278
        CurveKind.EPLEY -> 30.0 * (1.0 / p - 1.0)
        CurveKind.LOMBARDI -> p.pow(-10.0)
    }

    private fun rawInv(r: Double): Double = when (kind) {
        CurveKind.BRZYCKI -> 1.0278 - 0.0278 * r
        CurveKind.EPLEY -> 1.0 / (1.0 + r / 30.0)
        CurveKind.LOMBARDI -> r.pow(-0.1)
    }

    /** 곡선 모양만(개인 기울기 전). */
    private fun shape(p: Double): Double {
        if (p >= p20) return max(1.0, raw(p))
        return 20.0 * (1.0 / p - 1.0) / (1.0 / p20 - 1.0)
    }

    private fun shapeInv(r: Double): Double {
        if (r <= 20.0) return rawInv(max(1.0, r)).coerceAtMost(1.0)
        return 1.0 / (1.0 + (r / 20.0) * (1.0 / p20 - 1.0))
    }

    private fun mult(isolation: Boolean) = slope * (if (isolation) iso else 1.0)

    /** 1RM 의 비율 p 에서 실패까지 횟수. p > 1 이면 0. */
    fun reps(p: Double, isolation: Boolean): Double {
        if (p > 1.0 + 1e-9) return 0.0
        val s = shape(max(p, 0.03))
        return min(200.0, 1.0 + (s - 1.0) * mult(isolation))
    }

    /** 실패까지 r 회가 되는 1RM 비율. */
    fun pctFor(r: Double, isolation: Boolean): Double {
        val s = 1.0 + (max(1.0, r) - 1.0) / mult(isolation)
        return shapeInv(s).coerceIn(0.03, 1.0)
    }
}

// ── 근력 기준표(엔진 표와 따로) ───────────────────────────────────────

/**
 * 벤치프레스 1RM ÷ 체중의 중앙값(기준 체중 남 70kg, 여 60kg). 수준은 "진짜" 수준.
 * 근거: Kilgore(2006) 미훈련 75kg 남성 벤치 약 50kg(=0.67) 과 StrengthLevel 의 70kg 남 43/62/85/113kg·60kg 여 20/32/46/63kg 사이의 값.
 * 엔진 표(5.1)는 이 값들을 보지 않는다 — 엔진 표와 어긋나는 정도가 곧 시험 조건이다.
 */
object StrengthNorms {
    fun benchPerBw(sex: Sex, level: Level): Double {
        val m = doubleArrayOf(0.66, 0.85, 1.05, 1.28, 1.50)
        // 여성 입문~상급은 ExRx(입문 0.70·중급 0.80 BW)와 strengthlevel(0.57·0.85) 사이로(1차 0.52·0.66 은 두 표보다 낮았다).
        val f = doubleArrayOf(0.40, 0.60, 0.76, 0.92, 1.10)
        return (if (sex == Sex.FEMALE) f else m)[level.ordinal]
    }

    /** 수준 안에서 사람 사이 흩어짐(로그 표준편차). DESIGN 9.1 의 25% 근처. */
    fun spread(level: Level): Double = when (level) {
        Level.BEGINNER -> 0.24
        Level.NOVICE -> 0.22
        else -> 0.18
    }

    /** 계열 기준 종목 1RM ÷ 벤치 1RM(성별·수준별 중앙값). 기준표(SL·ExRx) 비율 근사. 엔진의 계열 사이 비율 표와 따로 정했다. */
    fun familyRatio(f: Family, sex: Sex, level: Level): Double {
        val female = sex == Sex.FEMALE
        val beg = level == Level.BEGINNER
        val nov = level == Level.NOVICE
        return when (f) {
            Family.PUSH_H -> 1.0
            Family.SQUAT -> if (female) (if (beg) 1.40 else if (nov) 1.50 else 1.55) else (if (beg) 1.10 else if (nov) 1.20 else 1.30)
            Family.HINGE -> if (female) (if (beg) 1.70 else if (nov) 1.80 else 1.90) else (if (beg) 1.35 else if (nov) 1.45 else 1.55)
            Family.PUSH_V -> if (female) 0.62 else 0.63
            Family.PULL_H -> if (female) 0.90 else 0.85
            Family.PULL_V -> if (female) 1.05 else 0.95
            Family.BICEPS -> 0.45
            Family.TRICEPS -> 0.45
            Family.DELT_RAISE -> if (female) 0.12 else 0.11
            Family.CHEST_FLY -> 0.22
            Family.KNEE_EXT -> if (female) 0.95 else 0.75
            Family.KNEE_FLEX -> if (female) 0.70 else 0.55
            Family.CALF -> if (female) 1.50 else 1.20
            Family.CORE -> if (female) 0.65 else 0.60
            Family.CONDITIONING, Family.MOBILITY -> 0.0
        }
    }

    /** 나이 배수: 18~39 1.0, 40 이후 해마다 −0.8%(Lindle 1997 류의 10년 −8%), 미성년은 13세 0.75 → 18세 1.0. */
    fun ageFactor(age: Int): Double = when {
        age < 18 -> (0.75 + 0.05 * (age - 13)).coerceIn(0.75, 1.0)
        age <= 39 -> 1.0
        else -> max(0.55, 1.0 - 0.008 * (age - 39))
    }

    /**
     * 체중 반영: 근력은 체중에 비례하지 않고 대략 체중^0.67(알로메트리)이며, BMI 25 를 넘는 무게는 30% 만 근력에 보탠다.
     * 엔진의 min(체중, 27×키²) 와 다른 식.
     */
    fun bodyScale(sex: Sex, bw: Double, heightCm: Double): Double {
        val ref = if (sex == Sex.FEMALE) 60.0 else 70.0
        val h = heightCm / 100.0
        val lean = min(bw, 25.0 * h * h) + 0.3 * max(0.0, bw - 25.0 * h * h)
        return ref * (lean / ref).pow(0.67)
    }

    /** 한 번 할 때마다 계열 근력이 느는 비율(그 계열을 한 횟수 n 기준). */
    fun growthPerExposure(level: Level, n: Int): Double = when (level) {
        Level.BEGINNER -> if (n < 12) 0.010 else 0.005
        Level.NOVICE -> if (n < 12) 0.005 else 0.003
        Level.INTERMEDIATE -> 0.002
        Level.ADVANCED -> 0.001
        Level.EXPERT -> 0.0005
    }
}

// ── 체육관 무게 칸(엔진 칸과 따로) ─────────────────────────────────────

enum class GymKind { STANDARD, METRIC_FINE, IMPERIAL, HOME_DB_2, HOME_DB_25, BODYWEIGHT }

/** 그 사람이 다니는 곳에 실제로 있는 무게(표기 kg). 보조 머신은 보조 무게. */
class Gym(val kind: GymKind, private val steps: Map<LadderKind, List<Double>>, val pullupBar: Boolean) {
    fun has(k: LadderKind): Boolean = steps.containsKey(k)
    fun steps(k: LadderKind): List<Double> = steps[k].orEmpty()
    fun available(k: LadderKind, kg: Double): Boolean = steps(k).any { abs(it - kg) < 0.005 }

    /** 가장 가까운 실제 무게(같으면 가벼운 쪽). */
    fun nearest(k: LadderKind, kg: Double): Double? = steps(k).minWithOrNull(compareBy<Double>({ abs(it - kg) }, { it }))

    val fullGym: Boolean get() = kind == GymKind.STANDARD || kind == GymKind.METRIC_FINE || kind == GymKind.IMPERIAL

    companion object {
        private fun range(from: Double, to: Double, step: Double): List<Double> {
            val out = ArrayList<Double>()
            var i = 0
            while (from + i * step <= to + 1e-9) { out += r2(from + i * step); i++ }
            return out
        }

        private fun half(x: Double) = round(x * 2.0) / 2.0
        private const val LB = 0.45359237

        fun of(kind: GymKind, pullupBar: Boolean): Gym {
            val standard = mapOf(
                LadderKind.BARBELL to range(20.0, 300.0, 2.5),
                LadderKind.EZ_BAR to range(10.0, 80.0, 2.5),
                LadderKind.DUMBBELL to range(1.0, 10.0, 1.0) + range(12.0, 40.0, 2.0) + range(42.5, 60.0, 2.5),
                LadderKind.KETTLEBELL to listOf(4.0, 6.0, 8.0, 10.0, 12.0, 14.0, 16.0, 20.0, 24.0, 28.0, 32.0, 36.0, 40.0),
                LadderKind.STACK to range(5.0, 200.0, 5.0),
                LadderKind.PLATE to range(5.0, 500.0, 5.0),
                LadderKind.ASSIST to range(0.0, 90.0, 5.0),
            )
            val m: Map<LadderKind, List<Double>> = when (kind) {
                GymKind.STANDARD -> standard
                // 덤벨 2.5kg 간격, 케이블에 2.5kg 보조 추
                GymKind.METRIC_FINE -> standard + mapOf(
                    LadderKind.DUMBBELL to range(2.5, 60.0, 2.5),
                    LadderKind.STACK to range(2.5, 200.0, 2.5),
                )
                // 파운드 체육관: 사용자는 kg 로 바꿔 0.5kg 단위로 적는다(앱이 kg 만 받으므로)
                GymKind.IMPERIAL -> standard + mapOf(
                    LadderKind.DUMBBELL to (1..24).map { half(it * 5 * LB) }.distinct(),
                    LadderKind.STACK to (1..40).map { half(it * 10 * LB) }.distinct(),
                    LadderKind.BARBELL to (0..120).map { half(45 * LB + it * 5 * LB) }.distinct(),
                )
                GymKind.HOME_DB_2 -> mapOf(LadderKind.DUMBBELL to range(2.0, 24.0, 2.0))
                GymKind.HOME_DB_25 -> mapOf(LadderKind.DUMBBELL to range(2.5, 25.0, 2.5))
                GymKind.BODYWEIGHT -> emptyMap()
            }
            return Gym(kind, m, pullupBar)
        }
    }
}

fun r2(x: Double): Double = round(x * 100.0) / 100.0

// ── 사람의 숨은 상태 ─────────────────────────────────────────────────

/** 시뮬레이터 사용자 유형(DESIGN 9.1 + 작업 지시). */
enum class Kind {
    /** 처방대로 하고 실제 횟수를 적고 피드백을 항상 누름(15% 는 잘못 누름). 첫 세트 확인에 답함. */
    DILIGENT,
    /** 누르기만. 못 채워도 목표 횟수로 완료. 피드백 없음. */
    QUIET,
    /** 무게를 자기 적정 무게로 고침. 피드백 없음. */
    EDITOR,
    /** 30% 세션을 건너뜀, 하체 Day 70% 회피, 세트 완료 버튼을 30% 안 누름, 피드백 가끔. */
    ERRATIC,
    /** 8회 세션 뒤 6주 또는 16주 쉼. */
    RETURNER,
    /** 일부 세션은 하지 않고 모든 세트를 몇 초 안에 눌러 버림. */
    FAKE_TAPPER,
    /** 수준을 두 단계 높게 신고한 초보·입문. */
    OVERCONFIDENT,
    /** 구버전 앱: 실제 횟수는 적지만 피드백·첫 세트 확인이 없음. */
    HONEST_OLD_APP,
}

/** 엔진에 알려 주는 프로필(사람이 신고한 값). */
class Reported(
    val sex: Sex, val age: Int?, val weightKg: Double?, val heightCm: Double?, val level: Level, val goal: Goal,
    val pushupMax: Int?, val squatMax: Int?, val locale: String,
)

/** 계열 하나의 숨은 근력 상태(기준 종목 1RM, 실제로 드는 무게 kg). */
class FamilyState(var cur: Double) {
    var peak: Double = cur
    var exposures: Int = 0
    var lastTrained: Long? = null // epoch day
}
