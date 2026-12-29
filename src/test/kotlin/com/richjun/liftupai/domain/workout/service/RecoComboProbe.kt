package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.workout.service.new.RecoRules
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.io.File

/**
 * 추천 전 조합 탐침(2026-12-29) — 앱 온보딩 선택지(수준 5 × 목표 9 × 주 2~6일 × 30~120분 × 장비 9 × 부상 4 = 40,500)마다
 * 결과 화면 추천 1·2위를 TSV 로 쓴다. 평소 테스트에선 안 돈다(PROBE_OUT 이 있을 때만, 6스레드 약 6분).
 *   PROBE_OUT=/tmp/before.tsv ./gradlew test --tests '*RecoComboProbe*'   (고치기 전 커밋에서 한 번, 고친 뒤 한 번)
 *   python3 scripts/eval/reco_probe/compare.py /tmp/before.tsv /tmp/after.tsv
 * 열: 수준 목표 일수 분 장비 부상 1위코드 1위이름 1위목표 점수 점수구성 2위코드 2위점수
 */
@EnabledIfEnvironmentVariable(named = "PROBE_OUT", matches = ".+")
class RecoComboProbe {
    private val exercises = RecoFitEvalTest.loadExercises()
    private val names = PresetTemplates.ALL.associate { it.code to it.name }
    private val goalOf = PresetTemplates.ALL.associate { it.code to it.targetGoal }

    @Test
    fun probe() {
        val out = File(System.getenv("PROBE_OUT")).printWriter()
        val levels = listOf("beginner", "novice", "intermediate", "advanced", "expert")
        val goalSets = listOf(listOf("bulk_up"), listOf("lean_mass"), listOf("weight_loss"), listOf("strength"), listOf("endurance"), listOf("posture"),
            listOf("bulk_up", "strength"), listOf("weight_loss", "lean_mass"), listOf("general_fitness"))
        val eqSets = mapOf(
            "gym" to listOf("BARBELL", "DUMBBELL", "MACHINE", "CABLE"),
            "machine_cable" to listOf("MACHINE", "CABLE"),
            "machine" to listOf("MACHINE"),
            "machine_db" to listOf("MACHINE", "DUMBBELL"),
            "machine_cable_db" to listOf("MACHINE", "CABLE", "DUMBBELL"),
            "barbell_db" to listOf("BARBELL", "DUMBBELL"),
            "db" to listOf("DUMBBELL"),
            "db_bw" to listOf("DUMBBELL", "BODYWEIGHT"),
            "bw" to listOf("BODYWEIGHT"),
        )
        val injurySets = listOf(emptySet(), setOf("shoulder"), setOf("knee"), setOf("lower_back"))
        val lines = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
        val tasks = levels.flatMap { lv -> injurySets.map { inj -> lv to inj } }.map { (lv, inj) -> pool.submit {
        val engine = RecoFitEvalTest.buildEngine(exercises, inj)
        for (g in goalSets) for (d in 2..6) for (m in listOf(30, 45, 60, 90, 120)) for ((en, eq) in eqSets) {
            val p = TemplateRecommendationEngine.RecoProfile(experience = lv, goals = g, weeklyDays = d, sessionDuration = m,
                equipment = RecoRules.normalizeEquipment(eq), injuries = inj, focus = FocusArea.resolve(g), age = 25)
            val o = engine.recommend(p)
            val b = o.best
            val second = o.ranked.getOrNull(1)
            lines.add(listOf(lv, g.joinToString("+"), d, m, en, inj.joinToString("+").ifEmpty { "-" }, b.template.code, names[b.template.code], goalOf[b.template.code],
                "%.1f".format(b.total), b.breakdown.filterValues { it != 0.0 }.map { "${it.key}=${"%.1f".format(it.value)}" }.joinToString(","),
                second?.template?.code ?: "-", second?.let { "%.1f".format(it.total) } ?: "-").joinToString("\t"))
        } } }
        tasks.forEach { it.get() }
        pool.shutdown()
        lines.sorted().forEach { out.println(it) }
        out.close()
    }
}
