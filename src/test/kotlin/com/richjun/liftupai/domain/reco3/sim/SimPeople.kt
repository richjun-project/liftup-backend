package com.richjun.liftupai.domain.reco3.sim

import com.richjun.liftupai.domain.reco3.engine.Family
import com.richjun.liftupai.domain.reco3.engine.Goal
import com.richjun.liftupai.domain.reco3.engine.Kit
import com.richjun.liftupai.domain.reco3.engine.LadderKind
import com.richjun.liftupai.domain.reco3.engine.Level
import com.richjun.liftupai.domain.reco3.engine.LoadProfile
import com.richjun.liftupai.domain.reco3.engine.LoadUnit
import com.richjun.liftupai.domain.reco3.engine.PlanDay
import com.richjun.liftupai.domain.reco3.engine.PlanExercise
import com.richjun.liftupai.domain.reco3.engine.PlanSnapshot
import com.richjun.liftupai.domain.reco3.engine.Role
import com.richjun.liftupai.domain.reco3.engine.Sex
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 가상 사용자 한 명: 신고한 프로필, 숨은 근력(계열·종목·체육관 기구 배수), 곡선, 행동 성향, 플랜.
 * 종목 속성(계열·역할·표기 단위·칸 종류)만 카탈로그에서 읽는다 — 이것은 "이 종목이 무엇인가"이지 근력 모형이 아니다.
 */
class Person(val index: Int, seed: Long) {
    val personSeed: Long = Rng.mix(seed, index.toLong())
    val rng = Rng(personSeed)

    // ── 몸 ──
    val sex: Sex = if (rng.chance(0.60)) Sex.MALE else Sex.FEMALE
    val age: Int = rng.weighted(listOf(
        (15..17) to 0.02, (18..29) to 0.44, (30..39) to 0.30, (40..49) to 0.14, (50..59) to 0.07, (60..70) to 0.03,
    )).let { it.first + rng.int(it.last - it.first + 1) }
    val heightCm: Double = r2((if (sex == Sex.MALE) rng.normal(174.0, 6.0) else rng.normal(161.0, 5.5)).coerceIn(148.0, 196.0))
    val bw: Double = run {
        val bmi = (if (sex == Sex.MALE) rng.normal(23.8, 3.4) else rng.normal(22.0, 3.4)).coerceIn(17.0, 40.0)
        (bmi * (heightCm / 100) * (heightCm / 100) * 2).roundToInt() / 2.0
    }

    // ── 유형과 수준 ──
    val kind: Kind = rng.weighted(listOf(
        Kind.DILIGENT to 0.26, Kind.QUIET to 0.16, Kind.EDITOR to 0.14, Kind.ERRATIC to 0.11,
        Kind.RETURNER to 0.11, Kind.FAKE_TAPPER to 0.05, Kind.OVERCONFIDENT to 0.09, Kind.HONEST_OLD_APP to 0.08,
    ))
    val trueLevel: Level = if (kind == Kind.OVERCONFIDENT) (if (rng.chance(0.7)) Level.BEGINNER else Level.NOVICE) else rng.weighted(listOf(
        Level.BEGINNER to 0.45, Level.NOVICE to 0.25, Level.INTERMEDIATE to 0.18, Level.ADVANCED to 0.09, Level.EXPERT to 0.03,
    ))
    /** 신고한 수준. 과신형은 +2. 나머지도 10% 는 한 단계 높게, 10% 는 한 단계 낮게(자기 평가 오차). */
    val reportedLevel: Level = when {
        kind == Kind.OVERCONFIDENT -> Level.entries[min(Level.EXPERT.ordinal, trueLevel.ordinal + 2)]
        else -> {
            val x = rng.u()
            val d = if (x < 0.10) 1 else if (x < 0.20) -1 else 0
            Level.entries[(trueLevel.ordinal + d).coerceIn(0, Level.EXPERT.ordinal)]
        }
    }
    val goal: Goal = rng.weighted(listOf(Goal.MUSCLE to 0.35, Goal.GENERAL to 0.25, Goal.FAT_LOSS to 0.25, Goal.STRENGTH to 0.10, Goal.ENDURANCE to 0.05))
    val weeklyDays: Int = rng.weighted(listOf(2 to 0.10, 3 to 0.35, 4 to 0.30, 5 to 0.20, 6 to 0.05))
    val sessionMinutes: Int = rng.weighted(listOf(30 to 0.15, 45 to 0.25, 60 to 0.40, 75 to 0.10, 90 to 0.10))

