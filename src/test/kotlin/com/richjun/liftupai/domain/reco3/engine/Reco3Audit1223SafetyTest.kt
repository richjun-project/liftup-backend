package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 12-23 교차 리뷰(Astra)·팀 추가 항목의 회귀 테스트(DESIGN 16장). */
class Reco3Audit1223SafetyTest {
    private val bench = "barbell-bench-press"
    private val intermediate = Kit.beginnerMale.copy(level = Level.INTERMEDIATE, weightKg = 80.0)
    private fun rx(input: EngineInput, slug: String) = Reco3.exercise(input, Kit.id(slug)).also(Kit::assertFeasible)
    private fun on(history: List<PerformedSet>, slug: String = bench, today: String = "2026-12-21", profile: ProfileSnapshot = intermediate, plan: PlanSnapshot? = null) =
        rx(Kit.input(today, profile = profile, history = history, plan = plan), slug)

    @Test fun `A10 assisted machine reasons talk about the assistance`() {
        for ((locale, word) in listOf("ko" to "보조", "ja" to "補助", "en" to "assist")) {
            val h = Kit.history { session("2026-12-18") { ex("assisted-pull-up", 40.0, 25, rx = Kit.rx(40.0, 12, 8, 12), effort = Effort.OK) } }
            val r = on(h, "assisted-pull-up", profile = intermediate.copy(locale = locale))
            assertTrue(r.loadKg!! < 40.0, "${r.loadKg}")
            assertTrue(r.reason.text.contains(word), r.reason.text)
        }
    }

