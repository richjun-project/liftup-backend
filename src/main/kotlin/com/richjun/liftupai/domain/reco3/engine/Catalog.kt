package com.richjun.liftupai.domain.reco3.engine

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

/**
 * 종목 속성 사전. 플랜용 종목은 exercise-load.json 에 직접 적혀 있고(사람이 검토),
 * 그 밖의 종목은 [AutoLoad] 가 movement_pattern·equipment 로 정한다. 어떤 종목이든 반드시 풀린다.
 */
class LoadCatalog(profiles: Collection<LoadProfile>) {
    private val explicit: Map<String, LoadProfile> = profiles.associateBy { it.slug }

    fun resolve(ref: ExerciseRef): LoadProfile = explicit[ref.slug] ?: AutoLoad.derive(ref)

    fun explicit(slug: String): LoadProfile? = explicit[slug]

    fun explicitSlugs(): Set<String> = explicit.keys

    /** 맨몸 단계 계열의 종목을 쉬운 순서로. */
    fun bwSteps(ladder: BwLadder): List<LoadProfile> =
        explicit.values.filter { it.bwLadder == ladder && it.bwRank != null }
            .sortedWith(compareBy({ it.bwRank }, { it.slug }))

    companion object {
        /** exercise-load.json 본문을 읽는다. 배열이거나 {"exercises": [...]} 형태. */
        fun fromJson(json: String): LoadCatalog {
            val root = ObjectMapper().readTree(json)
            val arr: JsonNode = if (root.isArray) root else root.get("exercises")
                ?: throw IllegalArgumentException("exercise-load.json: 'exercises' 가 없습니다")
            val out = ArrayList<LoadProfile>(arr.size())
            for (n in arr) {
                val slug = n.get("slug")?.asText() ?: throw IllegalArgumentException("slug 없는 항목")
                fun text(k: String) = n.get(k)?.takeIf { !it.isNull }?.asText()
                val unit = LoadUnit.valueOf(text("loadUnit") ?: throw IllegalArgumentException("$slug: loadUnit"))
                val profile = LoadProfile(
                    slug = slug,
                    family = Family.valueOf(text("family") ?: throw IllegalArgumentException("$slug: family")),
                    loadUnit = unit,
                    role = Role.valueOf(text("role") ?: throw IllegalArgumentException("$slug: role")),
                    ratio = n.get("ratio")?.takeIf { it.isNumber }?.asDouble(),
                    ladder = text("ladder")?.let { LadderKind.valueOf(it) },
                    bwLadder = text("bwLadder")?.let { BwLadder.valueOf(it) },
                    bwRank = n.get("bwRank")?.takeIf { it.isNumber }?.asInt(),
                    contributes = n.get("contributes")?.asBoolean() ?: true,
                    explicit = true,
                )
                if (profile.weighted) {
                    require(profile.ratio != null && profile.ratio > 0) { "$slug: 무게 있는 종목은 ratio 가 필요합니다" }
                    require(profile.ladder != null) { "$slug: 무게 있는 종목은 ladder 가 필요합니다" }
                }
                out += profile
            }
            return LoadCatalog(out)
        }
    }
}

/**
 * 플랜 밖 종목의 속성을 movement_pattern·equipment·slug 로 정한다(DESIGN 13장 3번).
 * 값은 exercise-load.json 의 같은 계열·같은 기구 종목과 어긋나지 않게 맞췄다.
 * 자동으로 정한 종목은 비율이 덜 확실하므로, 표준 복합·고립 동작이 아니면 계열 추정에 보태지 않는다.
 */
