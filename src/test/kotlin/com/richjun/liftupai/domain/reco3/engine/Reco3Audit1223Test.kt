package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 12-23 점검에서 재현한 결함의 회귀 테스트(DESIGN 16장). */
class Reco3Audit1223Test {
    private val bench = "barbell-bench-press"
    private val advanced = Kit.beginnerMale.copy(level = Level.ADVANCED, weightKg = 57.0)
    private fun rx(input: EngineInput, slug: String) = Reco3.exercise(input, Kit.id(slug)).also(Kit::assertFeasible)

    /** 2026-12-18 한 세션(세트별 무게·횟수) 뒤 12-21 처방 */
    private fun after(
        loads: List<Double>, reps: List<Int>, rxKg: Double, target: Int = 8, first: Effort? = null, slug: String = bench,
        profile: ProfileSnapshot = advanced,
    ): ExerciseRx {
        val h = Kit.history {
            session("2026-12-18") { ex(slug, loads[0], reps[0], rx = Kit.rx(rxKg, target, 8, 12), loadsEach = loads, repsEach = reps, first = first) }
        }
        return rx(Kit.input("2026-12-21", profile = profile, history = h), slug)
    }

    @Test fun `one of three sets done does not raise the load`() {
        val h = Kit.history {
            session("2026-12-18") {
                ex(bench, 60.0, 12, sets = 1, rx = Kit.rx(60.0, 12, 8, 12))
                ex(bench, 60.0, 4, sets = 2, completed = false, rx = Kit.rx(60.0, 12, 8, 12))
            }
        }
        assertEquals(60.0, rx(Kit.input("2026-12-21", history = h), bench).loadKg)
    }

    @Test fun `half of the sets done still progresses`() {
        val h = Kit.history {
            session("2026-12-18") {
                ex(bench, 60.0, 12, sets = 2, rx = Kit.rx(60.0, 12, 8, 12))
                ex(bench, 60.0, 12, sets = 2, completed = false, rx = Kit.rx(60.0, 12, 8, 12))
            }
        }
        assertEquals(62.5, rx(Kit.input("2026-12-21", history = h), bench).loadKg)
    }

    @Test fun `weighted pull-ups are never told to regress`() {
        val h = Kit.history { session("2026-12-18") { ex("chin-up", 30.0, 5, sets = 4) } }
        val r = rx(Kit.input("2026-12-21", profile = advanced, history = h), "chin-up")
        assertNotEquals(ReasonCode.TOO_HEAVY_DOWN, r.reason.code)
        assertEquals(5, r.targetReps)
    }

