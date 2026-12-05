package com.richjun.liftupai.domain.reco3.engine

import kotlin.math.min

/** DESIGN 4.1(세트·횟수 시작점·휴식)과 5.1(표 기본값). 숫자는 전부 여기 한곳에 있다. */
object Rules {
    const val RIR_DEFAULT = 2.0

    /** 피드백 → 남은 횟수(RIR). DESIGN 2.3. */
    fun rirOf(effort: Effort?): Double = when (effort) {
        Effort.EASY -> 4.0
        Effort.OK -> 2.0
        Effort.HARD -> 0.5
        null -> RIR_DEFAULT
    }

    fun isBeginnerish(level: Level) = level == Level.BEGINNER || level == Level.NOVICE

    /** 미성년 또는 60세 이상: 여유 +1, 복합 최소 8회. */
    fun isCautiousAge(age: Int?) = age != null && (age < 18 || age >= 60)

    /**
     * 범위가 시작하는 횟수(lo). DESIGN 4.1 표.
     * 초보·입문의 주력 복합은 10회에서 시작한다 — 5.3 의 숫자 예시(초보 벤치 25kg × 10, 입문 스쿼트 자리 × 10)가
     * 4.1 표의 8회가 아니라 10회로 계산돼 있어 예시를 따랐다. 중급 이상은 표 그대로 8회.
     */
    fun repLo(role: Role, profile: ProfileSnapshot): Int {
        val beginnerish = isBeginnerish(profile.level)
        val strength = profile.goal == Goal.STRENGTH && profile.level != Level.BEGINNER
        val lean = profile.goal == Goal.FAT_LOSS || profile.goal == Goal.ENDURANCE
        var lo = when (role) {
            Role.MAIN -> when { strength -> 5; lean -> 10; beginnerish -> 10; else -> 8 }
            Role.ACCESSORY -> when { strength -> 8; lean -> 12; else -> 10 }
            Role.ISOLATION -> if (lean) 15 else 12
            Role.CORE -> 10
            Role.CARDIO -> 15
        }
        val compound = role == Role.MAIN || role == Role.ACCESSORY
        if (compound && (beginnerish || isCautiousAge(profile.age))) lo = maxOf(lo, 8)
        return lo
    }

    /**
     * 세트 수. 믿을 수 있는 세션이 4회 미만이면 종목당 2세트(첫 2주), 그 뒤 3세트.
     * 주력 복합은 중급 이상·60분 이상일 때 4세트, 고립·코어는 60분 미만이면 2세트.
     */
    fun sets(role: Role, profile: ProfileSnapshot, sessionMinutes: Int, trustedSessions: Int): Int {
        if (role == Role.CARDIO) return 1
        if (trustedSessions < 4) return 2
        return when (role) {
            Role.MAIN -> if (profile.level >= Level.INTERMEDIATE && sessionMinutes >= 60) 4 else 3
            Role.ACCESSORY -> 3
            Role.ISOLATION, Role.CORE -> if (sessionMinutes >= 60) 3 else 2
            Role.CARDIO -> 1
        }
    }

    fun restSeconds(role: Role, level: Level): Int = when (role) {
        Role.MAIN -> if (level == Level.BEGINNER) 120 else 150
        Role.ACCESSORY -> 90
        Role.ISOLATION -> 60
        Role.CORE -> 45
        Role.CARDIO -> 45
    }

    // ── 5.1 표 기본값 ────────────────────────────────────────────────

    /** 유효 체중 = min(체중, 27 × 키²). 키가 없으면 체중, 체중도 없으면 남 65 / 여 55. */
    fun effectiveBodyWeight(p: ProfileSnapshot): Double {
        val w = bodyWeight(p)
        val h = p.heightCm?.takeIf { it in 100.0..230.0 } ?: return w
        return min(w, 27.0 * (h / 100.0) * (h / 100.0))
    }

    fun bodyWeight(p: ProfileSnapshot): Double =
        p.weightKg?.takeIf { it in 25.0..300.0 } ?: if (p.sex == Sex.MALE) 65.0 else 55.0

    /** 초보 남성 기준, 체중 대비 기준 종목 e1RM 비율. 표에 없는 계열은 벤치 × 계열 사이 비율(2.5). */
    private const val BENCH = 0.55
    private fun bodyRatio(f: Family): Double = when (f) {
        Family.PUSH_H -> BENCH
        Family.SQUAT -> 0.65
        Family.HINGE -> 0.85
        Family.PUSH_V -> 0.36
        Family.PULL_H -> 0.50
        Family.PULL_V -> 0.55
        Family.BICEPS -> BENCH * 0.42
        Family.TRICEPS -> BENCH * 0.45
        Family.DELT_RAISE -> BENCH * 0.10
        Family.CHEST_FLY -> BENCH * 0.22
        Family.KNEE_EXT -> BENCH * 0.60
        Family.KNEE_FLEX -> BENCH * 0.45
        Family.CALF -> BENCH * 1.00
        Family.CORE -> BENCH * 0.60 // 무게 있는 코어(케이블 크런치). 설계 표에 없어 엔진이 정한 값
        Family.CONDITIONING, Family.MOBILITY -> 0.0
    }

    fun levelMultiplier(level: Level): Double = when (level) {
        Level.BEGINNER -> 1.0
        Level.NOVICE -> 1.25
        Level.INTERMEDIATE -> 1.6
        Level.ADVANCED -> 2.0
        Level.EXPERT -> 2.3
    }

    private fun sexMultiplier(sex: Sex, lower: Boolean): Double =
        if (sex == Sex.MALE) 1.0 else if (lower) 0.75 else 0.60

    private fun ageMultiplier(age: Int?): Double = when {
        age == null -> 1.0
        age < 18 -> 0.8
        age >= 60 -> 0.8
        age >= 50 -> 0.9
        else -> 1.0
    }

    /** 온보딩 맨몸 횟수: 20회 이상 ×1.15, 5회 이하 ×0.9 (부위 배수만 살짝). */
    fun onboardingMultiplier(p: ProfileSnapshot, lower: Boolean): Double {
        val n = (if (lower) p.squatMax else p.pushupMax) ?: return 1.0
        return when { n >= 20 -> 1.15; n <= 5 -> 0.9; else -> 1.0 }
    }

    /** 계열 기준 종목의 표 기본 e1RM. */
    fun tableE1rm(f: Family, p: ProfileSnapshot): Double =
        effectiveBodyWeight(p) * bodyRatio(f) * levelMultiplier(p.level) * sexMultiplier(p.sex, f.lower) * ageMultiplier(p.age)
}