    /** 구버전 앱(피드백 칩·첫 세트 확인 없음, 교체하면 이전 종목 세트를 복사). 성실형은 새 앱. */
    val oldApp: Boolean = when (kind) {
        Kind.DILIGENT, Kind.RETURNER, Kind.OVERCONFIDENT -> false
        Kind.HONEST_OLD_APP -> true
        else -> rng.chance(0.30)
    }

    // ── 장비 ──
    val gym: Gym = run {
        val x = rng.u()
        when {
            x < 0.62 -> Gym.of(rng.weighted(listOf(GymKind.STANDARD to 0.75, GymKind.METRIC_FINE to 0.15, GymKind.IMPERIAL to 0.10)), pullupBar = true)
            x < 0.86 -> Gym.of(if (rng.chance(0.6)) GymKind.HOME_DB_2 else GymKind.HOME_DB_25, pullupBar = rng.chance(0.4))
            else -> Gym.of(GymKind.BODYWEIGHT, pullupBar = rng.chance(0.3))
        }
    }

    // ── 곡선과 세트 사이 피로 ──
    val curve = RepCurve(rng.pick(CurveKind.entries), rng.u(0.85, 1.15), rng.u(1.2, 1.4))
    /** 세트마다 줄어드는 횟수(DESIGN 9.1 은 1회, 사람마다 0.6~1.4). */
    val setDrop: Double = rng.u(0.6, 1.4)

    // ── 숨은 근력 ──
    private val overall: Double = rng.logn(StrengthNorms.spread(trueLevel))
    val bench0: Double = StrengthNorms.benchPerBw(sex, trueLevel) * StrengthNorms.bodyScale(sex, bw, heightCm) * StrengthNorms.ageFactor(age) * overall
    val families: Map<Family, FamilyState> = Family.entries.filter { it.strength }.associateWith { f ->
        FamilyState(bench0 * StrengthNorms.familyRatio(f, sex, trueLevel) * rng.logn(0.15))
    }
    /** 성장 반응성(사람마다). */
    val responder: Double = rng.logn(0.35)
    private val exFactor = HashMap<Long, Double>()

    /**
     * 종목 1RM = 계열 근력 × 그 종목의 진짜 비율 × 체육관 기구 배수.
     * 진짜 비율 = 카탈로그 비율(검증 안 된 시작값) × 종목별 전역 오차(σ 8%, 모든 사람 공통) × 개인차(σ 10%).
     * 머신·케이블·원판 머신은 체육관마다 실제 저항이 달라 σ 15%, 보조 머신은 σ 10% 를 더 곱한다.
     */
    fun exerciseFactor(id: Long, p: LoadProfile): Double = exFactor.getOrPut(id) {
        // 부르는 순서와 상관없이 같은 값이 나오게 종목마다 따로 씨앗을 둔다.
        val er = Rng(Rng.mix(personSeed, id))
        val slugBias = if (p.ratio == 1.0 && p.role == Role.MAIN) 1.0 else Rng(Rng.ofString(GLOBAL_BIAS_SEED, p.slug)).logn(0.08)
        val machine = when {
            p.loadUnit == LoadUnit.ASSIST -> er.logn(0.10)
            p.loadUnit == LoadUnit.STACK || p.ladder == LadderKind.PLATE -> er.logn(0.15)
            else -> 1.0
        }
        slugBias * er.logn(0.10) * machine
    }

    // ── 맨몸·시간 능력 ──
    val pushCap: Double = (if (sex == Sex.MALE) 14.0 else 5.0) * (1.0 + 0.6 * trueLevel.ordinal) * rng.logn(0.45)
    val squatCap: Double = (if (sex == Sex.MALE) 30.0 else 25.0) * (1.0 + 0.4 * trueLevel.ordinal) * rng.logn(0.35)
    val pullCap: Double = (if (sex == Sex.MALE) 4.0 else 0.8) * (1.0 + 1.0 * trueLevel.ordinal) * rng.logn(0.6)
    val coreCap: Double = 22.0 * (1.0 + 0.3 * trueLevel.ordinal) * rng.logn(0.35)
    val holdCap: Double = 45.0 * (1.0 + 0.3 * trueLevel.ordinal) * rng.logn(0.4)

