package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.workout.service.new.RecoRules
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 한 부위 전용 템플릿(하체·둔근 집중)은 그 부위를 고른 사람에게만 — 2026-12-28 매일 루프.
 * '전용 템플릿 불일치' 감점이 집중 부위를 하나라도 고른 사람에게만 걸려, 헬스장 초보·주 3일·벌크업(집중 부위 없음)이
 * 결제 화면 바로 앞 결과 화면에서 "하체·둔근 집중을 추천해요"를 봤다(3일 중 2일이 하체). 초급자 전신(78점)은 초보에게
 * 안 맞는 종목 7%가 빠진 만큼 장비 점수가 2점 낮았을 뿐이다. 전 조합 9,216개 중 337개가 이랬고 거의 전부 초보였다.
 */
class SpecialistTemplateFocusTest {
    private val exercises = RecoFitEvalTest.loadExercises()
    private val gym = RecoRules.normalizeEquipment(listOf("BARBELL", "DUMBBELL", "MACHINE", "CABLE"))
    private val homeDumbbell = RecoRules.normalizeEquipment(listOf("DUMBBELL", "BODYWEIGHT"))
    private val specialists = setOf("glute_leg_focus", "glute_leg_home")

    private fun profile(level: String, goals: List<String>, days: Int, minutes: Int, equipment: Set<String>, injuries: Set<String> = emptySet()) =
        TemplateRecommendationEngine.RecoProfile(
            experience = level, goals = goals, weeklyDays = days, sessionDuration = minutes,
            equipment = equipment, injuries = injuries, focus = FocusArea.resolve(goals), age = 25,
        )

    private fun recommend(p: TemplateRecommendationEngine.RecoProfile) = RecoFitEvalTest.buildEngine(exercises, p.injuries).recommend(p)

    private fun top(out: TemplateRecommendationEngine.Outcome) =
        out.ranked.take(3).joinToString { "${it.template.code}=${"%.1f".format(it.total)} ${it.breakdown.filterValues { v -> v != 0.0 }}" }

    @Test
    @DisplayName("헬스장 초보·주 3일·60분·벌크업(집중 부위 없음): 하체·둔근 집중이 아니라 초급자 전신")
    fun gymBeginnerBulkUpGetsFullBody() {
        val out = recommend(profile("beginner", listOf("bulk_up"), 3, 60, gym))
        assertEquals("beginner_fullbody", out.best.template.code, top(out))
    }

    @Test
    @DisplayName("집 덤벨 초보·주 3일·벌크업: 집 하체·둔근 집중이 아니라 홈트 덤벨 전신")
    fun homeDumbbellBeginnerBulkUpGetsFullBody() {
        val out = recommend(profile("beginner", listOf("bulk_up"), 3, 45, homeDumbbell))
        assertEquals("home_dumbbell_beginner", out.best.template.code, top(out))
    }

    @Test
    @DisplayName("힙업·탄탄한 허벅지를 고른 사람은 하체·둔근 집중 — 헬스장이면 헬스장판(전엔 '힙업'만 고르면 하체 우세로 감점돼 집판이 뽑혔다)")
    fun lowerBodyFocusKeepsSpecialist() {
        for (goals in listOf(listOf("glutes"), listOf("thick_legs"), listOf("glutes", "bulk_up"))) {
            val g = recommend(profile("beginner", goals, 3, 60, gym))
            assertEquals("glute_leg_focus", g.best.template.code, "$goals gym: ${top(g)}")
            val h = recommend(profile("beginner", goals, 3, 45, homeDumbbell))
            assertEquals("glute_leg_home", h.best.template.code, "$goals home: ${top(h)}")
        }
    }

    @Test
    @DisplayName("근육·근력 목표, 하체 집중 없음, 부상 없음, 헬스장·집 덤벨, 주 2~4일, 45~60분: 하체 전용 템플릿은 한 번도 안 나온다")
    fun sweepNoLowerFocus() {
        val misses = mutableListOf<String>()
        val goalSets = listOf(
            listOf("bulk_up"), listOf("lean_mass"), listOf("strength"), listOf("bulk_up", "strength"), listOf("bulk_up", "weight_loss"),
            listOf("thick_chest", "big_arms"), listOf("wide_shoulders", "wide_back"),
        )
        for (level in listOf("beginner", "intermediate")) for (goals in goalSets) for (days in 2..4) for (min in listOf(45, 60))
            for ((name, eq) in listOf("gym" to gym, "homedb" to homeDumbbell)) {
                val out = recommend(profile(level, goals, days, min, eq))
                if (out.best.template.code in specialists) misses += "$level $goals ${days}d ${min}m $name → ${top(out)}"
            }
        assertTrue(misses.isEmpty(), misses.joinToString("\n"))
    }

    @Test
    @DisplayName("설계상 전용 템플릿은 하체·둔근 집중 둘뿐 — 맨몸 전신(스쿼트·런지·브리지로 둔근 47~53%)은 아니다")
    fun specialtyOfTemplates() {
        val engine = RecoFitEvalTest.buildEngine(exercises, emptySet())
        val bySlug = exercises.associateBy { it.slug }
        val withSpecialty = PresetTemplates.ALL.associate { t ->
            val reco = TemplateRecommendationEngine.RecoTemplate(
                t.code, t.targetGoal, t.targetExperience, t.totalDays, t.sortOrder,
                t.days.map { d ->
                    TemplateRecommendationEngine.RecoDay(d.dayNumber, d.workoutType.name, d.durationMinutes, d.exercises.mapNotNull { e ->
                        bySlug[e.slug]?.let { TemplatePlanAdapter.SourceExercise(it, e.sets, e.minReps, e.maxReps, e.restSeconds, e.isCompound, e.targetRPE, e.notes) }
                    })
                },
            )
            t.code to engine.specialtyOf(reco)
        }.filterValues { it.isNotEmpty() }
        assertEquals(specialists, withSpecialty.keys, "$withSpecialty")
        withSpecialty.values.forEach { assertEquals(setOf(FocusArea.LEGS, FocusArea.GLUTES), it) }
    }
}