object AutoLoad {
    private val CORE_PATTERNS = setOf("CRUNCH", "PLANK", "LEG_RAISE", "ROTATION", "ROLLOUT")
    private val ISOLATION_PATTERNS = setOf(
        "FLY", "LATERAL_RAISE", "FRONT_RAISE", "REAR_DELT", "FACE_PULL", "BICEP_CURL_BARBELL", "BICEP_CURL_DUMBBELL",
        "BICEP_CURL_CABLE", "TRICEP_PUSHDOWN", "TRICEP_OVERHEAD", "TRICEP_LYING", "LEG_EXTENSION", "LEG_CURL", "CALF", "SHRUG",
    )
    private val LIGHT_BAR_PATTERNS = setOf(
        "BICEP_CURL_BARBELL", "BICEP_CURL_CABLE", "TRICEP_OVERHEAD", "TRICEP_LYING", "TRICEP_PUSHDOWN",
        "FRONT_RAISE", "REAR_DELT", "UPRIGHT_ROW", "LATERAL_RAISE",
    )
    private val NON_CONTRIBUTING_PATTERNS = setOf(
        "OTHER", "CLEAN", "SNATCH", "COMPOUND_COMPLEX", "CARRY", "PLYOMETRIC", "SHRUG", "UPRIGHT_ROW", "HIP_HINGE",
        "CRUNCH", "ROTATION", "ROLLOUT", "LEG_RAISE", "FACE_PULL", "DIPS", "PLANK",
    )
    private val DYNAMIC_PLANK = listOf("jack", "tuck", "tap", "reach", "knee-drive", "raise", "saw", "hip-lift", "spider")
    private val HOLD_HINTS = listOf("-hold", "holds", "wall-sit", "dead-hang", "l-sit")

    fun derive(ref: ExerciseRef): LoadProfile {
        val p = ref.movementPattern.uppercase()
        val eq = ref.equipment.uppercase()
        val s = ref.slug.lowercase()
        val cat = ref.category?.uppercase()
        fun has(vararg k: String) = k.any { s.contains(it) }

        var family = familyOf(p, cat, s)
        if (has("calf-raise", "calve-raise", "calf-press")) family = Family.CALF

        // ── 단위와 무게 칸 ──
        val timeBased = p == "STRETCHING" || p == "CARDIO" || p == "CARRY" ||
            (p == "PLANK" && DYNAMIC_PLANK.none { s.contains(it) }) ||
            // "2-sec-hold" 는 반복마다 잠깐 멈추는 동작이지 버티기가 아니다.
            (HOLD_HINTS.any { s.contains(it) } && !s.contains("sec-hold"))
        var unit: LoadUnit
        var ladder: LadderKind?
        when (eq) {
            "BARBELL" -> {
                unit = LoadUnit.TOTAL
                ladder = if (has("ez-", "ez_") || p in LIGHT_BAR_PATTERNS) LadderKind.EZ_BAR else LadderKind.BARBELL
            }
            "DUMBBELL" -> { unit = if (has("goblet", "pullover")) LoadUnit.TOTAL else LoadUnit.PER_HAND; ladder = LadderKind.DUMBBELL }
            "KETTLEBELL" -> {
                unit = if (has("goblet", "swing", "deadlift", "single", "turkish", "halo")) LoadUnit.TOTAL else LoadUnit.PER_HAND
                ladder = LadderKind.KETTLEBELL
            }
            "CABLE" -> { unit = LoadUnit.STACK; ladder = LadderKind.STACK }
            "MACHINE" -> when {
                has("assisted") && !has("on-a-bench") && (p == "PULLUP_CHINUP" || p == "DIPS") -> { unit = LoadUnit.ASSIST; ladder = LadderKind.ASSIST }
                // "45-degree" 는 맨몸 백 익스텐션이다 — 45도 레그프레스(무게 종목)는 아니다.
                has("inverted-row", "hyperextension", "back-extension", "glute-ham", "on-a-bench") ||
                    (has("45-degree") && p != "LEG_PRESS" && !has("leg-press")) -> { unit = LoadUnit.NONE; ladder = null }
                has("smith") -> { unit = LoadUnit.TOTAL; ladder = LadderKind.PLATE }
                p == "LEG_PRESS" || has("hack-squat", "plate-loaded", "hammer-strength", "t-bar") -> { unit = LoadUnit.STACK; ladder = LadderKind.PLATE }
                else -> { unit = LoadUnit.STACK; ladder = LadderKind.STACK }
            }
            else -> when { // BODYWEIGHT, RESISTANCE_BAND, OTHER
                eq == "OTHER" && has("svend-press", "with-plate") -> { unit = LoadUnit.TOTAL; ladder = LadderKind.PLATE }
                eq == "OTHER" && has("with-bar") -> { unit = LoadUnit.TOTAL; ladder = LadderKind.EZ_BAR }
                else -> { unit = LoadUnit.NONE; ladder = null }
            }
        }
        if (timeBased) { unit = LoadUnit.TIME; ladder = null }
        if (!family.strength) { // 유산소·스트레칭·플라이오는 무게를 처방하지 않는다
            if (unit != LoadUnit.TIME) unit = LoadUnit.NONE
            ladder = null
        }
        // 검사 규칙과 같은 불변 조건: 바벨은 항상 총 무게, 덤벨은 고블릿만 빼고 한 손.
        if (eq == "BARBELL" && unit != LoadUnit.TOTAL) {
            unit = LoadUnit.TOTAL; ladder = LadderKind.BARBELL
            if (!family.strength) family = Family.SQUAT
        }

        val weighted = unit != LoadUnit.NONE && unit != LoadUnit.TIME
        val role = when {
            !family.strength -> Role.CARDIO
            family == Family.CORE || p in CORE_PATTERNS -> Role.CORE
            p in ISOLATION_PATTERNS || family in setOf(Family.CHEST_FLY, Family.DELT_RAISE, Family.BICEPS, Family.TRICEPS, Family.KNEE_EXT, Family.KNEE_FLEX, Family.CALF) -> Role.ISOLATION
            else -> Role.ACCESSORY
        }
        val ratio = if (weighted) ratioOf(family, p, eq, unit, s) else null
        return LoadProfile(
            slug = ref.slug, family = family, loadUnit = unit, role = role, ratio = ratio, ladder = if (weighted) ladder else null,
            contributes = weighted && p !in NON_CONTRIBUTING_PATTERNS && !(p == "GLUTE_FOCUSED" && eq != "BARBELL") && !has("calf-raise-on", "calf-raise-leg-press"),
            explicit = false,
        )
    }