    // ── 행동 성향 ──
    /** 피드백 칩을 누를 확률. */
    val feedbackProb: Double = if (oldApp) 0.0 else when (kind) {
        Kind.DILIGENT -> 0.97
        Kind.QUIET, Kind.EDITOR, Kind.FAKE_TAPPER, Kind.HONEST_OLD_APP -> 0.0
        Kind.ERRATIC -> 0.30
        Kind.RETURNER -> 0.70
        Kind.OVERCONFIDENT -> 0.60
    }
    val answersFirstSet: Double = if (oldApp) 0.0 else when (kind) {
        Kind.DILIGENT -> 1.0
        Kind.RETURNER, Kind.OVERCONFIDENT -> 0.8
        Kind.ERRATIC -> 0.4
        else -> 0.0
    }
    val wrongPress: Double = if (kind == Kind.DILIGENT) 0.15 else 0.08
    /** 쉬움으로 느끼는 여유 횟수 기준과 여유 횟수 지각 편향(초보는 여유를 적게 느끼는 경향). */
    val easyThreshold: Double = rng.u(3.5, 5.0)
    val rirBias: Double = rng.normal(-0.5, 0.7)
    /** 목표를 쉽게 넘기면 더 하는 사람(20%). */
    val extraReps: Int = if (rng.chance(0.20)) 2 + rng.int(4) else 0
    /** 못 채울 때 실패 직전에서 멈추는 횟수(0~1). */
    val stopShort: Int = if (rng.chance(0.5)) 1 else 0
    /** 수정형이 고르는 무게의 개인 편향. */
    val editorBias: Double = rng.normal(0.0, 0.04)
    /** 끝에 한꺼번에 체크하는 버릇(구버전 앱 사용자 일부). */
    val batchChecker: Boolean = oldApp && rng.chance(0.25)
    /** 세션에 나올 확률(꾸준함). */
    val adherence: Double = when (kind) { Kind.ERRATIC -> 0.70; Kind.DILIGENT -> rng.u(0.85, 1.0); else -> rng.u(0.70, 0.97) }
    /** 복귀형의 쉬는 길이(일). */
    val returnerBreakDays: Int = if (rng.chance(0.6)) 42 else 112

    // ── 신고 ──
    val reported: Reported = run {
        val giveAge = rng.chance(0.9)
        val giveH = rng.chance(0.95)
        val giveW = rng.chance(0.97)
        val onboarding = rng.chance(0.5)
        Reported(
            sex = sex, age = if (giveAge) age else null, weightKg = if (giveW) bw else null, heightCm = if (giveH) heightCm else null,
            level = reportedLevel, goal = goal,
            pushupMax = if (onboarding) max(0, (pushCap * rng.logn(0.25)).roundToInt()) else null,
            squatMax = if (onboarding) max(0, (squatCap * rng.logn(0.25)).roundToInt()) else null,
            locale = rng.weighted(listOf("ko" to 0.6, "en" to 0.25, "ja" to 0.15)),
        )
    }

    // ── 플랜 ──
    val plan: PlanSnapshot = Plans.build(this)

    companion object {
        const val GLOBAL_BIAS_SEED = 0x5EED_B1A5L
    }
}

/** 장비·주당 일수에 맞춘 플랜. 종목 고르기는 무작위(같은 계열 안에서). */
object Plans {
    private fun id(slug: String) = Kit.id(slug)

