package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** exercise-load.json 과 자동 규칙이 카탈로그 전 종목을 빠짐없이, 모순 없이 덮는지. */
class Reco3CatalogCoverageTest {
    private val today = "2026-12-05"
    private val all = Kit.rows.map { it.ref to Kit.catalog.resolve(it.ref) }

    @Test
    fun `카탈로그 전 종목(1,200개 이상)이 부하 정보로 풀린다`() {
        assertTrue(Kit.rows.size >= 1200, "${Kit.rows.size}")
        assertEquals(Kit.rows.size, Kit.rows.map { it.ref.slug }.toSet().size)
        for ((ref, p) in all) assertEquals(ref.slug, p.slug)
    }

    @Test
    fun `플랜용 181종은 전부 손으로 적은 항목이 있다`() {
        val plan = Kit.rows.filter { it.planEligible }
        assertEquals(181, plan.size)
        val missing = plan.filter { Kit.catalog.explicit(it.ref.slug) == null }.map { it.ref.slug }
        assertTrue(missing.isEmpty(), "$missing")
    }

    @Test
    fun `손으로 적은 항목은 전부 실제 카탈로그 종목이다`() {
        val slugs = Kit.rows.map { it.ref.slug }.toSet()
        val unknown = Kit.catalog.explicitSlugs().filter { it !in slugs }
        assertTrue(unknown.isEmpty(), "$unknown")
        assertTrue(Kit.catalog.explicitSlugs().size >= 181)
    }

    @Test
    fun `무게 종목은 비율과 칸이 있고, 무게 없는 종목은 없다`() {
        for ((ref, p) in all) {
            if (p.weighted) {
                assertTrue(p.ratio != null && p.ratio!! > 0.0 && p.ratio!! <= 4.0, "${ref.slug}: ratio ${p.ratio}")
                assertNotNull(p.ladder, ref.slug)
                assertTrue(p.loadUnit in setOf(LoadUnit.TOTAL, LoadUnit.PER_HAND, LoadUnit.STACK, LoadUnit.ASSIST), ref.slug)
                assertTrue(p.family.strength, "${ref.slug}: ${p.family}")
            } else {
                assertTrue(p.loadUnit == LoadUnit.NONE || p.loadUnit == LoadUnit.TIME, ref.slug)
                assertNull(p.ladder, ref.slug)
            }
        }
    }

    @Test
    fun `단위와 칸 종류가 서로 맞는다`() {
        for ((ref, p) in all.filter { it.second.weighted }) {
            when (p.loadUnit) {
                LoadUnit.PER_HAND -> assertTrue(p.ladder == LadderKind.DUMBBELL || p.ladder == LadderKind.KETTLEBELL, "${ref.slug}: ${p.ladder}")
                LoadUnit.ASSIST -> assertEquals(LadderKind.ASSIST, p.ladder, ref.slug)
                LoadUnit.STACK -> assertTrue(p.ladder == LadderKind.STACK || p.ladder == LadderKind.PLATE, "${ref.slug}: ${p.ladder}")
                else -> assertTrue(p.ladder != LadderKind.ASSIST && p.ladder != LadderKind.STACK, "${ref.slug}: ${p.ladder}")
            }
            if (p.ladder == LadderKind.ASSIST) assertEquals(LoadUnit.ASSIST, p.loadUnit, ref.slug)
        }
    }

    @Test
    fun `기준 종목의 비율은 1이다`() {
        for (slug in listOf("barbell-bench-press", "barbell-full-squat", "barbell-deadlift", "cable-pulldown", "ez-barbell-curl", "cable-pushdown", "leg-extension-machine")) {
            assertEquals(1.0, Kit.profileOf(slug).ratio, slug)
        }
        assertEquals(LoadUnit.TOTAL, Kit.profileOf("barbell-bench-press").loadUnit)
        assertEquals(LoadUnit.PER_HAND, Kit.profileOf("dumbbell-bench-press").loadUnit)
        assertEquals(LoadUnit.ASSIST, Kit.profileOf("assisted-pull-up").loadUnit)
        assertEquals(LoadUnit.TIME, Kit.profileOf("plank-on-elbows").loadUnit)
        assertEquals(LoadUnit.NONE, Kit.profileOf("push-ups-bodyweight").loadUnit)
    }