    private fun familyOf(p: String, cat: String?, s: String): Family {
        fun has(vararg k: String) = k.any { s.contains(it) }
        return when {
            p.startsWith("HORIZONTAL_PRESS") || p.startsWith("INCLINE_PRESS") || p == "DECLINE_PRESS" || p == "PUSHUP" || p == "DIPS" -> Family.PUSH_H
            p.startsWith("VERTICAL_PRESS") || p == "UPRIGHT_ROW" || p == "COMPOUND_COMPLEX" -> Family.PUSH_V
            p == "LAT_PULLDOWN" || p == "PULLUP_CHINUP" -> Family.PULL_V
            p == "BARBELL_ROW" || p == "DUMBBELL_ROW" || p == "CABLE_ROW" || p == "INVERTED_ROW" || p == "SHRUG" -> Family.PULL_H
            p == "SQUAT" || p == "LEG_PRESS" || p == "LUNGE" -> Family.SQUAT
            p == "DEADLIFT" || p == "HIP_HINGE" || p == "GLUTE_FOCUSED" || p == "CLEAN" || p == "SNATCH" -> Family.HINGE
            p == "FLY" -> Family.CHEST_FLY
            p == "LATERAL_RAISE" || p == "FRONT_RAISE" || p == "REAR_DELT" || p == "FACE_PULL" -> Family.DELT_RAISE
            p.startsWith("BICEP_CURL") -> Family.BICEPS
            p.startsWith("TRICEP_") -> Family.TRICEPS
            p == "LEG_EXTENSION" -> Family.KNEE_EXT
            p == "LEG_CURL" -> Family.KNEE_FLEX
            p == "CALF" -> Family.CALF
            p == "CRUNCH" || p == "PLANK" || p == "LEG_RAISE" || p == "ROTATION" || p == "ROLLOUT" || p == "CARRY" -> Family.CORE
            p == "STRETCHING" -> Family.MOBILITY
            p == "CARDIO" || p == "PLYOMETRIC" -> Family.CONDITIONING
            else -> when (cat) { // OTHER: 분류와 이름으로
                "CHEST" -> if (has("fly", "crossover", "breeding", "raise")) Family.CHEST_FLY else Family.PUSH_H
                "SHOULDERS" -> if (has("press")) Family.PUSH_V else Family.DELT_RAISE
                "BACK" -> when {
                    has("press", "jerk") -> Family.PUSH_V
                    has("pullover", "pull-over", "pull-down", "pulldown", "rear-drive", "muscle-up") -> Family.PULL_V
                    has("raise", "iron-cross", "around-the-world", "pull-apart", "adduction") -> Family.DELT_RAISE
                    has("rack-pull", "superman", "side-bend") -> Family.HINGE
                    else -> Family.PULL_H
                }
                "LEGS" -> when {
                    has("push-press", "jerk", "thruster", "cluster") -> Family.PUSH_V
                    has("glute", "hip", "abduction", "clam", "kick", "hydrant") && !has("adductor") -> Family.HINGE
                    else -> Family.SQUAT
                }
                "ARMS" -> when {
                    has("tricep", "pressdown", "tate", "dip") -> Family.TRICEPS
                    has("crossover", "high-to-low") -> Family.CHEST_FLY
                    else -> Family.BICEPS
                }
                "CORE" -> Family.CORE
                else -> Family.CONDITIONING
            }
        }
    }

