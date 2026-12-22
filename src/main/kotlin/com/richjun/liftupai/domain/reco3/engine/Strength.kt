package com.richjun.liftupai.domain.reco3.engine

import java.time.LocalDate
import kotlin.math.pow

/**
 * 근력 추정(DESIGN 2.3). 종목 → 계열 → 부위 세 층을 기록에서 매번 다시 계산한다.
 * 모든 e1RM 은 "실제로 드는 무게" 기준이고, 계열 값은 기준 종목으로 환산한 값이다.
 */
internal class Strength(private val ev: Evidence) {
    private val today = ev.today
    private val profile = ev.input.profile

    /** 근거가 있는 무게 종목: 종목 e1RM 과 유효 근거 수. */
    private class Ex(val id: Long, val p: LoadProfile, val e: Double, val n: Double) {
        val base: Double get() = e / p.ratio!!
    }

    private val exercises: Map<Long, Ex> = ev.sessions.keys.sorted().mapNotNull { id ->
        val p = ev.profileOf(id)?.takeIf { it.weighted && it.ratio != null } ?: return@mapNotNull null
        val ss = ev.accepted(id)
        val e = exerciseE1rm(ss, today) ?: return@mapNotNull null
        Ex(id, p, e, evidenceCount(ss, today))
    }.associateBy { it.id }

    private class Fam(val e1rm: Double, val n: Double, val members: List<Ex>, val excluded: Set<Long>)

    /** 계열 계산에 넣는 종목 값 — 한 손 기준인지 물어볼 기록(양손 합계 의심)은 빼고 계산한다(DESIGN 4.6 '계열 계산에서 빼고'). */
    private val familyMembers: List<Ex> = exercises.values.mapNotNull { x ->
        if (ev.unitSuspects.none { it.exerciseId == x.id } && ev.accepted(x.id).none { ev.isTour(it.sessionId) }) return@mapNotNull x
        val ss = ev.accepted(x.id).filter { it !in ev.unitSuspects && !ev.isTour(it.sessionId) }
        val e = exerciseE1rm(ss, today) ?: return@mapNotNull null
        Ex(x.id, x.p, e, evidenceCount(ss, today))
    }

    private val families: Map<Family, Fam> = familyMembers.filter { it.p.contributes }.groupBy { it.p.family }
        .mapValues { (_, xs) -> familyOf(xs) }

    /**
     * 계열 e1RM = 종목들의 (종목 e1RM ÷ 비율)의 가중 중앙값.
     * 다른 종목들의 중앙값에서 1.6배 넘게 벗어난 종목은 뺀다. 둘뿐인데 서로 어긋나면 낮은 쪽을 믿는다.
     */
    private fun familyOf(xs: List<Ex>): Fam {
        val sorted = xs.sortedBy { it.id }
        val excluded = HashSet<Long>()
        if (sorted.size == 2) {
            val (a, b) = sorted
            val hi = if (a.base >= b.base) a else b
            val lo = if (hi === a) b else a
            if (hi.base > Evidence.OUTLIER_FACTOR * lo.base) {
                // 둘이 어긋나면 어느 쪽을 믿을지: 프리웨이트와 머신이면 프리웨이트(머신은 기구마다 저항이 다르다),
                // 근거가 두 배 넘게 많은 쪽, 그 밖에는 예전처럼 낮은 쪽. 도르래 비율이 큰 머신 한 번으로 세 번 한 바벨 벤치가
                // 계열에서 빠지던 것(리뷰 12-15).
                val drop = when {
                    free(hi.p) && !free(lo.p) -> lo
                    !free(hi.p) && free(lo.p) -> hi
                    hi.n >= 2 * lo.n -> lo
                    else -> hi
                }
                excluded += drop.id
            }
        } else if (sorted.size >= 3) {
            for (x in sorted) {
                val ref = Evidence.weightedMedian(sorted.filter { it !== x }.map { it.base to it.n }) ?: continue
                if (x.base > Evidence.OUTLIER_FACTOR * ref || x.base < ref / Evidence.OUTLIER_FACTOR) excluded += x.id
            }
            if (excluded.size == sorted.size) excluded.clear()
        }
        val kept = sorted.filter { it.id !in excluded }
        val e = Evidence.weightedMedian(kept.map { it.base to it.n }) ?: kept.first().base
        return Fam(e, kept.sumOf { it.n }, kept, excluded)
    }

