package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.workout.entity.ExerciseCategory
import com.richjun.liftupai.domain.workout.service.new.RecoRules
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 빈자리 채우기는 그날의 부위가 먼저다 — 실제 카탈로그 × 전 템플릿 × 부상 × 장비 × 수준.
 *
 * 2026-12-21: 다른 부위까지 한 라운드로빈에 섞여, 무릎 부상 헬스장 초보의 '하체' 날이 랫풀다운으로 시작하고 덤벨 벤치가 들어갔다
 * (분할 날 1,836개 중 1,136개에 다른 부위, '하체' 날 첫 종목이 하체·코어가 아닌 날 535개). 이 플랜이 온보딩 결과 화면(preview_days)과
 * 첫 플랜에 그대로 나간다 — 온보딩 실사용자 약 4명 중 1명이 부상을 고른다.
 */
class RefillDayCategoryTest {
    private val catalog = RecoTestKit.catalog
    private val bySlug = catalog.associateBy { it.slug }
    private val pool = catalog.filter { it.isPlanEligible }.groupBy { it.category }
        .mapValues { (_, l) -> l.sortedWith(compareBy({ -it.popularity }, { it.id })) }
    private val injuryService = RecoFitEvalTest.injuryService()
    private val upper = setOf(ExerciseCategory.CHEST, ExerciseCategory.BACK, ExerciseCategory.SHOULDERS, ExerciseCategory.ARMS)

    private fun adapt(t: PresetTemplate, injuries: Set<String>, equipment: Set<String>, level: String): List<TemplatePlanAdapter.AdaptedDay> {
        val lv = RecoRules.parseLevel(level)!!
        val adapter = TemplatePlanAdapter(
            poolByCategory = { pool[it].orEmpty() },
            isRestricted = { ex -> injuries.isNotEmpty() && injuryService.isRestrictedByRule(ex, injuries) },
        )
        val days = t.days.map { d ->
            TemplatePlanAdapter.SourceDay(d.dayNumber, d.workoutType.name, d.exercises.mapNotNull { e ->
                bySlug[e.slug]?.let { TemplatePlanAdapter.SourceExercise(it, e.sets, e.minReps, e.maxReps, e.restSeconds, e.isCompound, e.targetRPE, e.notes) }
            })
        }
        return adapter.adapt(days, TemplatePlanAdapter.Context(
            allowedEquipment = equipment, injuries = injuries, maxDifficulty = TemplatePlanAdapter.maxDifficultyFor(level),
            sessionMinutes = 60, suitable = RecoRules.suitability(equipment, lv, 30), level = lv, age = 30,
            repeatCap = TemplatePlanAdapter.repeatCapFor(equipment, injuries),
        ))
    }

    @Test
    fun `헬스장·집 덤벨이면 부상이 있어도 하체 날을 상체 종목으로 채우지 않는다`() {
        val injurySets = listOf(setOf("knee"), setOf("lower_back"), setOf("knee", "lower_back"), setOf("hip"), setOf("knee", "hip"))
        val equipSets = listOf(RecoTestKit.GYM.toSet(), setOf("DUMBBELL", "BODYWEIGHT"))
        val bad = mutableListOf<String>()
        var lowerDays = 0
        for (t in PresetTemplates.ALL) for (inj in injurySets) for (eq in equipSets) for (lv in listOf("beginner", "intermediate", "advanced")) {
            for (d in adapt(t, inj, eq, lv)) {
                if (d.workoutType.uppercase() !in setOf("LOWER", "LEGS")) continue
                lowerDays++
                val off = d.exercises.filter { it.origin != TemplatePlanAdapter.Origin.TEMPLATE && it.exercise.category in upper }
                    // 등 위쪽 균형(BALANCE)은 플랜 불변 조건이 따로 넣는 것 — 채우기 규칙과 별개
                    .filter { it.origin != TemplatePlanAdapter.Origin.BALANCE }
                if (off.isNotEmpty()) bad += "${t.code} d${d.dayNumber} $inj ${eq.size} $lv: ${off.map { it.exercise.slug }}"
            }
        }
        assertTrue(lowerDays > 100, "하체 날 표본이 너무 적다: $lowerDays")
        assertEquals(emptyList<String>(), bad.take(10), "하체 날에 상체 채우기 ${bad.size}건")
    }

    @Test
    fun `무릎 부상 헬스장 초보의 하체 날은 하체 종목으로 시작하고 하체가 둘 이상`() {
        val t = PresetTemplates.ALL.first { it.code == "hypertrophy_basic" }
        for (d in adapt(t, setOf("knee"), RecoTestKit.GYM.toSet(), "beginner").filter { it.workoutType == "LOWER" }) {
            assertEquals(ExerciseCategory.LEGS, d.exercises.first().exercise.category, "첫 종목: ${d.exercises.map { it.exercise.slug }}")
            assertTrue(d.exercises.count { it.exercise.category == ExerciseCategory.LEGS } >= 2, "하체 종목: ${d.exercises.map { it.exercise.slug }}")
            assertTrue(d.exercises.none { injuryService.isRestrictedByRule(it.exercise, setOf("knee")) }, "무릎 제한 종목: ${d.exercises.map { it.exercise.slug }}")
        }
    }

    @Test
    fun `같은 동작 패턴은 후보가 있는 한 하루 두 개까지 — 맨몸 상체 날의 푸시업 몰림`() {
        val t = PresetTemplates.ALL.first { it.code == "hypertrophy_basic" }
        for (d in adapt(t, setOf("knee"), setOf("BODYWEIGHT"), "beginner").filter { it.workoutType == "UPPER" }) {
            val pushups = d.exercises.count { it.exercise.movementPattern == "PUSHUP" }
            assertTrue(pushups <= 2, "푸시업 $pushups 개: ${d.exercises.map { it.exercise.slug }}")
        }
    }
}
