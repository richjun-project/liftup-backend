package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 무게 칸(DESIGN 4.2): 기본 칸, 칸 맞추기, 배운 칸, 보조 머신, 웜업, 사다리 끝. */
class Reco3LoadTest {
    private val barbell = Ladder(Load.baseSteps(LadderKind.BARBELL))
    private val stack = Ladder(Load.baseSteps(LadderKind.STACK))
    private val today = "2026-12-05"
    private val bench = "barbell-bench-press"

    @Test
    fun `장비별 기본 칸`() {
        val db = Load.baseSteps(LadderKind.DUMBBELL)
        assertEquals(listOf(1.0, 2.0, 3.0), db.take(3))
        assertTrue(db.containsAll(listOf(9.0, 10.0, 12.0, 14.0, 40.0)))
        assertFalse(db.contains(11.0))
        assertEquals(listOf(20.0, 22.5, 25.0), Load.baseSteps(LadderKind.BARBELL).take(3))
        assertEquals(10.0, Load.baseSteps(LadderKind.EZ_BAR).first())
        assertEquals(listOf(5.0, 10.0), Load.baseSteps(LadderKind.STACK).take(2))
        for (kind in LadderKind.values()) {
            val steps = Load.baseSteps(kind)
            assertEquals(steps.sorted().distinct(), steps, "$kind")
        }
    }

    @Test
    fun `칸 맞추기는 103퍼센트 이하에서 가장 큰 칸이고 위로 올림하지 않는다`() {
        assertEquals(27.5, barbell.snap(27.1))  // 27.1 × 1.03 = 27.9
        assertEquals(25.0, barbell.snap(26.0))  // 26 × 1.03 = 26.78 < 27.5
        assertEquals(25.0, barbell.snap(25.0))
        assertNull(barbell.snap(19.0))          // 빈 봉보다 가벼우면 칸이 없다
        assertEquals(20.0, barbell.snap(19.5))
    }

    @Test
    fun `위 아래 칸과 10퍼센트 낮추기`() {
        assertEquals(42.5, barbell.up(40.0))
        assertEquals(45.0, barbell.up(40.0, 2))
        assertEquals(37.5, barbell.down(40.0))
        assertNull(barbell.down(20.0))
        assertNull(barbell.up(300.0))
        assertEquals(35.0, barbell.lowerBy(40.0, 0.10))
        assertEquals(20.0, barbell.lowerBy(22.5, 0.10)) // 10% 아래 칸이 없어도 최소 한 칸은 내린다
        assertNull(barbell.lowerBy(20.0, 0.10))
    }

    @Test
    fun `처방 주변 칸은 아래 4개 위 3개`() {
        assertEquals(listOf(30.0, 32.5, 35.0, 37.5, 40.0, 42.5, 45.0, 47.5), barbell.around(40.0))
        assertEquals(listOf(20.0, 22.5, 25.0, 27.5), barbell.around(20.0))
    }

    @Test
    fun `횟수 범위 끝 — 위 칸이 없으면 가장 넓은 범위`() {
        assertEquals(18, Load.repHi(10, 100.0, null))
        assertEquals(12, Load.repHi(10, 200.0, 202.5)) // 칸이 아주 작아도 최소 2회 폭
        assertEquals(20, Load.repHi(12, 2.0, 3.0))     // 칸이 아주 커도 최대 8회 폭
    }

    @Test
    fun `쉰 뒤 낮춘 무게 — 칸이 거칠면 원래 무게를 지킨다`() {
        assertEquals(27.5, Load.snapReturn(barbell, 27.0, 30.0))
        assertEquals(20.0, Load.snapReturn(stack, 18.0, 20.0))  // 15kg 은 −25%: 너무 가볍다
        assertEquals(30.0, Load.snapReturn(stack, 31.5, 35.0))
        assertEquals(20.0, Load.snapReturn(barbell, 18.0, 20.0)) // 아래 칸이 없다
    }

    @Test
    fun `보조 머신은 실제로 드는 무게로 뒤집어 계산한다`() {
        val space = LoadSpace(LoadUnit.ASSIST, 69.0)
        assertEquals(34.0, space.toEff(35.0))
        assertEquals(35.0, space.fromEff(34.0))
        val ladder = Load.ladder(LadderKind.ASSIST, emptyList(), space)
        assertEquals(39.0, ladder.up(34.0))   // 한 칸 위 = 보조 30kg
        assertEquals(69.0, ladder.max)        // 보조 0kg
        assertTrue(ladder.steps.all { it > 0 })
    }

    @Test
    fun `보조 풀업은 범위 끝을 채우면 보조 무게를 줄인다`() {
        val h = Kit.history { session("2026-12-02") { ex("assisted-pull-up", 35.0, 17, rx = Kit.rx(35.0, 17, 10, 17), effort = Effort.OK) } }
        val rx = Reco3.exercise(Kit.input(today, history = h), Kit.id("assisted-pull-up"))
        assertEquals(ReasonCode.PROGRESS_LOAD, rx.reason.code)
        assertEquals(LoadUnit.ASSIST, rx.loadUnit)
        assertEquals(30.0, rx.loadKg)
        assertEquals(10, rx.targetReps)
        Kit.assertFeasible(rx)
    }

    @Test
    fun `보조 풀업이 너무 힘들었으면 보조 무게를 늘린다`() {
        val h = Kit.history { session("2026-12-02") { ex("assisted-pull-up", 35.0, 5, rx = Kit.rx(35.0, 10, 10, 17), effort = Effort.HARD) } }
        val rx = Reco3.exercise(Kit.input(today, history = h), Kit.id("assisted-pull-up"))
        assertEquals(ReasonCode.TOO_HEAVY_DOWN, rx.reason.code)
        assertEquals(40.0, rx.loadKg)
        Kit.assertFeasible(rx)
    }

