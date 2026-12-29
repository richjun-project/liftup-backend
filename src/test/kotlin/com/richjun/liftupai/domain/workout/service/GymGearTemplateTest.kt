package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.workout.service.new.RecoRules
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 헬스장 기구(바벨·머신·케이블)를 고른 사람에게 홈트 템플릿을 추천하지 않는다 — 2026-12-29 매일 루프.
 * 추천 점수의 장비 항이 '원래 종목이 남은 비율'만 봐서, 머신·케이블만 고른 사람은 빈자리를 자기 기구 종목으로 채워도 0으로 셌고
 * 맨몸·덤벨 템플릿(무엇이든 남음)이 늘 이겼다. 헬스장 초보·주 3일·벌크업이 결과 화면(결제 화면 바로 앞)에서
 * 머신+케이블이면 '맨몸 홈트 전신'(66.0, 다음 '초급자 다이어트 전신' 65.9), 바벨+덤벨이면 '홈트 덤벨 전신'을 받았다.
 */
class GymGearTemplateTest {
    private val exercises = RecoFitEvalTest.loadExercises()
    private val goalOf = PresetTemplates.ALL.associate { it.code to it.targetGoal }

    private fun eq(vararg e: String) = RecoRules.normalizeEquipment(e.toList())

    private fun profile(level: String, goals: List<String>, days: Int, minutes: Int, equipment: Set<String>, injuries: Set<String> = emptySet()) =
        TemplateRecommendationEngine.RecoProfile(
            experience = level, goals = goals, weeklyDays = days, sessionDuration = minutes,
            equipment = equipment, injuries = injuries, focus = FocusArea.resolve(goals), age = 25,
        )

    private val engines = HashMap<Set<String>, TemplateRecommendationEngine>()
    private fun recommend(p: TemplateRecommendationEngine.RecoProfile) =
        engines.getOrPut(p.injuries) { RecoFitEvalTest.buildEngine(exercises, p.injuries) }.recommend(p)

    private fun top(out: TemplateRecommendationEngine.Outcome) =
        out.ranked.take(3).joinToString { "${it.template.code}=${"%.1f".format(it.total)} ${it.breakdown.filterValues { v -> v != 0.0 }}" }

    @Test
    @DisplayName("헬스장 초보·주 3일·60분·벌크업, 머신+케이블: 홈트·다이어트가 아니라 헬스장 근육 템플릿")
    fun machineCableBeginnerBulkUp() {
        for (gear in listOf(eq("MACHINE", "CABLE"), eq("MACHINE"))) {
            val out = recommend(profile("beginner", listOf("bulk_up"), 3, 60, gear))
            val code = out.best.template.code
            assertFalse(code.startsWith("home_"), "$gear: ${top(out)}")
            assertEquals("muscle_gain", goalOf[code], "$gear: ${top(out)}")
        }
    }

    @Test
    @DisplayName("헬스장 초보·주 3일·60분·벌크업, 바벨+덤벨: 홈트 덤벨 전신이 아니라 초급자 전신")
    fun barbellDumbbellBeginnerBulkUp() {
        val out = recommend(profile("beginner", listOf("bulk_up"), 3, 60, eq("BARBELL", "DUMBBELL")))
        assertEquals("beginner_fullbody", out.best.template.code, top(out))
    }

    @Test
    @DisplayName("집 장비(덤벨·맨몸)만 있는 사람은 그대로 홈트 템플릿")
    fun homeGearUnchanged() {
        assertEquals("home_dumbbell_beginner", recommend(profile("beginner", listOf("bulk_up"), 3, 45, eq("DUMBBELL", "BODYWEIGHT"))).best.template.code)
        assertEquals("home_dumbbell_intermediate", recommend(profile("intermediate", listOf("bulk_up"), 3, 45, eq("DUMBBELL"))).best.template.code)
        assertTrue(recommend(profile("beginner", listOf("bulk_up"), 3, 45, eq("BODYWEIGHT"))).best.template.code.startsWith("home_bodyweight"))
    }

    @Test
    @DisplayName("30분·벌크업 초보: '초급자 다이어트 전신'이 아니다 — 다이어트를 고른 사람은 그대로 다이어트 템플릿")
    fun shortSessionKeepsGoalName() {
        for (gear in listOf(eq("BARBELL", "DUMBBELL", "MACHINE", "CABLE"), eq("MACHINE", "CABLE"), eq("MACHINE"))) {
            val bulk = recommend(profile("beginner", listOf("bulk_up"), 3, 30, gear))
            assertEquals("muscle_gain", goalOf[bulk.best.template.code], "$gear bulk: ${top(bulk)}")
            assertFalse(bulk.best.template.code.startsWith("home_"), "$gear bulk: ${top(bulk)}")
            val loss = recommend(profile("beginner", listOf("weight_loss"), 3, 30, gear))
            assertEquals("weight_loss", goalOf[loss.best.template.code], "$gear loss: ${top(loss)}")
        }
    }

    @Test
    @DisplayName("30분·하체를 안 고른 근육·근력 목표: '하체·둔근 집중'은 한 번도 안 나온다(시간 감점이 작은 짧은 하체 템플릿이 이기던 자리)")
    fun shortSessionNoLowerSpecialist() {
        val gears = listOf(eq("BARBELL", "DUMBBELL", "MACHINE", "CABLE"), eq("MACHINE"), eq("MACHINE", "CABLE"), eq("MACHINE", "DUMBBELL"),
            eq("BARBELL", "DUMBBELL"), eq("DUMBBELL", "BODYWEIGHT"))
        val misses = mutableListOf<String>()
        for (level in listOf("beginner", "advanced")) for (goals in listOf(listOf("bulk_up"), listOf("lean_mass"), listOf("strength"), listOf("bulk_up", "strength")))
            for (inj in listOf(emptySet(), setOf("lower_back"))) for (gear in gears) {
                val out = recommend(profile(level, goals, 3, 30, gear, inj))
                if (out.best.template.code.startsWith("glute_leg")) misses += "$level $goals $inj $gear → ${top(out)}"
            }
        assertTrue(misses.isEmpty(), "${misses.size}\n" + misses.joinToString("\n"))
    }

    @Test
    @DisplayName("헬스장 기구를 고른 근육·근력 목표, 부상 없음, 주 2~4일, 45~90분: 홈트 템플릿은 한 번도 안 나온다")
    fun sweepGymGearNeverHome() {
        val gears = mapOf(
            "gym" to eq("BARBELL", "DUMBBELL", "MACHINE", "CABLE"), "machine" to eq("MACHINE"), "machine_cable" to eq("MACHINE", "CABLE"),
            "machine_db" to eq("MACHINE", "DUMBBELL"), "barbell_db" to eq("BARBELL", "DUMBBELL"), "machine_cable_db" to eq("MACHINE", "CABLE", "DUMBBELL"),
        )
        val misses = mutableListOf<String>()
        for (level in listOf("beginner", "intermediate", "advanced")) for (goals in listOf(listOf("bulk_up"), listOf("lean_mass"), listOf("strength"), listOf("bulk_up", "strength")))
            for (days in 2..4) for (min in listOf(45, 60, 90)) for ((name, gear) in gears) {
                val out = recommend(profile(level, goals, days, min, gear))
                if (out.best.template.code.startsWith("home_")) misses += "$level $goals ${days}d ${min}m $name → ${top(out)}"
            }
        assertTrue(misses.isEmpty(), "${misses.size}\n" + misses.joinToString("\n"))
    }
}
