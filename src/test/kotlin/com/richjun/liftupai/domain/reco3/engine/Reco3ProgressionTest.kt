package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** [A] 지난번에서 한 걸음(DESIGN 4.2). 초보 남성의 바벨 벤치(범위 시작 10회, 40kg 에서 범위 끝 13회). */
class Reco3ProgressionTest {
    private val today = "2026-12-05"
    private val bench = "barbell-bench-press"

    /** (날짜, 무게, 횟수, 지난 목표, 피드백, 처방 코드) 순서의 벤치 세션들로 다음 처방을 구한다. */
    private class S(val date: String, val load: Double, val reps: Int, val target: Int = reps, val effort: Effort? = Effort.OK,
                    val code: ReasonCode = ReasonCode.PROGRESS_REPS, val rxLoad: Double = load, val base: Double? = null, val first: Effort? = null)

    private fun next(vararg ss: S): ExerciseRx {
        val h = Kit.history {
            for (s in ss) session(s.date) { ex(bench, s.load, s.reps, rx = Kit.rx(s.rxLoad, s.target, 10, 13, s.code, s.base), effort = s.effort, first = s.first) }
        }
        return Reco3.exercise(Kit.input(today, history = h), Kit.id(bench)).also { Kit.assertFeasible(it) }
    }

    @Test
    fun `목표를 채우면 같은 무게로 1회 더`() {
        val rx = next(S("2026-12-02", 40.0, 10))
        assertEquals(ReasonCode.PROGRESS_REPS, rx.reason.code)
        assertEquals(40.0, rx.loadKg)
        assertEquals(11, rx.targetReps)
        assertEquals(10, rx.repLo)
        assertEquals(13, rx.repHi)
        assertTrue(rx.reason.text.contains("40kg") && rx.reason.text.contains("11회"), rx.reason.text)
    }

    @Test
    fun `범위 끝까지 채우면 한 칸 올리고 처음 횟수로`() {
        val rx = next(S("2026-12-02", 40.0, 13))
        assertEquals(ReasonCode.PROGRESS_LOAD, rx.reason.code)
        assertEquals(42.5, rx.loadKg)
        assertEquals(10, rx.targetReps)
        assertTrue(rx.reason.text.contains("42.5kg"), rx.reason.text)
    }

    @Test
    fun `쉬웠다고 하면 10퍼센트 안에서 올린다 — 첫 세트도 끝도 쉬웠으면 크게`() {
        // 13장 5-3: "쉬웠다" 한 번은 잘못 누른 것일 수 있어 10% 안(최소 한 칸). 두 신호가 겹치면 아직 무게를 찾는 중이다 → 35% 안.
        val once = next(S("2026-12-02", 40.0, 10, effort = Effort.EASY))
        assertEquals(ReasonCode.EASY_UP, once.reason.code)
        assertEquals(42.5, once.loadKg)
        val twice = next(S("2026-12-02", 40.0, 10, effort = Effort.EASY, first = Effort.EASY))
        assertEquals(ReasonCode.EASY_UP, twice.reason.code)
        assertEquals(52.5, twice.loadKg)
        assertTrue(twice.askFirstSet)
        val settled = next(S("2026-11-26", 40.0, 10), S("2026-11-29", 40.0, 11), S("2026-12-02", 40.0, 12, effort = Effort.EASY))
        assertEquals(ReasonCode.EASY_UP, settled.reason.code)
        assertEquals(42.5, settled.loadKg)
        assertEquals(10, settled.targetReps)
    }

    @Test
    fun `두 칸 올리기는 20퍼센트를 넘지 않는다`() {
        val h = Kit.history { session("2026-12-02") { ex("dumbbell-bench-press", 10.0, 10, rx = Kit.rx(10.0, 10, 10, 18), effort = Effort.EASY) } }
        val rx = Reco3.exercise(Kit.input(today, history = h), Kit.id("dumbbell-bench-press"))
        assertEquals(ReasonCode.EASY_UP, rx.reason.code)
        assertEquals(12.0, rx.loadKg) // 14kg 은 +40%
    }

