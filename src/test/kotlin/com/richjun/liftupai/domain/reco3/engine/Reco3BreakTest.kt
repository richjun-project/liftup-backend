package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 쉬고 돌아왔을 때(DESIGN 4.4): 감량표, 임시 감량과 복귀, 감량이 겹치지 않음. */
class Reco3BreakTest {
    private val bench = "barbell-bench-press"

    private fun benchAt(date: String, load: Double = 30.0, reps: Int = 10) =
        Kit.history { session(date) { ex(bench, load, reps, rx = Kit.rx(load, reps, 10, 14), effort = Effort.OK) } }

    private fun rx(today: String, h: List<PerformedSet>, slug: String = bench) =
        Reco3.exercise(Kit.input(today, history = h), Kit.id(slug)).also { Kit.assertFeasible(it) }

    @Test
    fun `감량표의 경계값`() {
        val expected = mapOf(0L to 0.0, 13L to 0.0, 14L to 0.05, 27L to 0.05, 28L to 0.10, 55L to 0.10, 56L to 0.15, 111L to 0.15, 112L to 0.20, 223L to 0.20, 224L to 0.25, 364L to 0.25, 365L to 0.30, 729L to 0.30, 730L to 0.35, 1000L to 0.35)
        for ((days, pct) in expected) assertEquals(pct, Break.pct(days), "days=$days")
        assertEquals(0.0, Break.pct(null))
    }

    @Test
    fun `4주 이상 쉬면 세트를 하나 줄이고(최소 2), 8주 이상이면 첫 세트를 확인한다`() {
        assertEquals(3, Break.sets(3, 27))
        assertEquals(2, Break.sets(3, 28))
        assertEquals(3, Break.sets(4, 60))
        assertEquals(2, Break.sets(2, 200))
        assertFalse(Break.askFirstSet(55))
        assertTrue(Break.askFirstSet(56))
        assertFalse(Break.askFirstSet(null))
        assertEquals(6, Break.weeks(42))
        assertEquals(1, Break.weeks(2))
    }

    @Test
    fun `13일까지는 쉰 것으로 치지 않는다`() {
        val r = rx("2026-11-14", benchAt("2026-11-01"))
        assertEquals(ReasonCode.PROGRESS_REPS, r.reason.code)
        assertEquals(30.0, r.loadKg)
        assertNull(r.baseLoadKg)
    }