    @Test
    fun `덤벨 종목의 비율은 같은 계열 바벨 기준 종목보다 작다(한 손 기준)`() {
        val barbellBased = setOf(Family.PUSH_H, Family.PUSH_V, Family.PULL_H, Family.SQUAT, Family.HINGE)
        for ((ref, p) in all.filter { it.second.loadUnit == LoadUnit.PER_HAND && it.second.family in barbellBased }) {
            assertTrue(p.ratio!! <= 0.65, "${ref.slug}: ${p.ratio}")
        }
    }

    @Test
    fun `맨몸 단계 표는 계열마다 있고 단계가 아래에서 위로 이어진다`() {
        for (ladder in BwLadder.values()) {
            val steps = Kit.catalog.bwSteps(ladder)
            assertTrue(steps.size >= 2, "$ladder: ${steps.size}")
            val ranks = steps.map { it.bwRank!! }
            assertEquals(ranks.sorted(), ranks, "$ladder")
            assertTrue(steps.all { !it.weighted }, "$ladder")
        }
        assertEquals(listOf("incline-push-up", "knee-push-up", "push-ups-bodyweight"), Kit.catalog.bwSteps(BwLadder.PUSH).filter { it.bwRank!! in 2..4 }.map { it.slug })
    }

    @Test
    fun `자동 규칙 — 손으로 안 적은 종목도 장비에 맞는 단위가 붙는다`() {
        val auto = all.filter { Kit.catalog.explicit(it.first.slug) == null }
        assertTrue(auto.size >= 1000, "${auto.size}")
        for ((ref, p) in auto) {
            when (ref.equipment) {
                "BARBELL" -> if (p.weighted) assertEquals(LoadUnit.TOTAL, p.loadUnit, ref.slug)
                "DUMBBELL" -> if (p.weighted) assertTrue(p.loadUnit == LoadUnit.PER_HAND || p.loadUnit == LoadUnit.TOTAL, ref.slug)
                "BODYWEIGHT", "RESISTANCE_BAND", "BAND" -> assertTrue(!p.weighted, "${ref.slug}: ${p.loadUnit}")
            }
        }
        // 같은 종목을 두 번 풀어도 같은 결과.
        for ((ref, p) in auto.take(200)) assertEquals(p, AutoLoad.derive(ref), ref.slug)
    }

    @Test
    fun `전 종목 — 기록이 없어도 예외 없이 실행 가능한 처방이 나온다`() {
        val input = Kit.input(today)
        for ((ref, _) in all) Kit.assertFeasible(Reco3.exercise(input, ref.id))
        val small = Kit.input(today, ProfileSnapshot(Sex.FEMALE, 68, 42.0, 150.0, Level.BEGINNER, Goal.FAT_LOSS, "en"))
        for ((ref, _) in all) Kit.assertFeasible(Reco3.exercise(small, ref.id))
    }

    @Test
    fun `전 종목 — 처방대로 한 번 한 뒤의 다음 처방도 실행 가능하고 이유 없이 내려가지 않는다`() {
        val cold = Kit.input(today)
        for ((ref, p) in all) {
            val first = Reco3.exercise(cold, ref.id)
            if (p.loadUnit == LoadUnit.TIME && p.role == Role.CARDIO) continue
            val issued = IssuedRx(first.loadKg, first.targetReps, first.repLo, first.repHi, first.reason.code, first.baseLoadKg, first.tempo, first.targetSeconds)
            val h = Kit.history { session("2026-12-03") { ex(ref.slug, first.loadKg ?: 0.0, first.targetReps, rx = issued, effort = Effort.OK, seconds = first.targetSeconds) } }
            val second = Reco3.exercise(Kit.input(today, history = h), ref.id)
            Kit.assertFeasible(second)
            if (p.weighted && p.loadUnit != LoadUnit.ASSIST) assertTrue(second.loadKg!! >= first.loadKg!!, "${ref.slug}: ${first.loadKg} → ${second.loadKg} (${second.reason.code})")
            assertTrue(second.reason.code != ReasonCode.COLD_START, ref.slug)
        }
    }

    @Test
    fun `부하 파일은 여러 번 읽어도 같은 내용이다`() {
        val json = requireNotNull(javaClass.classLoader.getResourceAsStream("catalog/exercise-load.json")).use { String(it.readBytes(), Charsets.UTF_8) }
        val a = LoadCatalog.fromJson(json)
        val b = LoadCatalog.fromJson(json)
        assertEquals(a.explicitSlugs(), b.explicitSlugs())
        for (slug in a.explicitSlugs()) assertEquals(a.explicit(slug), b.explicit(slug), slug)
    }
}