    @Test
    fun `범위 끝보다 2회 넘게 했으면 피드백이 없어도 올린다`() {
        val rx = next(S("2026-12-02", 40.0, 15, target = 10, effort = null))
        assertEquals(ReasonCode.EASY_UP, rx.reason.code)
        assertTrue(rx.loadKg!! > 40.0)
        assertTrue(rx.reason.text.contains("15회"), rx.reason.text)
    }

    @Test
    fun `힘들었지만 목표를 채웠으면 그대로 한 번 더`() {
        val rx = next(S("2026-12-02", 40.0, 11, effort = Effort.HARD))
        assertEquals(ReasonCode.HARD_HOLD, rx.reason.code)
        assertEquals(40.0, rx.loadKg)
        assertEquals(11, rx.targetReps)
    }

    @Test
    fun `조금 모자랐으면 같은 무게로 한 만큼을 다시 목표로`() {
        val rx = next(S("2026-12-02", 40.0, 11, target = 12, effort = null))
        assertEquals(ReasonCode.RETRY, rx.reason.code)
        assertEquals(40.0, rx.loadKg)
        assertEquals(11, rx.targetReps)
    }

    @Test
    fun `힘들었고 첫 세트부터 목표를 못 채웠으면 첫 세트 횟수로 계산한 무게로 낮춘다`() {
        // 13장 5-1: 고정 10% 가 아니라 한 만큼으로 계산한다. 40kg × 10회가 한계 → 10회를 여유 2회로 할 무게 38.1kg → 37.5kg.
        val rx = next(S("2026-12-02", 40.0, 10, target = 12, effort = Effort.HARD))
        assertEquals(ReasonCode.TOO_HEAVY_DOWN, rx.reason.code)
        assertEquals(37.5, rx.loadKg)
        assertEquals(10, rx.targetReps)
    }

    @Test
    fun `범위 시작보다 2회 넘게 모자라면 피드백이 없어도 낮춘다`() {
        val rx = next(S("2026-12-02", 40.0, 7, target = 10, effort = null))
        assertEquals(ReasonCode.TOO_HEAVY_DOWN, rx.reason.code)
        assertEquals(35.0, rx.loadKg)
    }

    @Test
    fun `범위 시작보다 1회 모자란 것은 내리지 않는다`() {
        val rx = next(S("2026-12-02", 40.0, 9, target = 10, effort = null))
        assertEquals(ReasonCode.RETRY, rx.reason.code)
        assertEquals(40.0, rx.loadKg)
        assertEquals(10, rx.targetReps)
    }

    @Test
    fun `같은 무게에서 세 번 막히면 10퍼센트 낮춰 다시 쌓는다`() {
        val rx = next(
            S("2026-11-27", 40.0, 11, target = 12, effort = null),
            S("2026-11-30", 40.0, 11, target = 12, effort = null),
            S("2026-12-03", 40.0, 11, target = 12, effort = null),
        )
        assertEquals(ReasonCode.STALL_RESET, rx.reason.code)
        assertEquals(35.0, rx.loadKg)
        assertEquals(11, rx.targetReps)
    }

    @Test
    fun `힘들다는 신호 없이 같은 횟수를 반복한 것은 정체가 아니다`() {
        val rx = next(S("2026-11-27", 40.0, 11), S("2026-11-30", 40.0, 11), S("2026-12-03", 40.0, 11))
        assertEquals(ReasonCode.PROGRESS_REPS, rx.reason.code)
        assertEquals(40.0, rx.loadKg)
    }

