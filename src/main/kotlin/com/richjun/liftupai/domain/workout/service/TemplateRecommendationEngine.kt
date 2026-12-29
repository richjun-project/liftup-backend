package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.workout.service.new.RecoRules
import com.richjun.liftupai.domain.workout.service.new.SessionFit

/**
 * 온보딩 답변으로 프리셋 템플릿을 고르는 순수 로직 (DB·Spring 비의존).
 *
 * 예전에는 앱이 "weight_loss 가 하나라도 있으면 diet_circuit" 으로 골랐다. 실제 사용자는 목표를 4~5개 고르고,
 * diet_circuit 은 바벨·머신 중심 중급용이라 홈트 초보자에게 그대로 나갔다(2026-10-06 일본 사용자 사고).
 * 여기서는 모든 템플릿을 사람 기준으로 채점한다.
 *
 *  - 경험: 사람의 수준보다 높은 템플릿은 제외(초보·노비스는 초급 템플릿만)
 *  - 일수·시간: 주 운동일수와 회당 시간에 얼마나 맞나
 *  - 장비·부상: TemplatePlanAdapter 로 실제 적용을 시뮬레이션해 원래 운동이 얼마나 살아남나(= 실제 플랜의 품질)
 *  - 목표: 여러 목표의 가중 혼합(weight_loss 는 덮어쓰기가 아니라 한 표)
 *  - 집중 부위: 템플릿이 자연스럽게 그 부위를 다루나 (모자란 볼륨은 적용 시 어댑터가 더한다)
 */