    @Test fun `bodyweight records do not fill a 300 day gap of a barbell lift`() {
        val h = Kit.history {
            session("2026-02-20") { ex("barbell-full-squat", 140.0, 8, rx = Kit.rx(140.0, 8, 8, 10), effort = Effort.OK) }
            session("2026-12-18") { ex("bodyweight-squat", 0.0, 10) }
        }
        val r = rx(Kit.input("2026-12-21", profile = advanced.copy(age = 63), history = h), "barbell-full-squat")
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, r.reason.code)
        assertTrue(r.loadKg!! <= 140.0 * 0.8, "${r.loadKg}")
    }

    @Test fun `own gap over 112 days reduces even when the family was trained`() {
        val h = Kit.history {
            session("2026-06-01") { ex("barbell-full-squat", 100.0, 8, rx = Kit.rx(100.0, 8, 8, 10), effort = Effort.OK) }
            session("2026-12-18") { ex("leg-press-machine-normal-stance", 120.0, 10, rx = Kit.rx(120.0, 10, 10, 12)) }
        }
        assertTrue(rx(Kit.input("2026-12-21", profile = advanced, history = h), "barbell-full-squat").loadKg!! <= 80.0)
    }

    @Test fun `warm-ups drop sets and reverse pyramids keep the working weight`() {
        // 워밍업 → 본 세트(운영 524): 처방 65 를 못 채웠으니 다시
        assertEquals(65.0, after(listOf(20.0, 50.0, 65.0, 65.0), listOf(5, 5, 6, 5), 65.0).loadKg)
        // 뒤의 백오프(50×8)는 기준이 아니다
        assertEquals(65.0, after(listOf(20.0, 50.0, 65.0, 65.0, 65.0, 50.0), listOf(5, 5, 6, 4, 4, 8), 65.0).loadKg)
        // 워밍업이 본 세트보다 많아도 본 무게
        assertTrue(after(listOf(20.0, 20.0, 65.0), listOf(10, 8, 8), 65.0).loadKg!! >= 65.0)
        // 마지막 드롭세트
        assertTrue(after(listOf(65.0, 30.0), listOf(8, 10), 65.0).loadKg!! >= 65.0)
        // 역피라미드
        assertTrue(after(listOf(80.0, 70.0, 60.0), listOf(8, 8, 8), 80.0).loadKg!! >= 80.0)
    }

    @Test fun `easy on a warm-up set does not raise the working weight`() {
        val r = after(listOf(20.0, 65.0, 65.0), listOf(10, 8, 8), 65.0, first = Effort.EASY)
        assertTrue(r.loadKg!! <= 67.5, "${r.loadKg}")
    }

    @Test fun `hard on the first set keeps the lowered weight`() {
        assertEquals(60.0, after(listOf(65.0, 60.0, 60.0), listOf(8, 8, 8), 65.0, first = Effort.HARD).loadKg)
    }

    @Test fun `assisted history survives a missing body weight`() {
        val profile = ProfileSnapshot(sex = Sex.FEMALE, age = 30, weightKg = null, level = Level.BEGINNER, locale = "ko")
        val h = Kit.history { session("2026-12-18") { ex("assisted-dip-machine", 60.0, 10, rx = Kit.rx(60.0, 10, 8, 12), effort = Effort.OK) } }
        assertNotEquals(ReasonCode.COLD_START, rx(Kit.input("2026-12-21", profile = profile, history = h), "assisted-dip-machine").reason.code)
    }

    @Test fun `a session logged with zero weight still advances the rotation`() {
        val plan = Kit.plan(Kit.day(1, "A", "UPPER", bench, "dumbbell-bench-press"), Kit.day(2, "B", "LOWER", "barbell-full-squat"))
        val h = Kit.history { session("2026-12-18", day = 1) { ex(bench, 0.0, 10); ex("dumbbell-bench-press", 0.0, 10) } }
        assertEquals(2, Reco3.nextDay(Kit.input("2026-12-21", history = h, plan = plan)).dayNumber)
    }

    @Test fun `one refused dumbbell does not remove every heavier dumbbell`() {
        val h = Kit.history { session("2026-12-18") { ex("dumbbell-bench-press", 20.0, 10, rx = Kit.rx(22.0, 8, 8, 10), effort = Effort.EASY) } }
        val r = rx(Kit.input("2026-12-21", profile = Kit.beginnerMale.copy(level = Level.INTERMEDIATE), history = h), "dumbbell-bench-press")
        assertNotNull(r.stepUpKg)
    }

    @Test fun `fuzz - never throws or prescribes infeasible numbers`() {
        val rnd = java.util.Random(1223)
        val slugs = Kit.rows.map { it.ref.slug }
        val weights = listOf(-5.0, 0.0, 0.25, 1.0, 4.54, 10.125, 20.0, 22.679, 60.0, 300.0, 601.0, 1e9, Double.NaN, Double.POSITIVE_INFINITY)
        val reps = listOf(-1, 0, 1, 2, 3, 8, 12, 30, 51, 301, 7200, 100000)
        repeat(20000) {
            val slug = slugs[rnd.nextInt(slugs.size)]
            val profile = ProfileSnapshot(
                sex = Sex.entries[rnd.nextInt(Sex.entries.size)], age = listOf(null, 10, 15, 30, 60, 100)[rnd.nextInt(6)],
                weightKg = listOf(null, 25.0, 30.0, 69.853, 300.0)[rnd.nextInt(5)], level = Level.entries[rnd.nextInt(Level.entries.size)],
                goal = Goal.entries[rnd.nextInt(Goal.entries.size)], locale = listOf("ko", "ja", "en")[rnd.nextInt(3)],
            )
            val h = Kit.history {
                var day = java.time.LocalDate.parse("2025-10-01")
                repeat(rnd.nextInt(5)) {
                    day = day.plusDays(rnd.nextInt(120).toLong())
                    session(day.toString()) {
                        val n = 1 + rnd.nextInt(4)
                        val rx = if (rnd.nextBoolean()) Kit.rx(weights[rnd.nextInt(9)], 1 + rnd.nextInt(30), 3 + rnd.nextInt(10), 12 + rnd.nextInt(10)) else null
                        ex(slug, 0.0, 0, completed = rnd.nextInt(5) != 0, rx = rx,
                            loadsEach = List(n) { weights[rnd.nextInt(weights.size)] }, repsEach = List(n) { reps[rnd.nextInt(reps.size)] },
                            effort = listOf(null, Effort.EASY, Effort.OK, Effort.HARD)[rnd.nextInt(4)],
                            first = listOf(null, Effort.EASY, Effort.OK, Effort.HARD)[rnd.nextInt(4)])
                    }
                }
            }
            val input = Kit.input("2026-12-23", profile = profile, history = h)
            rx(input, slug)
            Reco3.strength(input)
        }
    }
}

