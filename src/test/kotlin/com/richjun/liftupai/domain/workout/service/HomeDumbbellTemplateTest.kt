package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.workout.util.ExerciseRequirements
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 집 덤벨 중급·상급 — 2026-12-25 매일 루프.
 * 집에 덤벨이 있는(바벨·머신·케이블 없음) 중급 이상은 전 조합(144개)에서 맨몸 템플릿을 받았다 — 덤벨 종목 0~6/15~25.
 * 맨몸 템플릿은 무엇이든 살아남아 장비 점수가 만점이라 가진 덤벨을 버리는 쪽이 이겼다. 실사용자 406(상급·47세)·561(전문가·19세) 둘 다
 * 맨몸 플랜을 받고 운동 없이 떠났다.
 */
class HomeDumbbellTemplateTest {
    private val exercises = RecoFitEvalTest.loadExercises()
    private val homeDumbbell = setOf("DUMBBELL", "BODYWEIGHT")

    private fun profile(level: String, goals: List<String>, days: Int, minutes: Int, injuries: Set<String> = emptySet(), age: Int? = null, equipment: Set<String> = homeDumbbell) =
        TemplateRecommendationEngine.RecoProfile(
            experience = level, goals = goals, weeklyDays = days, sessionDuration = minutes,
            equipment = equipment, injuries = injuries, focus = FocusArea.resolve(goals), age = age,
        )

    private fun recommend(p: TemplateRecommendationEngine.RecoProfile) = RecoFitEvalTest.buildEngine(exercises, p.injuries).recommend(p)

    private fun top(out: TemplateRecommendationEngine.Outcome) =
        out.ranked.take(3).joinToString { "${it.template.code}=${"%.1f".format(it.total)}" }

    private fun assertInvariants(out: TemplateRecommendationEngine.Outcome, equipment: Set<String>) {
        val days = out.adapted.map { d -> PlanInvariants.Day(d.dayNumber, d.workoutType, d.exercises.map { it.exercise }) }
        val violations = PlanInvariants.check(days, equipment)
        assertTrue(violations.isEmpty(), "$violations")
    }

    @Test
    @DisplayName("집 덤벨 중급·상급 템플릿: 덤벨·맨몸 종목만, 덤벨과 맨몸만으로 전부 가능하고, 등 운동이 있어야 하는 날엔 덤벨로 하는 등 위쪽 운동이 있다")
    fun templatesUseOnlyHomeDumbbellEquipment() {
        val bySlug = exercises.associateBy { it.slug }
        listOf("home_dumbbell_intermediate" to "intermediate", "home_dumbbell_advanced" to "advanced").forEach { (code, level) ->
            val t = PresetTemplates.ALL.firstOrNull { it.code == code } ?: error("$code 없음")
            assertEquals(level, t.targetExperience)
            t.days.forEach { d ->
                val list = d.exercises.map { bySlug.getValue(it.slug) }
                assertTrue(list.all { it.equipment?.name in homeDumbbell }, "$code day ${d.dayNumber}: ${list.map { "${it.slug}/${it.equipment}" }}")
                assertTrue(list.all { ExerciseRequirements.allows(it, homeDumbbell) }, "$code day ${d.dayNumber} 덤벨·맨몸만으로 안 되는 운동")
                if (d.workoutType.name in PlanInvariants.BACK_DAY_TYPES) {
                    assertTrue(list.any { PlanInvariants.isUpperBack(it) }, "$code day ${d.dayNumber} 등 위쪽 운동이 없다")
                }
            }
            val all = t.days.flatMap { it.exercises }
            assertTrue(all.count { bySlug.getValue(it.slug).equipment?.name == "DUMBBELL" } * 10 >= all.size * 7, "$code 덤벨 종목이 70% 미만")
        }
    }

    @Test
    @DisplayName("406 재현(상급·47세·집 덤벨·주 4일·45분·목표 6개): 맨몸 상급 대신 집 덤벨 상급")
    fun replay406() {
        val p = profile("advanced", listOf("athletic_performance", "endurance", "general_fitness", "bulk_up", "strength", "weight_loss"), 4, 45, age = 47)
        val out = recommend(p)
        assertEquals("home_dumbbell_advanced", out.best.template.code, top(out))
        assertInvariants(out, p.equipment)
    }

    @Test
    @DisplayName("561 재현(전문가·19세·집 덤벨·주 2일·30분·허리 부상): 맨몸 중급 대신 덤벨 템플릿, 허리 부상 규칙과 불변 조건을 지킨다")
    fun replay561() {
        val p = profile("expert", listOf("athletic_performance", "strength", "weight_loss"), 2, 30, injuries = setOf("lower_back"), age = 19)
        val out = recommend(p)
        assertTrue(out.best.template.code.startsWith("home_dumbbell_"), top(out))
        val all = out.adapted.flatMap { it.exercises }
        assertTrue(all.count { it.exercise.equipment?.name == "DUMBBELL" } * 2 >= all.size, "덤벨 종목이 절반 미만: ${all.map { it.exercise.slug }}")
        assertInvariants(out, p.equipment)
    }

    @Test
    @DisplayName("집 덤벨 중급 이상 + 근육·근력 목표 + 주 2~4일 + 45~60분이면 언제나 덤벨 템플릿")
    fun sweepMuscleAndStrength() {
        val misses = mutableListOf<String>()
        for (level in listOf("intermediate", "advanced", "expert"))
            for (goals in listOf(listOf("bulk_up"), listOf("lean_mass"), listOf("strength"), listOf("bulk_up", "weight_loss")))
                for (days in 2..4) for (minutes in listOf(45, 60)) {
                    val out = recommend(profile(level, goals, days, minutes))
                    if (!out.best.template.code.startsWith("home_dumbbell_")) misses += "$level $goals ${days}d ${minutes}m -> ${top(out)}"
                }
        assertTrue(misses.isEmpty(), misses.joinToString("\n"))
    }

    @Test
    @DisplayName("대조군: 기구 없는 사람은 그대로 맨몸 템플릿, 덤벨이 있어도 헬스장 기구가 있으면 덤벨 활용 감점이 걸리지 않는다")
    fun controls() {
        val bw = recommend(profile("intermediate", listOf("bulk_up"), 3, 45, equipment = setOf("BODYWEIGHT")))
        assertEquals("home_bodyweight_intermediate", bw.best.template.code, top(bw))
        val gym = recommend(profile("intermediate", listOf("bulk_up"), 4, 60, equipment = setOf("BARBELL", "DUMBBELL", "MACHINE", "CABLE", "BODYWEIGHT")))
        assertTrue(gym.ranked.all { (it.breakdown["dumbbell"] ?: 0.0) == 0.0 }, top(gym))
        assertTrue(!gym.best.template.code.startsWith("home_"), top(gym))
    }
}