    private fun free(p: LoadProfile) = p.loadUnit == LoadUnit.TOTAL || p.loadUnit == LoadUnit.PER_HAND

    /** 표 기본값(온보딩 맨몸 횟수 반영). */
    fun table(f: Family): Double = Rules.tableE1rm(f, profile) * Rules.onboardingMultiplier(profile, f.lower)

    /** 부위 배수 g = 그 부위 계열들의 (계열 e1RM ÷ 표 기본값)의 중앙값. 근거가 없으면 1. */
    private val bodyPart: Map<Boolean, Double> = listOf(true, false).associateWith { lower ->
        val rs = families.filter { (f, _) -> f.lower == lower && f != Family.CORE && table(f) > 0 }.map { (f, fam) -> fam.e1rm / table(f) }
        if (rs.isEmpty()) 1.0 else Evidence.median(rs).coerceIn(G_MIN, G_MAX)
    }

    fun g(f: Family): Double = bodyPart.getValue(f.lower)

    fun familyHasEvidence(f: Family): Boolean = families[f] != null

    /** 계열 추정 = [n_f/(n_f+2)] × 계열 e1RM + [2/(n_f+2)] × 표 기본값 × (1 + 0.5 × (g − 1)) */
    fun familyEstimate(f: Family): Double {
        val prior = table(f) * (1 + (0.5 + (if (f.compound) COMPOUND_PART_PULL else 0.0) * partProof(f)) * (g(f) - 1))
        val fam = families[f] ?: return prior
        return fam.n / (fam.n + 2) * fam.e1rm + 2 / (fam.n + 2) * prior
    }

    /** 계열 기록을 얼마나 믿을 만한가(0~1). 유효 근거 수 n 에 대해 n/(n+1): 한 세션이면 절반, 세 세션이면 3/4. */
    fun familyTrust(f: Family): Double = families[f]?.let { it.n / (it.n + FAMILY_TRUST_K) } ?: 0.0

    /**
     * 중급 이상이라고 답한 사람이, 같은 부위(상체/하체)의 다른 계열에서 그 수준을 실제로 보여 준 정도(0~1).
     * '보여 줬다' = 한 단계 아래 수준의 표만큼은 든다(상급이면 중급표 = 상급표의 80%). 그런 계열 하나가 그 계열의 유효 근거 수(최대 1)만큼 센다.
     * 부위 전체(중앙값 g)가 그 선에 못 미치면 0. 얼마나 센지는 추정(g)이 이미 반영하고, 여기서는 '수준을 부풀렸나' 하는 의심만 푼다.
     * 초보·입문은 그 의심이 없거나 작아서 쓰지 않는다 — 넣으면 첫 처방 초과만 는다(시뮬레이터 12-17: 10% 초과 0.44 → 0.78%).
     */
    fun partProof(f: Family): Double {
        if (profile.level < Level.INTERMEDIATE) return 0.0
        val bar = Rules.levelMultiplier(Level.entries[profile.level.ordinal - 1]) / Rules.levelMultiplier(profile.level)
        if (g(f) < bar) return 0.0
        val shown = families.filter { (o, fam) -> o != f && o.lower == f.lower && o != Family.CORE && table(o) > 0 && fam.e1rm >= table(o) * bar }
            .values.sumOf { minOf(1.0, it.n) }
        return shown / (shown + PART_PROOF_K)
    }

    /** 그 종목 자체의 e1RM(기록이 없으면 null). */
    fun ownE1rm(exerciseId: Long): Double? = exercises[exerciseId]?.e

    fun evidenceCount(exerciseId: Long): Double = exercises[exerciseId]?.n ?: 0.0