    @Test
    fun `피드백 없이 두 번 연속 올린 뒤에는 횟수만 올리고 확인을 요청한다`() {
        val quiet = next(
            S("2026-11-27", 40.0, 13, effort = null),
            S("2026-11-30", 42.5, 13, effort = null, code = ReasonCode.PROGRESS_LOAD),
            S("2026-12-03", 45.0, 13, effort = null, code = ReasonCode.PROGRESS_LOAD),
        )
        assertEquals(ReasonCode.PROGRESS_REPS, quiet.reason.code)
        assertEquals(45.0, quiet.loadKg)
        assertEquals(14, quiet.targetReps)
        assertTrue(quiet.quietCheck)
        // 마지막 세션에 피드백이 있으면 평소대로 올린다.
        val answered = next(
            S("2026-11-27", 40.0, 13, effort = null),
            S("2026-11-30", 42.5, 13, effort = null, code = ReasonCode.PROGRESS_LOAD),
            S("2026-12-03", 45.0, 13, effort = Effort.OK, code = ReasonCode.PROGRESS_LOAD),
        )
        assertEquals(ReasonCode.PROGRESS_LOAD, answered.reason.code)
        assertEquals(47.5, answered.loadKg)
        assertFalse(answered.quietCheck)
    }

    @Test
    fun `사용자가 처방과 다른 무게로 했으면 그 무게가 기준이고 이유는 USER_SET`() {
        val rx = next(S("2026-12-02", 45.0, 10, rxLoad = 40.0, effort = null))
        assertEquals(ReasonCode.USER_SET, rx.reason.code)
        assertEquals(45.0, rx.loadKg)
        assertEquals(11, rx.targetReps)
        assertTrue(rx.reason.text.contains("45kg"), rx.reason.text)
    }

    @Test
    fun `사용자가 무게를 낮춰서 했으면 이유 없이 되돌리지 않는다`() {
        val rx = next(S("2026-12-02", 35.0, 10, rxLoad = 40.0, effort = null))
        assertEquals(35.0, rx.loadKg)
        assertEquals(ReasonCode.USER_SET, rx.reason.code)
    }

    @Test
    fun `첫 세트 확인의 답은 세션 피드백이 없을 때 쓴다`() {
        val rx = next(S("2026-11-26", 40.0, 10), S("2026-11-29", 40.0, 11), S("2026-12-02", 40.0, 12, effort = null, first = Effort.EASY))
        assertEquals(ReasonCode.EASY_UP, rx.reason.code)
        assertEquals(42.5, rx.loadKg)
    }

    @Test
    fun `세트마다 횟수가 다르면 가장 적은 횟수로 판단한다`() {
        val h = Kit.history { session("2026-12-02") { ex(bench, 40.0, 0, repsEach = listOf(13, 12, 10), rx = Kit.rx(40.0, 11, 10, 13)) } }
        val rx = Reco3.exercise(Kit.input(today, history = h), Kit.id(bench))
        assertEquals(ReasonCode.RETRY, rx.reason.code) // 마지막 세트 10회 < 목표 11회
        assertEquals(40.0, rx.loadKg)
    }

    @Test
    fun `한 세트만 한 기록도 한 걸음의 기준이 된다`() {
        val h = Kit.history { session("2026-12-02") { ex(bench, 40.0, 10, sets = 1, rx = Kit.rx(40.0, 10, 10, 13), effort = Effort.OK) } }
        val rx = Reco3.exercise(Kit.input(today, history = h), Kit.id(bench))
        assertEquals(40.0, rx.loadKg)
        assertEquals(11, rx.targetReps)
    }

    @Test
    fun `초보의 스쿼트 첫 4회는 쉬웠어도 한 칸만 올린다`() {
        val h = Kit.history { session("2026-12-02") { ex("barbell-full-squat", 30.0, 10, rx = Kit.rx(30.0, 10, 10, 14), effort = Effort.EASY) } }
        val rx = Reco3.exercise(Kit.input(today, history = h), Kit.id("barbell-full-squat"))
        assertEquals(ReasonCode.EASY_UP, rx.reason.code)
        assertEquals(32.5, rx.loadKg)
    }