    @Test
    fun `2주에서 4주 사이는 5퍼센트만 낮춘다`() {
        val r = rx("2026-11-21", benchAt("2026-11-01", load = 40.0))
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, r.reason.code)
        assertEquals(37.5, r.loadKg)
        assertEquals(40.0, r.baseLoadKg)
        assertEquals("5", r.reason.params["pct"])
    }

    @Test
    fun `6주 만이면 10퍼센트 낮추고 원래 무게를 기억한다`() {
        val r = rx("2026-11-21", benchAt("2026-10-10"))
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, r.reason.code)
        assertEquals(27.5, r.loadKg)
        assertEquals(30.0, r.baseLoadKg)
        assertEquals(10, r.targetReps)
        assertEquals("6", r.reason.params["weeks"])
        assertTrue(r.reason.text.contains("6주") && r.reason.text.contains("10%"), r.reason.text)
    }

    @Test
    fun `낮춘 무게는 지난 무게의 75퍼센트 아래로 내려가지 않는다(5개월 반)`() {
        val r = rx("2026-12-05", benchAt("2026-06-18", load = 60.0))
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, r.reason.code)
        assertEquals(47.5, r.loadKg) // 170일 → −20%
        assertEquals(60.0, r.baseLoadKg)
        assertTrue(r.askFirstSet)
    }

    @Test
    fun `쉰 기간은 종목이 아니라 같은 계열을 마지막으로 한 날부터 센다`() {
        val h = benchAt("2026-10-10") + Kit.history { session("2026-11-18", id = 5) { ex("dumbbell-bench-press", 10.0, 10) } }
        val r = rx("2026-11-21", h)
        assertEquals(30.0, r.loadKg) // 덤벨 벤치를 3일 전에 했으니 낮추지 않는다
        assertNull(r.baseLoadKg)
    }

    @Test
    fun `다른 계열만 했으면 쉰 것이다`() {
        val h = benchAt("2026-10-10") + Kit.history { session("2026-11-18", id = 5) { ex("barbell-full-squat", 40.0, 10) } }
        val r = rx("2026-11-21", h)
        assertEquals(27.5, r.loadKg)
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, r.reason.code)
    }

    @Test
    fun `낮춘 무게를 무리 없이 마치면 다음에는 원래 무게로 돌아간다`() {
        val h = benchAt("2026-10-10") + Kit.history {
            session("2026-11-21", id = 5) { ex(bench, 27.5, 10, rx = Kit.rx(27.5, 10, 10, 14, ReasonCode.RETURN_AFTER_BREAK, base = 30.0)) }
        }
        val r = rx("2026-11-24", h)
        assertEquals(ReasonCode.RETURN_UP, r.reason.code)
        assertEquals(30.0, r.loadKg)
        assertNull(r.baseLoadKg)
    }

    @Test
    fun `원래 무게가 멀면 한 번에 두 칸까지만 돌아가고 남은 거리를 기억한다`() {
        val h = benchAt("2026-06-18", load = 60.0) + Kit.history {
            session("2026-12-02", id = 5) { ex(bench, 47.5, 10, rx = Kit.rx(47.5, 10, 10, 13, ReasonCode.RETURN_AFTER_BREAK, base = 60.0)) }
        }
        val r = rx("2026-12-05", h)
        assertEquals(ReasonCode.RETURN_UP, r.reason.code)
        assertEquals(52.5, r.loadKg)
        assertEquals(60.0, r.baseLoadKg)
    }

    @Test
    fun `낮춘 무게도 힘들었으면 그 무게에 머문다`() {
        val h = benchAt("2026-10-10") + Kit.history {
            session("2026-11-21", id = 5) { ex(bench, 27.5, 10, rx = Kit.rx(27.5, 10, 10, 14, ReasonCode.RETURN_AFTER_BREAK, base = 30.0), effort = Effort.HARD) }
        }
        val r = rx("2026-11-24", h)
        assertEquals(ReasonCode.HARD_HOLD, r.reason.code)
        assertEquals(27.5, r.loadKg)
        assertEquals(30.0, r.baseLoadKg)
    }

    @Test
    fun `낮춘 무게가 쉬웠어도 원래 무게를 넘겨 올리지 않는다`() {
        val h = benchAt("2026-10-10") + Kit.history {
            session("2026-11-21", id = 5) { ex(bench, 27.5, 10, rx = Kit.rx(27.5, 10, 10, 14, ReasonCode.RETURN_AFTER_BREAK, base = 30.0), effort = Effort.EASY) }
        }
        val r = rx("2026-11-24", h)
        assertEquals(30.0, r.loadKg)
    }

    @Test
    fun `감량은 겹치지 않는다 — 낮춘 무게를 마친 뒤 또 쉬어도 원래 무게에서 한 번만 낮춘다`() {
        val h = benchAt("2026-08-01") + Kit.history {
            session("2026-09-12", id = 5) { ex(bench, 27.5, 10, rx = Kit.rx(27.5, 10, 10, 14, ReasonCode.RETURN_AFTER_BREAK, base = 30.0)) }
        }
        val r = rx("2026-10-24", h)
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, r.reason.code)
        assertEquals(27.5, r.loadKg) // 27.5 × 0.9 = 25 가 아니다
        assertEquals(30.0, r.baseLoadKg)
    }

    @Test
    fun `머신은 칸이 거칠어 10퍼센트 아래 칸이 너무 가벼우면 원래 무게를 지킨다`() {
        val h = Kit.history { session("2026-10-10") { ex("cable-pulldown", 20.0, 12, rx = Kit.rx(20.0, 12, 10, 18), effort = Effort.OK) } }
        val r = rx("2026-11-21", h, "cable-pulldown")
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, r.reason.code)
        assertEquals(20.0, r.loadKg)
        assertNull(r.baseLoadKg)
        assertFalse(r.reason.text.contains("null"))
    }

    @Test
    fun `이 종목만 오랜만이고 계열은 계속 했으면 지난 무게 그대로 시작한다`() {
        val h = benchAt("2026-10-10") + Kit.history {
            session("2026-11-10", id = 5) { ex("dumbbell-bench-press", 10.0, 10) }
            session("2026-11-19", id = 6) { ex("dumbbell-bench-press", 10.0, 11) }
        }
        val r = rx("2026-11-21", h)
        assertEquals(30.0, r.loadKg)
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, r.reason.code)
        assertEquals("same", r.reason.params["variant"])
    }

    @Test
    fun `쉰 뒤 처음 하는 종목은 환산값에서도 낮춰 시작한다`() {
        val h = Kit.history {
            for (d in listOf("2026-10-01", "2026-10-04", "2026-10-07")) session(d) { ex(bench, 60.0, 10, rx = Kit.rx(60.0, 10, 10, 12), effort = Effort.OK) }
        }
        val fresh = Reco3.exercise(Kit.input("2026-10-09", history = h), Kit.id("dumbbell-bench-press"))
        val later = Reco3.exercise(Kit.input("2026-12-05", history = h), Kit.id("dumbbell-bench-press"))
        assertEquals(ReasonCode.TRANSFER, later.reason.code)
        assertTrue(later.loadKg!! < fresh.loadKg!!, "${later.loadKg} vs ${fresh.loadKg}")
    }
}