    /**
     * 종목 추정 = [n_e/(n_e+k)] × 종목 e1RM + [k/(n_e+k)] × 계열 추정 × 비율.
     * k 는 1, 머신·케이블은 기구마다 저항이 달라 자기 기록을 빨리 믿도록 0.5.
     */
    fun estimate(exerciseId: Long, p: LoadProfile): Double {
        val ratio = p.ratio ?: return 0.0
        val borrowed = familyEstimate(p.family) * ratio
        val x = exercises[exerciseId] ?: return borrowed
        val k = if (p.loadUnit == LoadUnit.STACK || p.loadUnit == LoadUnit.ASSIST || p.ladder == LadderKind.PLATE) 0.5 else 1.0
        return x.n / (x.n + k) * x.e + k / (x.n + k) * borrowed
    }

    /** confidence = n_e / (n_e + 1). 0.5 미만이면 "맞추는 중". */
    fun confidence(exerciseId: Long): Double {
        val n = evidenceCount(exerciseId)
        return n / (n + 1)
    }

    /** 환산의 근거가 된 종목(근거가 가장 많은 다른 종목). TRANSFER 이유 문장에 쓴다. */
    fun transferSource(f: Family, exceptId: Long): Long? =
        families[f]?.members?.filter { it.id != exceptId }?.sortedWith(compareByDescending<Ex> { it.n }.thenBy { it.id })?.firstOrNull()?.id

    companion object {
        const val HALF_LIFE_DAYS = 42.0
        const val G_MIN = 0.5
        const val G_MAX = 2.0

        /** 최근성 = 0.5 ^ (경과일 / 42) */
        const val FAMILY_TRUST_K = 1.0
        /** 다른 계열에서 증명한 복합 계열은 부위 근력을 반이 아니라 증명한 만큼 더 끌어온다(16장 B3). */
        const val COMPOUND_PART_PULL = 0.5

        /** 다른 계열 하나로 증명하면 절반, 셋이면 3/4 만큼 믿는다. */
        const val PART_PROOF_K = 1.0

        fun recency(date: LocalDate, today: LocalDate): Double = 0.5.pow(daysBetween(date, today).coerceAtLeast(0) / HALF_LIFE_DAYS)

        private fun last3(sessions: List<SessionEv>) = sessions.filter { !it.discarded && it.e1rm > 0 }.takeLast(3)

        /** 유효 근거 수 n_e = 최근 3개 세션의 (가중치 × 최근성) 합. */
        fun evidenceCount(sessions: List<SessionEv>, today: LocalDate): Double =
            last3(sessions).sumOf { it.weight * recency(it.date, today) }

        /**
         * 종목 e1RM = 최근 3개 세션의 세션별 최고 e1RM 을 (가중치 × 최근성)으로 평균.
         * - 처방 없는 기록(옛 기록·교체 종목)은 깎인 무게가 섞여 있어 평균하지 않고 그중 최고값 하나로 친다(2.4).
         * - 엔진이 낮춘 무게를 조용히 마친 세션은 "이만큼은 가능했다"는 하한으로만 쓴다(추정치를 내리지 못함).
         */
        fun exerciseE1rm(sessions: List<SessionEv>, today: LocalDate): Double? {
            val recent = last3(sessions)
            if (recent.isEmpty()) return null
            val obs = ArrayList<Pair<Double, Double>>() // (e1RM, 가중치)
            var floor = 0.0
            recent.filter { !it.anchored }.maxWithOrNull(compareBy<SessionEv> { it.e1rm }.thenBy { it.date })
                ?.let { obs += it.e1rm to it.weight * recency(it.date, today) }
            for (s in recent.filter { it.anchored }) {
                if (s.floor) floor = maxOf(floor, s.e1rm) else obs += s.e1rm to s.weight * recency(s.date, today)
            }
            val w = obs.sumOf { it.second }
            val avg = if (w > 0) obs.sumOf { it.first * it.second } / w else 0.0
            return maxOf(avg, floor)
        }
    }
}