    @Test
    fun `진행 중인 세션의 세트는 근거에서 빠져 운동 도중 처방이 흔들리지 않는다`() {
        val h = Kit.history {
            session("2026-12-02", id = 1) { ex(bench, 40.0, 10, rx = Kit.rx(40.0, 10, 10, 13), effort = Effort.OK) }
            session("2026-12-05", id = 2) { ex(bench, 40.0, 13, sets = 1, rx = Kit.rx(40.0, 11, 10, 13)) }
        }
        val before = Reco3.exercise(Kit.input(today, history = h.filter { it.sessionId == 1L }), Kit.id(bench))
        val during = Reco3.exercise(Kit.input(today, history = h, activeSessionId = 2), Kit.id(bench))
        assertEquals(before, during)
    }

    @Test
    fun `같은 입력이면 같은 출력이고 기록의 순서에 영향받지 않는다`() {
        val input = CeoHistory.inputBefore(137).copy(today = Kit.d(today), history = CeoHistory.sets)
        val ids = CeoHistory.sets.map { it.exerciseId }.distinct()
        val a = ids.map { Reco3.exercise(input, it) }
        val b = ids.map { Reco3.exercise(input, it) }
        assertEquals(a, b)
        val shuffled = input.copy(history = CeoHistory.sets.shuffled(java.util.Random(7)), exercises = input.exercises.entries.reversed().associate { it.key to it.value })
        assertEquals(a, ids.map { Reco3.exercise(shuffled, it) })
        assertEquals(Reco3.strength(input), Reco3.strength(shuffled))
    }

    @Test
    fun `처방대로 14번 하면 무게가 내려가는 일 없이 꾸준히 올라간다`() {
        for (slug in listOf(bench, "cable-pulldown", "dumbbell-curls", "barbell-full-squat", "leg-press-machine-normal-stance")) {
            var h = emptyList<PerformedSet>()
            var date = Kit.d("2026-09-01")
            val loads = ArrayList<Double>()
            val volumes = ArrayList<Double>()
            for (i in 1..14) {
                val rx = Reco3.exercise(Kit.input(date.toString(), history = h), Kit.id(slug))
                Kit.assertFeasible(rx)
                if (i > 1) assertTrue(rx.reason.code == ReasonCode.PROGRESS_REPS || rx.reason.code == ReasonCode.PROGRESS_LOAD, "$slug #$i: ${rx.reason.code}")
                loads += rx.loadKg!!
                volumes += Evidence.e1rmOf(rx.loadKg!!, rx.targetReps, 2.0)
                val issued = IssuedRx(rx.loadKg, rx.targetReps, rx.repLo, rx.repHi, rx.reason.code, rx.baseLoadKg)
                h = h + Kit.history { session(date.toString(), id = i.toLong()) { ex(slug, rx.loadKg!!, rx.targetReps, sets = rx.sets, rx = issued, effort = Effort.OK) } }
                date = date.plusDays(3)
            }
            assertEquals(loads.sorted(), loads, slug)
            assertTrue(loads.last() > loads.first(), "$slug: $loads")
            // 무게를 올린 날 말고는 매번 조금씩 더 어려워진다.
            for (i in 1 until loads.size) if (loads[i] == loads[i - 1]) assertTrue(volumes[i] > volumes[i - 1], "$slug #$i")
            assertTrue(Reco3.exercise(Kit.input(date.toString(), history = h), Kit.id(slug)).let { !it.askFirstSet && it.sets == 3 }, slug)
        }
    }

    @Test
    fun `등록되지 않은 종목을 물으면 분명한 오류를 낸다`() {
        val e = runCatching { Reco3.exercise(Kit.input(today), 999_999L) }.exceptionOrNull()
        assertTrue(e is IllegalArgumentException)
        assertNull(runCatching { Reco3.strength(Kit.input(today)) }.exceptionOrNull())
    }
}