    /** 계열별 후보(헬스장). 앞쪽이 대표 종목. */
    val GYM: Map<String, List<String>> = mapOf(
        "SQUAT_MAIN" to listOf("barbell-full-squat", "barbell-full-squat", "leg-press-machine-normal-stance", "hack-squat-machine", "smith-machine-squat", "dumbbell-goblet-squat"),
        "HINGE_MAIN" to listOf("barbell-deadlift", "barbell-romanian-deadlift", "dumbbell-romanian-deadlift", "barbell-hip-thrust"),
        "PUSH_H" to listOf("barbell-bench-press", "barbell-bench-press", "dumbbell-bench-press", "chest-press-machine", "smith-machine-bench-press"),
        "PUSH_H2" to listOf("dumbbell-incline-bench-press", "barbell-incline-bench-press", "chest-press-machine", "dumbbell-bench-press"),
        "PUSH_V" to listOf("barbell-standing-military-press", "dumbbell-seated-shoulder-press", "shoulder-press-machine", "dumbbell-standing-overhead-press"),
        "PULL_H" to listOf("barbell-bent-over-row-pronated-grip", "cable-seated-row", "seated-row-machine", "dumbbell-one-arm-row-rack-support", "dumbbell-bent-over-row"),
        "PULL_V" to listOf("cable-pulldown", "cable-bar-lateral-pulldown", "assisted-pull-up", "cable-close-grip-front-lat-pulldown"),
        "SQUAT_ACC" to listOf("leg-press-machine-normal-stance", "dumbbell-split-squat", "dumbbell-lunge", "dumbbell-goblet-squat"),
        "KNEE_FLEX" to listOf("lying-leg-curl-machine", "seated-leg-curl-machine"),
        "KNEE_EXT" to listOf("leg-extension-machine"),
        "CALF" to listOf("standing-calf-raise-machine", "seated-calf-machine"),
        "DELT" to listOf("lateral-raises-dumbbell", "cable-lateral-raises", "machine-lateral-raise", "dumbbell-reverse-fly"),
        "BICEPS" to listOf("dumbbell-curls", "ez-barbell-curl", "biceps-curl-cable", "dumbbell-hammer-curl"),
        "TRICEPS" to listOf("cable-pushdown", "cable-triceps-rope-pushdown", "cable-overhead-extension-rope", "dumbbell-lying-triceps-extension"),
        "FLY" to listOf("dumbbell-fly-flat-bench", "pec-deck-fly-machine", "cable-middle-fly"),
        "CORE" to listOf("plank-on-elbows", "cable-crunch", "abdominal-crunches", "hanging-knee-raises", "dead-bug"),
    )

    val HOME: Map<String, List<String>> = mapOf(
        "SQUAT_MAIN" to listOf("dumbbell-goblet-squat", "dumbbell-front-squat"),
        "HINGE_MAIN" to listOf("dumbbell-romanian-deadlift", "dumbbell-hip-thrust"),
        "PUSH_H" to listOf("dumbbell-bench-press", "push-ups-bodyweight"),
        "PUSH_H2" to listOf("dumbbell-incline-bench-press", "dumbbell-bench-press"),
        "PUSH_V" to listOf("dumbbell-seated-shoulder-press", "dumbbell-standing-overhead-press"),
        "PULL_H" to listOf("dumbbell-one-arm-row-rack-support", "dumbbell-bent-over-row", "dumbbell-incline-row"),
        "PULL_V" to listOf("dumbbell-one-arm-row-rack-support", "dumbbell-bent-over-row"),
        "SQUAT_ACC" to listOf("dumbbell-split-squat", "dumbbell-lunge"),
        "KNEE_FLEX" to listOf("dumbbell-romanian-deadlift"),
        "KNEE_EXT" to listOf("dumbbell-split-squat"),
        "CALF" to listOf("dumbbell-standing-calf-raise"),
        "DELT" to listOf("lateral-raises-dumbbell", "dumbbell-reverse-fly"),
        "BICEPS" to listOf("dumbbell-curls", "dumbbell-hammer-curl"),
        "TRICEPS" to listOf("dumbbell-lying-triceps-extension", "dumbbell-standing-triceps-extension"),
        "FLY" to listOf("dumbbell-fly-flat-bench"),
        "CORE" to listOf("plank-on-elbows", "dead-bug", "abdominal-crunches"),
    )

    val BODY: Map<String, List<String>> = mapOf(
        "SQUAT_MAIN" to listOf("bodyweight-squat", "bodyweight-rear-lunge", "bulgarian-split-squat"),
        "HINGE_MAIN" to listOf("bodyweight-glute-bridge"),
        "PUSH_H" to listOf("push-ups-bodyweight", "knee-push-up"),
        "PUSH_H2" to listOf("push-ups-bodyweight"),
        "PUSH_V" to listOf("push-ups-bodyweight"),
        "PULL_H" to listOf("inverted-row", "standing-y-raise"),
        "PULL_V" to listOf("pull-up-normal-grip", "chin-up-isometric-and-negative"),
        "SQUAT_ACC" to listOf("bodyweight-rear-lunge", "bulgarian-split-squat"),
        "KNEE_FLEX" to listOf("bodyweight-glute-bridge"),
        "KNEE_EXT" to listOf("bodyweight-squat"),
        "CALF" to listOf("abdominal-crunches"),
        "DELT" to listOf("standing-y-raise"),
        "BICEPS" to listOf("inverted-row"),
        "TRICEPS" to listOf("knee-push-up"),
        "FLY" to listOf("push-ups-bodyweight"),
        "CORE" to listOf("plank-on-elbows", "dead-bug", "abdominal-crunches"),
    )

