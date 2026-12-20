package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.workout.entity.PlanSourceType
import com.richjun.liftupai.domain.workout.entity.UserWorkoutPlan
import com.richjun.liftupai.domain.workout.util.WorkoutLocalization

/**
 * 플랜 Day 이름의 사용자 언어 표기. 프리셋 템플릿에서 만든 플랜은 sourceId(템플릿 코드)로 번들 이름을 다시 찾고,
 * AI·직접 만든 플랜은 저장된 이름을 그대로 쓴다. 하루 상세·대시보드(v2)와 추천 v3 가 같은 이름을 쓰게 한 곳에 둔다.
 *
 * 템플릿 Day 이름은 그 날의 주 종목을 부른다("하체 스쿼트·레그프레스", "Full Body Basics (Deadlift & Incline)").
 * 부상·장비·초보 규칙이나 코치 교체로 그 주 종목이 빠진 날에 원래 이름을 그대로 쓰면 이름이 거짓말이 된다 —
 * 2026-12-20 운영: 활성 템플릿 플랜 72개 중 37개에 그런 날이 있었다(494 '하체 스쿼트·레그프레스'에 스쿼트 없음,
 * 초보는 데드리프트가 늘 빠져 '데드리프트·인클라인' 날이 늘 어긋남, 561 '맨몸 전신 A (스쿼트·밀기)'에 스쿼트 없음).
 * 2.0.5 결과 화면(결제 화면 바로 앞)이 적용될 Day 목록을 보여 주면서 이 어긋남이 첫 화면에 드러났다.
 * 그래서 종목 목록을 넘겨받으면, 템플릿 그 날의 복합 운동(이름이 부르는 주 종목)이 하나라도 없을 때 이름에서 종목 부분을 뗀다.
 */
object PlanDayNames {
    fun of(
        plan: UserWorkoutPlan,
        dayNumber: Int,
        fallback: String,
        locale: String,
        /** 이 날에 실제로 들어 있는 종목 slug(첫 세션 규칙으로 줄이기 전 전체). null 이면 이름을 그대로 쓴다 */
        exerciseSlugs: Collection<String>? = null,
    ): String {
        if (plan.sourceType != PlanSourceType.TEMPLATE) return fallback
        val bundle = WorkoutLocalization.maybeMessage("template.${plan.sourceId}.day.$dayNumber.name", locale) ?: return fallback
        return forDay(plan.sourceId, dayNumber, bundle, exerciseSlugs)
    }

    /** 템플릿 [templateCode] 의 [dayNumber] 이름 [name] — 그 날의 주 종목이 [exerciseSlugs] 에 다 있으면 그대로, 아니면 종목 부분을 뗀다 */
    fun forDay(templateCode: String?, dayNumber: Int, name: String, exerciseSlugs: Collection<String>?): String {
        if (templateCode == null || exerciseSlugs == null) return name
        return if (keepsLeadLifts(templateCode, dayNumber, exerciseSlugs)) name else withoutDetail(name)
    }

    /** 템플릿 그 날의 복합 운동이 모두 들어 있나. 모르는 템플릿·Day 면 true(이름을 건드리지 않는다) */
    internal fun keepsLeadLifts(templateCode: String, dayNumber: Int, exerciseSlugs: Collection<String>): Boolean {
        val lead = LEAD_LIFTS[templateCode to dayNumber] ?: return true
        val have = exerciseSlugs.toHashSet()
        return lead.all { it in have }
    }

    /**
     * 이름에서 종목 부분을 뗀다 — 괄호("전신 기초 (스쿼트·벤치)", "全身基礎(スクワット・ベンチ)"), 콜론 뒤("Lower Body: Squat & Leg Press"),
     * 한국어·일본어의 '첫 말 + 가운뎃점 목록'("하체 스쿼트·레그프레스", "下半身 スクワット・レッグプレス").
     * 부위·꼬리표만 든 부분("밀기 가슴·어깨·삼두", "Push: Chest, Shoulders, Triceps (Heavy)", "맨몸 둔근·코어")은 종목이 바뀌어도
     * 맞는 말이라 남긴다 — 다 떼면 "맨몸"·"홈트" 같은 빈 이름이 된다. 남는 게 없으면 원래 이름.
     */
    internal fun withoutDetail(name: String): String {
        var s = PAREN.replace(name) { m -> if (onlyBodyParts(m.groupValues[1])) m.value else "" }.trim()
        val colon = s.indexOfAny(charArrayOf(':', '：'))
        if (colon > 0) {
            if (!onlyBodyParts(s.substring(colon + 1))) s = s.substring(0, colon).trim()
        } else {
            CJK_LIST.matchEntire(s)?.let { m -> if (!onlyBodyParts(m.groupValues[2])) s = m.groupValues[1].trim() }
        }
        return s.ifBlank { name }
    }

    private fun onlyBodyParts(detail: String): Boolean {
        // 남겨 둔 괄호(부위·꼬리표뿐인 것)는 목록 판단에서 뺀다 — "등·이두·후면 (고중량)"
        val items = PAREN.replace(detail, "").split('·', '・', ',', '&', '、').map { it.trim() }.filter { it.isNotEmpty() }
        return items.isNotEmpty() && items.all { it.lowercase() in BODY_PARTS }
    }

    private val PAREN = Regex("""\s*[(（]([^()（）]*)[)）]""")
    /** '첫 말(들) + 공백 + 가운뎃점이 든 목록' — "상체·코어"처럼 공백 없이 붙은 부위 이름은 건드리지 않는다 */
    private val CJK_LIST = Regex("""^(.+?)\s+(\S*[·・].*)$""")

    /** 템플릿 Day 이름에 나오는 부위·꼬리표 낱말(세 언어) — 종목이 바뀌어도 거짓말이 되지 않는 말 */
    private val BODY_PARTS = setOf(
        "가슴", "어깨", "삼두", "이두", "등", "후면", "측면", "둔근", "코어", "종아리", "햄스트링", "상체", "하체", "고중량", "볼륨",
        "胸", "肩", "肩側部", "三頭筋", "二頭筋", "背中", "後部", "お尻", "体幹", "カーフ", "ハムストリングス", "上半身", "下半身", "高重量", "ボリューム",
        "chest", "shoulders", "triceps", "biceps", "back", "rear delts", "side delts", "core", "calves", "hamstrings", "glutes", "heavy", "volume",
    )

    /** 템플릿 코드·Day → 그 날의 복합 운동 slug. 운영 DB 템플릿과 같다(2026-12-20 60개 Day 대조, 차이 0) */
    private val LEAD_LIFTS: Map<Pair<String, Int>, Set<String>> by lazy {
        PresetTemplates.ALL.flatMap { t ->
            t.days.map { d -> (t.code to d.dayNumber) to d.exercises.filter { it.isCompound }.map { it.slug }.toSet() }
        }.toMap()
    }
}