    /** 계열 기준 종목 대비 비율. exercise-load.json 의 같은 기구 값과 같게 둔다. */
    private fun ratioOf(f: Family, p: String, eq: String, unit: LoadUnit, s: String): Double {
        fun has(vararg k: String) = k.any { s.contains(it) }
        val single = has("one-arm", "single-arm", "one-hand", "single-leg", "one-leg")
        val free = eq == "BARBELL" || (eq == "OTHER" && unit == LoadUnit.TOTAL)
        val hand = unit == LoadUnit.PER_HAND
        val r: Double = when (f) {
            Family.PUSH_H -> when {
                p == "DIPS" -> if (unit == LoadUnit.ASSIST) 1.20 else 1.10
                has("svend") -> 0.25
                p.startsWith("INCLINE") || has("incline") -> if (hand) 0.34 else if (free) 0.82 else 0.85
                p == "DECLINE_PRESS" || has("decline") -> if (hand) 0.42 else 1.05
                hand -> 0.40
                free -> if (has("close-grip")) 0.90 else 1.00
                eq == "CABLE" -> 0.50
                has("smith") -> 0.95
                else -> 1.00
            }
            Family.PUSH_V -> when {
                p == "UPRIGHT_ROW" -> if (hand) 0.30 else 0.70
                p == "COMPOUND_COMPLEX" -> 0.30
                has("push-press", "jerk", "thruster", "cluster") -> if (hand) 0.44 else if (eq == "KETTLEBELL") 0.44 else 1.10
                has("with-plate") -> 0.35
                hand -> 0.40
                eq == "KETTLEBELL" -> 0.40
                free -> 1.00
                eq == "CABLE" -> 0.45
                has("smith") -> 0.95
                else -> 1.05
            }
            Family.PULL_V -> when {
                unit == LoadUnit.ASSIST -> 1.00
                has("straight-arm", "pullover", "pull-over", "rear-drive", "straight-bar") -> if (hand) 0.30 else 0.40
                else -> 1.00
            }
            Family.PULL_H -> when {
                p == "SHRUG" -> if (hand) 0.55 else 1.30
                hand -> if (single) 0.50 else 0.42
                free -> 1.00
                else -> 1.05
            }
            Family.SQUAT -> when {
                p == "LEG_PRESS" -> if (single) 1.00 else 2.00
                has("adductor", "abductor") -> 0.45
                has("step-up") -> if (hand) 0.16 else 0.45
                p == "LUNGE" -> if (hand || eq == "KETTLEBELL") 0.20 else if (has("smith")) 0.50 else 0.55
                p == "PLYOMETRIC" -> if (hand) 0.10 else 0.40
                has("goblet") -> 0.35
                hand || eq == "KETTLEBELL" -> if (has("front")) 0.22 else 0.25
                has("hack") -> 1.20
                has("smith") -> 0.95
                free -> when { has("front") -> 0.82; has("overhead") -> 0.55; has("zercher") -> 0.80; else -> 1.00 }
                else -> 1.00
            }
            Family.HINGE -> when {
                p == "CLEAN" -> if (hand) 0.14 else if (eq == "KETTLEBELL") 0.25 else 0.55
                p == "SNATCH" -> if (hand) 0.12 else 0.45
                p == "GLUTE_FOCUSED" -> when { hand || eq == "KETTLEBELL" -> 0.30; free -> 1.00; has("hip-thrust") -> 1.00; eq == "CABLE" -> 0.20; else -> 0.25 }
                p == "HIP_HINGE" -> when { hand -> 0.25; eq == "KETTLEBELL" -> 0.25; free -> 0.45; eq == "CABLE" -> 0.40; else -> 0.50 }
                has("rack-pull") -> 1.10
                has("superman", "side-bend") -> if (hand) 0.25 else 0.45
                hand -> 0.30
                eq == "KETTLEBELL" -> if (unit == LoadUnit.TOTAL) 0.45 else 0.30
                has("romanian", "rdl") -> if (free) 0.75 else 0.70
                has("stiff", "straight-leg") -> 0.70
                free -> 1.00
                else -> 0.70
            }
            Family.CHEST_FLY -> when { hand -> if (has("incline")) 0.90 else 1.00; eq == "MACHINE" -> 3.20; else -> 1.00 }
            Family.DELT_RAISE -> when {
                p == "FACE_PULL" -> if (hand) 0.90 else 3.00
                p == "REAR_DELT" -> when { hand -> 0.80; eq == "MACHINE" -> 2.80; free -> 2.00; else -> 0.80 }
                p == "FRONT_RAISE" -> when { hand -> 1.00; free -> 2.20; else -> 1.50 }
                hand -> if (has("seated")) 0.95 else 1.00
                eq == "MACHINE" -> 3.00
                free -> 2.00
                else -> 0.90
            }
            Family.BICEPS -> when {
                hand -> when { has("hammer") -> 0.45; has("incline") -> 0.36; has("concentration") -> 0.40; else -> 0.42 }
                has("reverse") -> 0.70
                has("preacher") -> if (eq == "CABLE") 0.90 else if (eq == "MACHINE") 1.00 else 0.85
                else -> 1.00
            }
            Family.TRICEPS -> when {
                p == "TRICEP_PUSHDOWN" -> when { hand -> 0.22; has("reverse") -> 0.75; has("rope") -> 0.90; else -> 1.00 }
                p == "TRICEP_LYING" -> when { hand -> 0.28; free -> 0.75; else -> 0.70 }
                hand -> if (single || has("kickback")) 0.22 else 0.50
                free -> 0.70
                eq == "MACHINE" -> 1.00
                else -> 0.75
            }
            Family.KNEE_EXT -> if (single) 0.50 else 1.00
            Family.KNEE_FLEX -> when { single -> 0.50; eq == "CABLE" -> 0.40; has("seated") -> 1.05; else -> 1.00 }
            Family.CALF -> when { hand -> 0.30; has("seated", "on-knee") -> 0.60; has("leg-press") -> 1.50; has("smith") || free -> 0.90; else -> 1.00 }
            Family.CORE -> when {
                p == "ROLLOUT" -> 1.50
                hand || eq == "KETTLEBELL" -> if (p == "LEG_RAISE") 0.20 else 0.35
                free -> if (p == "ROTATION") 0.80 else 1.20
                p == "ROTATION" || has("chop", "twist") -> 0.50
                eq == "CABLE" && p == "OTHER" -> 0.80
                else -> 1.00
            }
            Family.CONDITIONING, Family.MOBILITY -> 1.00
        }
        // 한 팔·한 다리로 하는 케이블·머신은 양쪽 기준 비율의 절반이다(원암 케이블 로우가 두 팔 시티드 로우 무게로 나가던 것).
        // 덤벨(한 손 표기)과 이미 한쪽으로 따진 계열(레그 익스텐션·컬, 레그프레스, 레이즈)은 위에서 다룬다.
        val oneSideMachine = single && !hand && !free && (eq == "CABLE" || eq == "MACHINE") &&
            f in setOf(Family.PUSH_H, Family.PUSH_V, Family.PULL_V, Family.PULL_H, Family.BICEPS, Family.TRICEPS, Family.CALF, Family.CHEST_FLY)
        return if (oneSideMachine) r * 0.5 else r
    }
}