    @Test
    fun `사용자가 기록한 칸 밖 무게를 그 장비의 칸으로 배운다`() {
        val h = Kit.history { session("2026-12-02") { ex(bench, 31.0, 10); ex("dumbbell-bench-press", 11.0, 10) } }
        val input = Kit.input(today, history = h)
        val ev = Evidence(input)
        assertTrue(ev.ladder(Kit.profileOf(bench)).contains(31.0))
        assertTrue(ev.ladder(Kit.profileOf("dumbbell-incline-bench-press")).contains(11.0)) // 같은 장비의 다른 종목에도
        assertFalse(ev.ladder(Kit.profileOf("ez-barbell-curl")).contains(31.0))             // 다른 장비에는 아니다
        val rx = Reco3.exercise(input, Kit.id(bench))
        assertEquals(31.0, rx.loadKg)
        assertEquals(11, rx.targetReps)
        assertTrue(rx.loadSteps.contains(31.0))
        Kit.assertFeasible(rx)
    }

    @Test
    fun `바벨 웜업은 빈 봉에서 시작해 50 70퍼센트로 올라간다`() {
        val p = Kit.profileOf(bench)
        assertEquals(listOf(20.0 to 10, 30.0 to 8, 45.0 to 5), Load.warmups(p, barbell, 62.5, 29))
        assertEquals(listOf(20.0 to 10), Load.warmups(p, barbell, 30.0, 29))
        assertEquals(4, Load.warmups(p, barbell, 100.0, 29).size)
        assertTrue(Load.warmups(p, barbell, 20.0, 29).isEmpty()) // 빈 봉이 본 세트면 웜업 없음
        assertTrue(Load.warmups(p, barbell, 100.0, 29).all { it.first < 100.0 && barbell.contains(it.first) })
    }

    @Test
    fun `머신 웜업은 40 65퍼센트, 가벼우면 생략, 50대 이상은 한 세트 더`() {
        val p = Kit.profileOf("cable-pulldown")
        assertEquals(listOf(10.0 to 10, 20.0 to 6), Load.warmups(p, stack, 30.0, 29))
        assertTrue(Load.warmups(p, stack, 10.0, 29).isEmpty())
        assertEquals(listOf(5.0 to 15, 10.0 to 10, 20.0 to 6), Load.warmups(p, stack, 30.0, 55))
        assertTrue(Load.warmups(Kit.profileOf("assisted-pull-up"), stack, 30.0, 29).isEmpty())
    }

    @Test
    fun `처방에서 웜업은 주력 복합에만 붙는다`() {
        val h = Kit.history { session("2026-12-02") { ex(bench, 60.0, 10, rx = Kit.rx(60.0, 10, 10, 12), effort = Effort.OK); ex("ez-barbell-curl", 30.0, 12) } }
        val input = Kit.input(today, history = h)
        assertTrue(Reco3.exercise(input, Kit.id(bench)).warmups.isNotEmpty())
        assertTrue(Reco3.exercise(input, Kit.id("ez-barbell-curl")).warmups.isEmpty())
    }

    @Test
    fun `가장 무거운 칸에서는 무게 대신 횟수를 늘린다`() {
        val h = Kit.history { session("2026-12-02") { ex("dumbbell-bench-press", 100.0, 18, rx = Kit.rx(100.0, 18, 10, 18), effort = Effort.OK) } }
        val rx = Reco3.exercise(Kit.input(today, history = h), Kit.id("dumbbell-bench-press"))
        assertEquals(100.0, rx.loadKg)
        assertEquals(19, rx.targetReps)
        assertNull(rx.stepUpKg)
        assertNull(rx.adjust!!.easyKg)
        Kit.assertFeasible(rx)
    }

    @Test
    fun `가장 가벼운 칸에서 무거웠으면 무게는 그대로 두고 표시한다`() {
        val h = Kit.history { session("2026-12-02") { ex(bench, 20.0, 5, rx = Kit.rx(20.0, 10, 10, 16), effort = Effort.HARD) } }
        val rx = Reco3.exercise(Kit.input(today, history = h), Kit.id(bench))
        assertEquals(ReasonCode.TOO_HEAVY_DOWN, rx.reason.code)
        assertEquals(20.0, rx.loadKg)
        assertTrue(rx.belowLadder)
        assertNull(rx.stepDownKg)
        assertNull(rx.adjust!!.hardKg)
        Kit.assertFeasible(rx)
    }

    @Test
    fun `덤벨 종목의 무게는 한 손 기준이고 앞뒤 칸이 실제 덤벨이다`() {
        val h = Kit.history { session("2026-12-02") { ex("dumbbell-bench-press", 10.0, 10, rx = Kit.rx(10.0, 10, 10, 18), effort = Effort.OK) } }
        val rx = Reco3.exercise(Kit.input(today, history = h), Kit.id("dumbbell-bench-press"))
        assertEquals(LoadUnit.PER_HAND, rx.loadUnit)
        assertEquals(10.0, rx.loadKg)
        assertEquals(9.0, rx.stepDownKg)
        assertEquals(12.0, rx.stepUpKg)
        assertEquals(18, rx.repHi) // 10 → 12kg 은 20% 점프라 횟수를 넉넉히 채운 뒤 올린다
    }

    @Test
    fun `무게 표기`() {
        assertEquals("27.5kg", ReasonText.kg(27.5))
        assertEquals("10kg", ReasonText.kg(10.0))
        assertEquals("1.25kg", ReasonText.kg(1.25))
    }
}