/** 운영 사례(개인정보 없는 합성 이력): 첫 처방은 실제로 든 무게를 넘지 않고, 너무 가볍지도 않다. */
class Reco3Audit1223CalibrationTest {
    private val advanced = ProfileSnapshot(sex = Sex.MALE, age = 30, weightKg = 57.0, heightCm = 172.0, level = Level.ADVANCED, goal = Goal.MUSCLE, locale = "ko")

    private val history = Kit.history {
        session("2026-12-13") {
            ex("barbell-bench-press", 65.0, 6, rx = Kit.rx(20.0, 8, 8, 10, ReasonCode.COLD_START))
            ex("barbell-bent-over-row-pronated-grip", 40.0, 8, rx = Kit.rx(20.0, 8, 8, 10, ReasonCode.COLD_START))
            ex("ez-barbell-curl", 21.0, 13, rx = Kit.rx(10.0, 12, 10, 14, ReasonCode.COLD_START))
        }
        session("2026-12-15") { ex("barbell-bench-press", 65.0, 6, rx = Kit.rx(65.0, 8, 8, 10, ReasonCode.RETRY)) }
    }

    private fun first(slug: String) =
        Reco3.exercise(Kit.input("2026-12-16", profile = advanced, history = history), Kit.id(slug)).also(Kit::assertFeasible).loadKg!!

    @Test fun `shoulder press and incline bench reflect the proven bench`() {
        assertTrue(first("dumbbell-seated-shoulder-press") in 8.4..12.0, "${first("dumbbell-seated-shoulder-press")}")
        assertTrue(first("barbell-incline-bench-press") in (41.3 * 0.8)..41.3, "${first("barbell-incline-bench-press")}")
    }

    @Test fun `beginner machine cold start stays between the old 5kg and what was lifted`() {
        val h = Kit.history { session("2026-12-01") { ex("barbell-bench-press", 30.0, 10) } }
        for (slug in listOf("seated-row-machine", "lat-pull-down-wide-grip")) {
            val load = Reco3.exercise(Kit.input("2026-12-05", profile = Kit.beginnerMale, history = h), Kit.id(slug)).loadKg!!
            assertTrue(load in 10.0..20.0, "$slug $load")
        }
    }
}