class TemplateRecommendationEngine(
    private val templates: List<RecoTemplate>,
    private val adapter: TemplatePlanAdapter,
) {

    data class RecoDay(
        val dayNumber: Int,
        val workoutType: String,
        val estimatedMinutes: Int,
        val exercises: List<TemplatePlanAdapter.SourceExercise>,
        /** 템플릿에 저장된 Day 이름(번역이 없을 때 쓰는 원문) — 결과 화면 미리보기(preview_days)용 */
        val name: String = "",
    )

    data class RecoTemplate(
        val code: String,
        val targetGoal: String,
        val targetExperience: String,
        val totalDays: Int,
        val sortOrder: Int,
        val days: List<RecoDay>,
    )

    data class RecoProfile(
        val experience: String,
        val goals: List<String>,
        val weeklyDays: Int,
        val sessionDuration: Int,
        /** Equipment enum 이름(BARBELL …). 비어 있으면 제한 없음 */
        val equipment: Set<String>,
        val injuries: Set<String>,
        val focus: List<FocusArea>,
        /** 나이. 미성년·고령이면 이 사람에게 맞지 않는 동작(철봉·폭발적 동작·바벨)을 템플릿에서 걸러 낸다 */
        val age: Int? = null,
    )

    data class Scored(
        val template: RecoTemplate,
        val total: Double,
        /** 장비·부상 필터 후 템플릿 원래 운동이 살아남은 비율(0..1) */
        val survival: Double,
        val skippedForInjury: Int,
        val skippedForEquipment: Int,
        val minExercisesPerDay: Int,
        /** 집중 볼륨을 더하기 전, 템플릿이 이미 담고 있는 집중 부위 운동 수 */
        val naturalFocusHits: Map<FocusArea, Int>,
        val dayGap: Int,
        /** 점수 구성(디버깅·튜닝용): level/days/duration/equipment/gym/goal/focus */
        val breakdown: Map<String, Double> = emptyMap(),
    )

    data class Outcome(
        val best: Scored,
        /** 점수 순(최고 먼저). 경험 수준을 넘는 템플릿은 들어가지 않는다. */
        val ranked: List<Scored>,
        /** 최고 템플릿을 이 사람에게 실제로 적용한 결과(집중 볼륨 포함) */
        val adapted: List<TemplatePlanAdapter.AdaptedDay>,
    )

    fun recommend(profile: RecoProfile): Outcome {
        val personRank = rankOf(profile.experience)
        val eligible = templates.filter { rankOf(it.targetExperience) <= personRank }
            .ifEmpty { templates.filter { rankOf(it.targetExperience) == templates.minOf { t -> rankOf(t.targetExperience) } } }
        val raw = eligible.map { score(it, profile, personRank) }
        // 생존 하한: 원래 종목이 절반도 안 남는 템플릿은 날 이름(밀기·당기기·레그프레스)과 내용이 따로 논다 —
        // 절반 넘게 남는 템플릿이 하나라도 있으면 그 아래로 내린다. 2026-11-16 운영(324, 초보·주 5일·맨몸): 일수 점수(+25)가
        // 장비 생존(30×0.24)을 이겨 헬스장 5일 분할이 뽑혔고, 빈자리를 채운 맨몸 종목으로 '당기기' 날이 런지·크런치가 됐다.
        // 바벨·머신·케이블이 있는 사람은 빈자리가 같은 부위 기구 종목(머신 로우 등)으로 채워져 날이 어긋나지 않으니 걸지 않는다
        // (걸면 머신·케이블만 고른 헬스장 이용자가 맨몸 템플릿으로 밀려난다 — 페르소나 p23·p54·p75·p100 확인).
        // 모든 템플릿이 하한 아래면(밴드만 있는 사람 등) 순위는 그대로다.
        val anyIntact = !hasGymAccess(profile.equipment) && raw.any { it.survival >= SURVIVAL_FLOOR }
        val scored = raw.map {
            if (anyIntact && it.survival < SURVIVAL_FLOOR) {
                it.copy(total = it.total - LOW_SURVIVAL_PENALTY, breakdown = it.breakdown + ("survival" to -LOW_SURVIVAL_PENALTY))
            } else it
        }.sortedWith(compareByDescending<Scored> { it.total }.thenBy { it.template.sortOrder })
        val best = scored.first()
        return Outcome(best, scored, adaptWithFocus(best.template, profile))
    }

    /** 템플릿 하나가 이 사람(장비·부상·나이)에게 원래 종목을 얼마나 남기나(0..1) — 추천 점수의 survival 과 같은 값. 없는 템플릿이면 null */
    fun survivalOf(code: String, profile: RecoProfile): Double? =
        templates.firstOrNull { it.code == code }?.let { score(it, profile, rankOf(profile.experience)).survival }

    /** 템플릿 하나를 이 사람에게 적용한 결과(집중 볼륨 포함). 추천 후 실제 플랜과 같다. */
    fun adaptWithFocus(template: RecoTemplate, profile: RecoProfile): List<TemplatePlanAdapter.AdaptedDay> =
        adapter.adapt(template.days.map { it.toSource() }, context(profile, withFocus = true))

    private fun context(profile: RecoProfile, withFocus: Boolean): TemplatePlanAdapter.Context {
        val level = RecoRules.parseLevel(profile.experience) ?: com.richjun.liftupai.domain.user.entity.ExperienceLevel.BEGINNER
        return TemplatePlanAdapter.Context(
            allowedEquipment = profile.equipment,
            injuries = profile.injuries,
            focus = if (withFocus) profile.focus else emptyList(),
            maxDifficulty = TemplatePlanAdapter.maxDifficultyFor(profile.experience),
            sessionMinutes = profile.sessionDuration,
            suitable = RecoRules.suitability(profile.equipment, level, profile.age),
            level = level,
            age = profile.age,
            repeatCap = TemplatePlanAdapter.repeatCapFor(profile.equipment, profile.injuries),
        )
    }

    private fun RecoDay.computedMinutes(): Int =
        if (exercises.isEmpty()) estimatedMinutes else SessionFit.minutes(exercises.map { TemplatePlanAdapter.slotOf(it, null, null, false) })

    private fun RecoDay.toSource() = TemplatePlanAdapter.SourceDay(dayNumber, workoutType, exercises)

    private fun score(t: RecoTemplate, p: RecoProfile, personRank: Int): Scored {
        // 장비·부상 시뮬레이션(집중 볼륨 전): 원래 운동이 얼마나 살아남고, 빈 날을 채운 뒤 하루 몇 개가 되나
        val adapted = adapter.adapt(t.days.map { it.toSource() }, context(p, withFocus = false))
        val originalTotal = t.days.sumOf { it.exercises.size }.coerceAtLeast(1)
        val kept = adapted.sumOf { d -> d.exercises.count { it.origin == TemplatePlanAdapter.Origin.TEMPLATE } }
        val survival = kept.toDouble() / originalTotal
        val minPerDay = adapted.minOfOrNull { it.exercises.size } ?: 0
        val natural = p.focus.associateWith { area -> adapted.sumOf { d -> d.exercises.count { area.hits(it.exercise) } } }

        val parts = linkedMapOf<String, Double>()
        // 경험: 같은 수준이면 만점. 낮은 수준 템플릿은 안전하지만 자극이 모자라니 단계마다 크게 감점
        parts["level"] = when (personRank - rankOf(t.targetExperience)) {
            0 -> 10.0
            1 -> -6.0
            else -> -14.0
        }
        // 일수: 템플릿이 사람의 가능 일수보다 많으면 못 채우니 더 크게 감점
        val dayGap = t.totalDays - p.weeklyDays
        parts["days"] = when {
            dayGap == 0 -> 25.0
            dayGap == -1 -> 15.0
            dayGap == 1 -> 11.0
            // 2일 모자람은 2일 넘침(-12)과 거의 같게 — 맨몸 중급 3일 템플릿이 수준 점수로 주 5일 사용자에게 뽑혔다(2026-11-14)
            dayGap == -2 -> -10.0
            dayGap == 2 -> -12.0
            else -> -30.0
        }
        // 시간: 회당 시간을 넘기면 감점, 많이 남아도 소폭 감점
        // 템플릿에 적힌 분(예: 50)이 아니라 운동 구성이 실제로 걸리는 시간 — 적힌 분은 실제보다 평균 25% 부풀려져 있었다
        val avgMinutes = t.days.map { it.computedMinutes() }.average()
        val over = avgMinutes - p.sessionDuration
        // 짧은 세션(30분 이하)에 긴 템플릿은 세트·종목이 잘려 나가 별로다 — 더 크게 감점한다
        parts["duration"] = when {
            over > 0 -> -minOf(if (p.sessionDuration <= 30) 24.0 else 14.0, over * if (p.sessionDuration <= 30) 1.4 else 0.6)
            over < -30 -> -minOf(6.0, (-over - 30) * 0.2)
            else -> 0.0
        }
        // 장비·부상: 살아남은 비율이 곧 플랜 품질. 하루가 너무 헐거워지면 추가 감점
        parts["equipment"] = 30.0 * equipmentFit(adapted, kept, originalTotal, survival, p) -
            (adapted.count { it.exercises.size < MIN_COMFORTABLE_PER_DAY }) * 6.0
        // 기구 활용: 바벨·머신·케이블을 쓸 수 있는 사람에게 맨몸·덤벨뿐인 홈트 템플릿은 낭비다(수준이 높을수록 크게).
        // 이름부터 '홈트'라 결과 화면에서 내 답(헬스장 기구)을 무시한 추천으로 읽힌다 — 2026-12-29 한 단계 올림(-6×(1+수준) → -6×(2+수준)):
        // 상급 4일 헬스장 템플릿이 없어 상급·주 4일·머신 사용자가 '맨몸 홈트 상급 상하체'(62.0)를 고급자 5일 분할(60.5)보다 앞에 받았다
        parts["gym"] = if (hasGymAccess(p.equipment) && gymFraction(t) < 0.2) -6.0 * (2 + personRank) else 0.0
        // 덤벨 활용(2026-12-25): 헬스장 기구 없이 덤벨을 고른 사람에게 덤벨을 거의 안 쓰는 템플릿(맨몸 홈트)은 가진 장비를 버린다.
        // 맨몸 템플릿은 무엇이든 살아남아 장비 점수가 만점이라, 이 항이 없으면 집 덤벨 중급 이상은 전원 맨몸 템플릿을 받았다(561·406).
        parts["dumbbell"] = if (!hasGymAccess(p.equipment) && "DUMBBELL" in p.equipment && dumbbellFraction(t) < 0.2) -4.0 * (1 + personRank) else 0.0
        // 목표 혼합
        parts["goal"] = 15.0 * goalFit(t.targetGoal, p.goals)
        // 목표 이름 불일치(2026-12-29): 감량 전용 템플릿은 이름부터 '다이어트'(다이어트 서킷·초급자 다이어트 전신)라, 감량 쪽 목표를
        // 거의 안 고른 사람(벌크업·근력·자세 교정 …)에겐 결과 화면에서 '내 답을 안 들은 추천'으로 읽힌다. 30분이면 근육 템플릿이
        // 시간 감점(최대 -24)을 받아 짧은 다이어트 서킷이 이겼다 — 헬스장 기구 사용자에게 홈트 템플릿을 덜 주게 고치자 늘어난 자리
        if (t.targetGoal.trim().lowercase() == LOSS && p.goals.isNotEmpty() && lossShare(p.goals) < LOSS_LABEL_MIN_SHARE) {
            parts["goalLabel"] = -GOAL_LABEL_PENALTY
        }
        // 집중 부위: 템플릿이 이미 그 부위를 충분히 다루나(우선순위가 높은 부위일수록 가중)
        parts["focus"] = if (p.focus.isEmpty()) 0.0 else {
            val weights = listOf(1.0, 0.7, 0.5)
            val planSize = adapted.sumOf { it.exercises.size }.coerceAtLeast(1)
            // 집중 볼륨을 더한 실제 적용 결과 — 이 템플릿 구조에서 집중 부위 목표 개수를 채울 수 있나(밀기 날이 하루뿐인 하체 템플릿으로는 가슴 집중을 못 채운다)
            val applied = adaptWithFocus(t, p)
            val need = TemplatePlanAdapter.focusTargetPerWeek(applied.size)
            var natNum = 0.0
            var achNum = 0.0
            var den = 0.0
            p.focus.forEachIndexed { i, area ->
                val w = weights.getOrElse(i) { 0.4 }
                // 주간 운동 중 그 부위 비중 — 해당 부위 전용 템플릿(하체·둔근 집중 등)이 전신 템플릿보다 앞서게 한다
                natNum += w * minOf(1.0, (natural[area] ?: 0).toDouble() / planSize / FOCUS_FULL_SHARE)
                val hits = applied.sumOf { d -> d.exercises.count { area.hits(it.exercise) } }
                achNum += w * minOf(1.0, hits.toDouble() / need)
                den += w
            }
            14.0 * (natNum / den) + 8.0 * (achNum / den)
        }
        // 전문화 불일치: 한 부위가 절반 이상을 차지하는 전용 템플릿(하체·둔근 집중 등)인데 그 부위가 사용자의 집중 부위가 아니면 감점.
        // 가슴·팔 집중 사용자에게 하체 전용 템플릿이 점수 근소 차이로 뽑히던 것을 막는다.
        // 템플릿의 전용 부위(하체·둔근 집중 = 하체+둔근) 중 하나라도 집중 부위면 맞는 템플릿이다 — 전엔 '힙업'만 고른 헬스장 이용자에게
        // 적용 결과의 우세 부위(하체)만 보고 감점해 집(홈)판 하체·둔근 집중이 뽑혔다
        val specialty = specialtyOf(t)
        val matchesSpecialty = specialty.any { it in p.focus }
        val adaptedMismatch = p.focus.isNotEmpty() && !matchesSpecialty && run {
            val planSize = adapted.sumOf { it.exercises.size }.coerceAtLeast(1)
            val dominant = FocusArea.values().filter { area ->
                adapted.sumOf { d -> d.exercises.count { area.hits(it.exercise) } }.toDouble() / planSize >= DOMINANT_SHARE
            }
            dominant.isNotEmpty() && dominant.none { it in p.focus }
        }
        // 설계상 전용 템플릿은 집중 부위를 하나도 안 고른 사람(벌크업·근력만)에게도 같은 감점 — 2026-12-28: 예전엔 이 감점이
        // 집중 부위가 있을 때만 걸려 헬스장 초보·주 3일·벌크업이 '하체·둔근 집중'(80점)을 받았다. 초급 전신(78점)은 초보에게
        // 안 맞는 종목 7%가 빠진 만큼 장비 점수가 2점 낮았을 뿐이다. 전 조합(9,216) 중 337개가 이랬고 거의 전부 초보였다.
        // 적용 결과(adapted)로 재면 맨몸 전신 템플릿도 스쿼트·런지·브리지로 하체가 절반을 넘어 같이 밀려나므로, 여기선 원래 구성으로 잰다.
        val designedMismatch = specialty.isNotEmpty() && !matchesSpecialty
        // 설계상 전용 템플릿은 이름부터 '하체·둔근 집중'이라 결과 화면에서 '다이어트'·'홈트'만큼 어긋난다 — 두 배로(2026-12-29).
        // 30분이면 날이 짧은 하체 템플릿의 시간 감점(-3.7)이 초급자 전신(-9.8)보다 작아 -8 로는 0.1점 차로 이겼다(전체 기구·벌크업 초보)
        if (designedMismatch) parts["mismatch"] = -DESIGNED_MISMATCH_PENALTY
        else if (adaptedMismatch) parts["mismatch"] = -MISMATCH_PENALTY
        val total = parts.values.sum()
        return Scored(
            template = t,
            total = total,
            survival = survival,
            skippedForInjury = adapted.sumOf { it.skippedForInjury },
            skippedForEquipment = adapted.sumOf { it.skippedForEquipment },
            minExercisesPerDay = minPerDay,
            naturalFocusHits = natural,
            dayGap = dayGap,
            breakdown = parts,
        )
    }

    /**
     * 장비 점수에 쓰는 '이 템플릿을 내 장비로 얼마나 온전히 하나'. 기본은 원래 종목이 남은 비율(survival).
     *
     * 헬스장 기구(바벨·머신·케이블)를 쓸 수 있는 사람은 헬스장에 있다 — 장비가 없어 빠진 종목은 같은 부위 기구 종목
     * (바벨 스쿼트 → 레그프레스, 바벨 로우 → 시티드 로우)으로 바꿔 하면 되고, 빈자리 채우기도 그날 부위 기구 종목으로 채운다.
     * 그래서 장비로 빠진 자리는 [SUBSTITUTE_CREDIT] 만큼 친다(부상·수준으로 빠진 자리는 그대로 0 — 어느 템플릿이든 같이 빠진다).
     * 2026-12-29: 전엔 대체 자리를 0으로 세서, 맨몸·덤벨 템플릿(무엇이든 남음)이 늘 장비 만점을 받았다 — 머신·케이블만 고른
     * 헬스장 초보·벌크업이 결과 화면(결제 화면 바로 앞)에서 '맨몸 홈트 전신'·'초급자 다이어트 전신'을, 바벨·덤벨이어도
     * '홈트 덤벨 전신'을 받았다(앱 선택지 전 조합의 약 9%). 빈자리 채우기가 실제로 넣은 기구 종목만 세면 모자란다 —
     * 하루 5종목이 차면 더 채우지 않아서(초급자 전신·45분·머신+덤벨 = 장비 22점, 홈트 덤벨 24점으로 여전히 짐).
     * 집 장비(덤벨·맨몸)만 있는 사람은 그대로 — 12-25 덤벨 활용 점수와 생존 하한이 그쪽을 다룬다.
     */
    private fun equipmentFit(adapted: List<TemplatePlanAdapter.AdaptedDay>, kept: Int, originalTotal: Int, survival: Double, p: RecoProfile): Double {
        if (p.equipment.isEmpty() || !hasGymAccess(p.equipment)) return survival
        val substitutable = adapted.sumOf { it.skippedForEquipment }
        return minOf(1.0, (kept + SUBSTITUTE_CREDIT * substitutable) / originalTotal)
    }

    /** 템플릿 운동 중 바벨·머신·케이블 비중 */
    private fun gymFraction(t: RecoTemplate): Double {
        val all = t.days.flatMap { it.exercises }
        if (all.isEmpty()) return 0.0
        return all.count { it.exercise.equipment?.name in GYM_EQUIPMENT }.toDouble() / all.size
    }

    /**
     * 설계상 한 부위 전용 템플릿이면 그 전용 부위들, 아니면 빈 집합. 원래 구성(장비·부상 적용 전)에서 한 부위가 [SPECIALIST_SHARE] 이상이면
     * 전용 템플릿이고, 그중 [SPECIALTY_MEMBER_SHARE] 이상인 부위가 전용 부위다 — 하체·둔근 집중(하체 60%·둔근 47~53%) = {하체, 둔근}.
     * 맨몸 전신 템플릿(둔근 47~53%)은 전용 템플릿이 아니다.
     */
    internal fun specialtyOf(t: RecoTemplate): Set<FocusArea> {
        val all = t.days.flatMap { d -> d.exercises.map { it.exercise } }
        if (all.isEmpty()) return emptySet()
        val shares = FocusArea.values().associateWith { area -> all.count { area.hits(it) }.toDouble() / all.size }
        if (shares.values.maxOrNull()?.let { it < SPECIALIST_SHARE } != false) return emptySet()
        return shares.filterValues { it >= SPECIALTY_MEMBER_SHARE }.keys
    }

    /** 템플릿 운동 중 덤벨 비중 */
    private fun dumbbellFraction(t: RecoTemplate): Double {
        val all = t.days.flatMap { it.exercises }
        if (all.isEmpty()) return 0.0
        return all.count { it.exercise.equipment?.name == "DUMBBELL" }.toDouble() / all.size
    }

    // ── 목표 ──────────────────────────────────────────────────────

    /** 목표 → 4개 성향(근비대·감량·근력·일반) 가중. 세부 부위 목표는 근비대 쪽 */
    private fun goalVector(goal: String): Map<String, Double> = when (goal.trim().lowercase().replace('-', '_')) {
        "bulk_up" -> mapOf(MUSCLE to 1.0)
        "lean_mass" -> mapOf(MUSCLE to 0.8, LOSS to 0.2)
        "weight_loss" -> mapOf(LOSS to 1.0)
        "strength" -> mapOf(STRENGTH to 1.0)
        "endurance" -> mapOf(LOSS to 0.5, GENERAL to 0.5)
        "thick_chest", "wide_back", "wide_shoulders", "big_arms", "thick_legs", "glutes" -> mapOf(MUSCLE to 0.8, GENERAL to 0.2)
        "toned_arms" -> mapOf(MUSCLE to 0.4, LOSS to 0.3, GENERAL to 0.3)
        "slim_legs" -> mapOf(LOSS to 0.5, GENERAL to 0.3, MUSCLE to 0.2)
        "six_pack" -> mapOf(LOSS to 0.7, GENERAL to 0.3)
        "core_strength" -> mapOf(STRENGTH to 0.4, GENERAL to 0.6)
        "athletic_performance" -> mapOf(STRENGTH to 0.5, GENERAL to 0.5)
        "posture", "flexibility", "rehabilitation", "general_fitness" -> mapOf(GENERAL to 1.0)
        else -> mapOf(GENERAL to 1.0)
    }

    /** 목표 분포에서 감량 성향의 몫(0~1) — 벌크업 0 · 린매스업 0.2 · 체력 향상 0.5 · 다이어트 1 */
    private fun lossShare(goals: List<String>): Double {
        val dist = HashMap<String, Double>()
        goals.forEach { g -> goalVector(g).forEach { (k, v) -> dist.merge(k, v, Double::plus) } }
        val sum = dist.values.sum().takeIf { it > 0 } ?: return 0.0
        return (dist[LOSS] ?: 0.0) / sum
    }

    private fun goalFit(templateGoal: String, goals: List<String>): Double {
        if (goals.isEmpty()) return 0.5
        val dist = HashMap<String, Double>()
        goals.forEach { g -> goalVector(g).forEach { (k, v) -> dist.merge(k, v, Double::plus) } }
        val sum = dist.values.sum().takeIf { it > 0 } ?: return 0.5
        val t = templateGoal.lowercase()
        return dist.entries.sumOf { (bucket, w) -> (w / sum) * compat(t, bucket) }
    }

    private fun compat(templateGoal: String, bucket: String): Double {
        if (templateGoal == bucket) return 1.0
        val pair = setOf(templateGoal, bucket)
        return when {
            pair == setOf(MUSCLE, STRENGTH) -> 0.6
            pair == setOf(LOSS, GENERAL) -> 0.6
            pair == setOf(MUSCLE, GENERAL) -> 0.5
            pair == setOf(STRENGTH, GENERAL) -> 0.4
            pair == setOf(LOSS, MUSCLE) -> 0.35
            else -> 0.2
        }
    }

    companion object {
        private const val MUSCLE = "muscle_gain"
        private const val LOSS = "weight_loss"
        private const val STRENGTH = "strength"
        private const val GENERAL = "general_fitness"
        private const val MIN_COMFORTABLE_PER_DAY = 4
        /** 원래 종목이 이 비율보다 적게 남으면 그 템플릿이 아니다 — EquipmentPlanFitService 의 '절반 넘게 못 함'과 같은 선 */
        const val SURVIVAL_FLOOR = 0.5
        private const val LOW_SURVIVAL_PENALTY = 30.0
        /** 감량 성향 몫이 이보다 작으면 '다이어트' 이름 템플릿은 그 사람 답과 어긋난다(린매스업 단독 0.2 포함) */
        private const val LOSS_LABEL_MIN_SHARE = 0.25
        /** '다이어트' 이름 템플릿을 감량 쪽 목표가 없는 사람에게 줄 때의 감점 — 전용 템플릿 불일치와 같은 크기 */
        private const val GOAL_LABEL_PENALTY = 8.0
        /** 헬스장 기구 사용자에게 장비 때문에 빠진 종목을 자기 기구 종목으로 채운 자리의 몫 — 설계된 종목보다는 조금 낮게 */
        private const val SUBSTITUTE_CREDIT = 0.8
        private const val FOCUS_FULL_SHARE = 0.45
        /** 한 부위가 이 비율 이상이면 그 부위 전용 템플릿으로 본다 */
        private const val DOMINANT_SHARE = 0.5
        /** 그 부위를 집중 부위로 고르지 않은 사람에게 전용 템플릿을 줄 때의 감점 */
        private const val MISMATCH_PENALTY = 8.0
        /** 설계상 한 부위 전용 템플릿(이름이 '하체·둔근 집중')을 그 부위를 안 고른 사람에게 줄 때의 감점 */
        private const val DESIGNED_MISMATCH_PENALTY = 16.0
        /** 원래 구성에서 한 부위가 이 비율 이상이면 설계상 전용 템플릿(맨몸 전신 템플릿의 둔근 53% 보다 높게) */
        private const val SPECIALIST_SHARE = 0.55
        /** 전용 템플릿에서 이 비율 이상인 부위는 모두 전용 부위(하체·둔근 집중의 둔근 47%) */
        private const val SPECIALTY_MEMBER_SHARE = 0.4
        private val GYM_EQUIPMENT = setOf("BARBELL", "MACHINE", "CABLE")

        /** 바벨·머신·케이블 중 하나라도 있거나 장비 제한이 없으면 헬스장 기구를 쓸 수 있는 사람 */
        fun hasGymAccess(equipment: Set<String>) = equipment.isEmpty() || equipment.any { it in GYM_EQUIPMENT }

        /** 경험 → 순위. 초보·노비스 0, 중급 1, 고급·전문가 2 */
        fun rankOf(experience: String?): Int = when (experience?.trim()?.lowercase()) {
            "intermediate" -> 1
            "advanced", "expert" -> 2
            else -> 0
        }
    }
}