    private val FULL_A = listOf("SQUAT_MAIN", "PUSH_H", "PULL_H", "HINGE_MAIN", "DELT", "CORE", "TRICEPS")
    private val FULL_B = listOf("HINGE_MAIN", "PUSH_V", "PULL_V", "SQUAT_ACC", "BICEPS", "CORE", "FLY")
    private val UPPER_A = listOf("PUSH_H", "PULL_H", "PUSH_V", "PULL_V", "DELT", "TRICEPS", "BICEPS")
    private val LOWER_A = listOf("SQUAT_MAIN", "HINGE_MAIN", "SQUAT_ACC", "KNEE_FLEX", "CALF", "CORE", "KNEE_EXT")
    private val UPPER_B = listOf("PUSH_H2", "PULL_V", "PUSH_V", "PULL_H", "FLY", "BICEPS", "TRICEPS")
    private val LOWER_B = listOf("HINGE_MAIN", "SQUAT_ACC", "KNEE_EXT", "KNEE_FLEX", "CALF", "CORE", "SQUAT_MAIN")

    fun pool(p: Person): Map<String, List<String>> = when {
        p.gym.fullGym -> GYM
        p.gym.has(LadderKind.DUMBBELL) -> HOME
        else -> BODY
    }

    /** 그 사람의 장비로 할 수 있는 종목인가. */
    fun doable(p: Person, slug: String): Boolean {
        val lp = Kit.profileOf(slug)
        if (!lp.weighted) {
            if (lp.bwLadder?.name == "PULL_BAR" || slug.startsWith("pull-up") || slug.startsWith("chin-up") || slug == "hanging-knee-raises") return p.gym.pullupBar
            return true
        }
        return lp.ladder != null && p.gym.has(lp.ladder!!)
    }

    fun build(p: Person): PlanSnapshot {
        val pool = pool(p)
        val perDay = when (p.sessionMinutes) { 30 -> 4; 45 -> 5; 60 -> 6; else -> 7 }
        val upperLower = p.weeklyDays >= 4
        val layouts: List<Pair<String, List<String>>> = if (upperLower)
            listOf("UPPER" to UPPER_A, "LOWER" to LOWER_A, "UPPER" to UPPER_B, "LOWER" to LOWER_B)
        else listOf("FULL_BODY" to FULL_A, "FULL_BODY" to FULL_B)
        val days = layouts.mapIndexed { i, (type, slots) ->
            val chosen = LinkedHashSet<String>()
            for (slot in slots) {
                if (chosen.size >= perDay) break
                val cands = pool.getValue(slot).filter { doable(p, it) && it !in chosen }
                if (cands.isEmpty()) continue
                // 대표 종목을 조금 더 자주(앞쪽 가중)
                val pickIdx = min(cands.size - 1, (p.rng.u().let { it * it } * cands.size).toInt())
                chosen += cands[pickIdx]
            }
            PlanDay(i + 1, "Day ${i + 1}", type, chosen.mapIndexed { j, s -> PlanExercise(id(s), j + 1, sets = 3) })
        }
        return PlanSnapshot(planId = 1000L + p.index, days = days)
    }

    /** 같은 계열의 다른 종목(교체·추가용), 그 사람이 할 수 있는 것만. */
    fun alternatives(p: Person, slug: String): List<String> {
        val f = Kit.profileOf(slug).family
        val all = (GYM.values + HOME.values + BODY.values).flatten().distinct()
        return all.filter { it != slug && doable(p, it) && Kit.profileOf(it).family == f && Kit.profileOf(it).weighted == Kit.profileOf(slug).weighted }
    }

    /** 추가할 만한 종목(무게 있는 것). */
    fun extras(p: Person): List<String> = pool(p).values.flatten().distinct().filter { doable(p, it) && Kit.profileOf(it).weighted }
}