    @Test fun `A11 a one set tour session gives no family evidence and does not count as a trained day`() {
        val tour = Kit.history { session("2026-12-18") { ex(bench, 60.0, 8, sets = 1) } }
        val other = on(tour, "barbell-incline-bench-press")
        assertEquals(ReasonCode.COLD_START, other.reason.code)
        // 8주 쉰 덤벨 벤치: 어제 바벨 벤치 한 세트가 감량을 지우지 않는다
        val h = Kit.history {
            session("2026-10-20") { ex("dumbbell-bench-press", 30.0, 8, rx = Kit.rx(30.0, 8, 8, 12), effort = Effort.OK) }
            session("2026-12-20") { ex(bench, 60.0, 8, sets = 1) }
        }
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, on(h, "dumbbell-bench-press").reason.code)
        // 그 종목 자체의 기록은 남는다
        assertNotEquals(ReasonCode.COLD_START, on(tour).reason.code)
    }

    @Test fun `A1 linked absurd record is not learned`() {
        val h = Kit.history {
            session("2026-12-11") { ex(bench, 40.0, 10, rx = Kit.rx(40.0, 10, 8, 12), effort = Effort.OK) }
            session("2026-12-18") { ex(bench, 500.0, 10, sets = 2, rx = Kit.rx(40.0, 10, 8, 12)) }
        }
        assertTrue(on(h).loadKg!! <= 45.0, "${on(h).loadKg}")
        // 첫 기록이어도
        val first = Kit.history { session("2026-12-18") { ex(bench, 500.0, 10, sets = 2, rx = Kit.rx(40.0, 10, 8, 12)) } }
        assertTrue(on(first).loadKg!! <= 60.0, "${on(first).loadKg}")
    }

    @Test fun `A1 a heavy record repeated in a later session is accepted`() {
        val h = Kit.history {
            session("2026-12-11") { ex(bench, 100.0, 8, rx = Kit.rx(40.0, 10, 8, 12)) }
            session("2026-12-18") { ex(bench, 100.0, 8, rx = Kit.rx(40.0, 10, 8, 12)) }
        }
        assertTrue(on(h).loadKg!! >= 95.0, "${on(h).loadKg}")
    }

    @Test fun `A2 cautious user below the lowest rung is flagged below ladder`() {
        val teen = Kit.beginnerMale.copy(age = 14, weightKg = 40.0)
        val h = Kit.history { session("2026-12-18") { ex(bench, 20.0, 1, sets = 1, rx = Kit.rx(20.0, 10, 8, 12), effort = Effort.HARD) } }
        assertTrue(on(h, profile = teen).belowLadder)
        val max = Kit.input("2026-12-21", profile = teen, workingWeights = listOf(WorkingWeight(Kit.id(bench), 20.0, 1, Kit.d("2026-12-18"))))
        assertTrue(rx(max, bench).belowLadder)
    }

    @Test fun `A3 beginner front squat stays within 15 percent on the easy chip and next session`() {
        val p = Kit.beginnerMale.copy(weightKg = 80.0)
        val cold = on(emptyList(), "barbell-front-squats", profile = p)
        cold.adjust?.easyKg?.let { assertTrue(it <= cold.loadKg!! * 1.15 + 0.01, "$it from ${cold.loadKg}") }
        val h = Kit.history { session("2026-12-18") { ex("barbell-front-squats", 40.0, 20, rx = Kit.rx(40.0, 10, 8, 12), effort = Effort.EASY) } }
        assertTrue(on(h, "barbell-front-squats", profile = p).loadKg!! <= 46.0)
    }

    @Test fun `A4 first set easy does not double a small dumbbell`() {
        val teen = Kit.beginnerMale.copy(age = 14, weightKg = 50.0)
        val r = on(emptyList(), "dumbbell-seated-lateral-raise", profile = teen)
        r.adjust?.easyKg?.let { assertTrue(it <= r.loadKg!! * 1.5, "${r.loadKg} -> $it") }
    }

    @Test fun `A5 one wild failed set does not pull the weight to the midpoint`() {
        val senior = intermediate.copy(age = 65)
        val h = Kit.history {
            session("2026-12-18") { ex(bench, 40.0, 10, rx = Kit.rx(40.0, 10, 8, 12), effort = Effort.HARD, loadsEach = listOf(40.0, 40.0, 100.0), repsEach = listOf(10, 10, 1)) }
        }
        assertTrue(on(h, profile = senior).loadKg!! <= 45.0, "${on(h, profile = senior).loadKg}")
    }

    @Test fun `A6 easy does not jump back to a recently missed big rung`() {
        val slug = "chest-press-machine"
        val h = Kit.history {
            session("2026-12-14") { ex(slug, 10.0, 4, rx = Kit.rx(10.0, 10, 10, 14)) }
            session("2026-12-18") { ex(slug, 5.0, 18, rx = Kit.rx(5.0, 18, 10, 18), effort = Effort.EASY) }
        }
        assertEquals(5.0, on(h, slug).loadKg)
    }

    @Test fun `A7 a failed comeback is not followed by an increase`() {
        for (failed in listOf(Triple(false, 8, Effort.HARD), Triple(true, 0, null), Triple(false, 0, Effort.HARD))) {
            val h = Kit.history {
                session("2026-10-30") { ex(bench, 100.0, 10, rx = Kit.rx(100.0, 10, 8, 10), effort = Effort.OK) }
                session("2026-12-18") { ex(bench, 90.0, failed.second, completed = failed.first, rx = Kit.rx(90.0, 8, 8, 10, ReasonCode.RETURN_AFTER_BREAK, base = 100.0), effort = failed.third) }
            }
            val r = on(h)
            assertTrue(r.loadKg!! <= 90.0, "$failed -> ${r.loadKg} ${r.reason.code}")
            // 범위 시작(8회)에도 못 미친 0회는 그 무게도 무거웠다 — 한 칸 내린다. 8회를 적고 '힘들었어요'만 누른 것은 그 무게에 머문다.
            if (failed.second == 0) {
                assertTrue(r.loadKg!! < 90.0 - 0.005, "$failed -> ${r.loadKg}")
                assertTrue(r.loadKg!! >= 90.0 * 0.75 - 0.005, "$failed -> ${r.loadKg}")
                assertEquals(ReasonCode.TOO_HEAVY_DOWN, r.reason.code, "$failed")
                assertTrue(r.reason.text.contains(r.loadKg!!.let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() }), r.reason.text)
            } else {
                assertEquals(90.0, r.loadKg!!, 0.005, "$failed")
            }
        }
    }

    @Test fun `A17 two and three year breaks lower more than one year`() {
        fun after(date: String) = on(Kit.history { session(date) { ex(bench, 100.0, 8, rx = Kit.rx(100.0, 8, 8, 10), effort = Effort.OK) } }).loadKg!!
        val oneYear = after("2025-12-01")   // 약 380일
        val twoYears = after("2024-12-01")  // 약 745일
        assertTrue(oneYear <= 70.0 + 0.005, "1년: $oneYear")
        assertTrue(twoYears <= 65.0 + 0.005 && twoYears < oneYear + 0.005, "2년: $twoYears")
    }

    @Test fun `A13 a lighter second block of the same exercise does not replace the working weight`() {
        val h = Kit.history {
            session("2026-12-18") {
                ex(bench, 60.0, 10, sets = 2, rx = Kit.rx(60.0, 10, 8, 12))
                ex(bench, 40.0, 10, sets = 2, rx = Kit.rx(60.0, 10, 8, 12))
            }
        }
        assertTrue(on(h).loadKg!! >= 60.0)
    }

    @Test fun `A17 the four hundredth day is not a cold start`() {
        val h = Kit.history { session("2025-11-01") { ex(bench, 100.0, 8, rx = Kit.rx(100.0, 8, 8, 10), effort = Effort.OK) } }
        val r = on(h, profile = Kit.beginnerMale.copy(weightKg = 69.0))
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, r.reason.code)
    }

    @Test fun `A24 a day whose exercises were deleted is not recommended forever`() {
        val plan = Kit.plan(PlanDay(1, "A", "UPPER", emptyList()), Kit.day(2, "B", "LOWER", "barbell-full-squat"))
        assertEquals(2, Reco3.nextDay(Kit.input("2026-12-21", plan = plan)).dayNumber)
    }

    @Test fun `A20 paused reps are not holds and a single dumbbell pullover is a total weight`() {
        assertEquals(LoadUnit.TOTAL, on(emptyList(), "dumbbell-goblet-2-sec-hold-squat").loadUnit)
        assertEquals(LoadUnit.TOTAL, on(emptyList(), "dumbbell-pullover").loadUnit)
    }

    @Test fun `G2 an overcome failure no longer blocks the search`() {
        fun history(overcome: Boolean) = Kit.history {
            session("2026-10-01") { ex(bench, 30.0, 4, rx = Kit.rx(30.0, 10, 8, 12)) }
            session("2026-12-11") { ex(bench, if (overcome) 40.0 else 25.0, 10, rx = Kit.rx(if (overcome) 40.0 else 25.0, 10, 8, 12), effort = Effort.EASY) }
            session("2026-12-18") { ex(bench, if (overcome) 40.0 else 25.0, 10, rx = Kit.rx(if (overcome) 40.0 else 25.0, 10, 8, 12), effort = Effort.EASY, first = Effort.EASY) }
        }
        assertTrue(on(history(true)).loadKg!! >= 45.0, "${on(history(true)).loadKg}")
    }
}
