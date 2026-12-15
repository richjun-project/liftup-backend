package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 근거와 근력 추정(DESIGN 2.2 ~ 2.4, 13.2). */
class Reco3StrengthTest {
    private val today = "2026-12-05"
    private val bench = "barbell-bench-press"
    private val dbBench = "dumbbell-bench-press"

    private fun rx(h: List<PerformedSet>, slug: String, ww: List<WorkingWeight> = emptyList()) =
        Reco3.exercise(Kit.input(today, history = h, workingWeights = ww), Kit.id(slug)).also { Kit.assertFeasible(it) }

    private fun view(h: List<PerformedSet>, slug: String, ww: List<WorkingWeight> = emptyList()) =
        Reco3.strength(Kit.input(today, history = h, workingWeights = ww)).firstOrNull { it.exerciseId == Kit.id(slug) }

    @Test
    fun `e1RM 식과 피드백별 남은 횟수`() {
        assertEquals(140.0, Evidence.e1rmOf(100.0, 10, 2.0), 1e-9)
        assertEquals(4.0, Rules.rirOf(Effort.EASY))
        assertEquals(2.0, Rules.rirOf(Effort.OK))
        assertEquals(0.5, Rules.rirOf(Effort.HARD))
        assertEquals(2.0, Rules.rirOf(null))
    }

    @Test
    fun `최근성은 42일마다 절반`() {
        assertEquals(1.0, Strength.recency(Kit.d(today), Kit.d(today)), 1e-9)
        assertEquals(0.5, Strength.recency(Kit.d(today).minusDays(42), Kit.d(today)), 1e-9)
        assertEquals(0.25, Strength.recency(Kit.d(today).minusDays(84), Kit.d(today)), 1e-9)
    }

    @Test
    fun `중앙값과 가중 중앙값`() {
        assertEquals(2.0, Evidence.median(listOf(3.0, 1.0, 2.0)))
        assertEquals(2.5, Evidence.median(listOf(4.0, 1.0, 2.0, 3.0)))
        assertEquals(10.0, Evidence.weightedMedian(listOf(10.0 to 3.0, 50.0 to 1.0)))
        assertNull(Evidence.weightedMedian(emptyList()))
    }

    @Test
    fun `완료하지 않은 세트는 근거가 아니다`() {
        val h = Kit.history {
            session("2026-11-30") { ex(bench, 30.0, 10) }
            session("2026-12-02") { ex(bench, 60.0, 10, completed = false) }
        }
        assertEquals(30.0, rx(h, bench).loadKg)
        assertEquals(30.0, view(h, bench)!!.loadKg)
    }

    @Test
    fun `완료 세트가 하나도 없으면 처음 하는 종목으로 본다`() {
        val h = Kit.history { session("2026-12-02") { ex(bench, 60.0, 10, completed = false) } }
        assertEquals(ReasonCode.COLD_START, rx(h, bench).reason.code)
        assertNull(view(h, bench))
    }

    @Test
    fun `누르기만 한 세트(10초 안에 3세트)는 버린다`() {
        val h = Kit.history { session("2026-12-02") { ex(bench, 80.0, 10, tapped = true) } }
        val r = rx(h, bench)
        // 근거로는 쓰지 않는다(기록이 없을 때와 같은 무게). 화면에 남은 80kg 보다 가벼운 까닭은 말해 준다(13장 5-8).
        assertEquals(Reco3.exercise(Kit.input(today), Kit.id(bench)).loadKg, r.loadKg)
        assertEquals(20.0, r.loadKg)
        assertEquals(ReasonCode.TOO_HEAVY_DOWN, r.reason.code)
        assertEquals("tapped", r.reason.params["variant"])
        assertTrue(r.reason.text.contains("80kg"), r.reason.text)
    }

    @Test
    fun `운동 끝에 한꺼번에 체크한 세트는 약한 근거로 인정한다`() {
        val h = Kit.history { session("2026-12-02") { ex(bench, 30.0, 10, batch = true) } }
        val r = rx(h, bench)
        assertEquals(30.0, r.loadKg)
        assertTrue(r.confidence < 0.25, "${r.confidence}")
        assertTrue(r.askFirstSet)
    }

    @Test
    fun `정상 간격으로 기록한 세트가 쌓이면 확신이 올라가 첫 세트 확인을 끈다`() {
        val h = Kit.history {
            for (d in listOf("2026-11-28", "2026-12-01", "2026-12-03")) session(d) { ex(bench, 30.0, 10, rx = Kit.rx(30.0, 10, 10, 14), effort = Effort.OK) }
        }
        val r = rx(h, bench)
        assertTrue(r.confidence >= 0.7, "${r.confidence}")
        assertFalse(r.askFirstSet)
    }

    @Test
    fun `채팅으로 적어 넣은 기록은 약한 근거`() {
        val h = Kit.history { session("2026-12-02") { ex(bench, 30.0, 10, source = SetSource.CHAT_LOG) } }
        val r = rx(h, bench)
        assertEquals(30.0, r.loadKg)
        assertTrue(r.confidence < 0.25)
    }

    @Test
    fun `400일이 넘은 기록과 미래 날짜 기록은 쓰지 않는다`() {
        val h = Kit.history {
            session("2025-10-01") { ex(bench, 60.0, 10) }
            session("2026-12-20") { ex(bench, 70.0, 10) }
        }
        assertEquals(ReasonCode.COLD_START, rx(h, bench).reason.code)
    }

    @Test
    fun `181일이 넘은 기록도 쉬고 돌아온 처방이다 - 처음 하는 종목으로 떨어지지 않는다(리뷰 12-15)`() {
        // 예전: 기록을 180일까지만 읽어 181일째에 80kg → 빈 봉 20kg(처음 하는 종목)으로 하루 만에 급락했다.
        val h = Kit.history { session("2026-05-01") { ex(bench, 60.0, 10) } } // 218일 전 → 112~223일 구간 −20%
        val r = rx(h, bench)
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, r.reason.code)
        assertEquals(47.5, r.loadKg) // 60 × 0.8 = 48 → 칸 47.5
        assertEquals(60.0, r.baseLoadKg)
    }

    @Test
    fun `말이 안 되는 세트(0kg, 100회)는 버린다`() {
        val h = Kit.history {
            session("2026-12-01") { ex(bench, 0.0, 10) }
            session("2026-12-02") { ex(bench, 30.0, 0, repsEach = listOf(10, 100, 10)) }
        }
        val r = rx(h, bench)
        assertEquals(30.0, r.loadKg)
        assertEquals(11, r.targetReps)
    }

    @Test
    fun `직접 알려 준 무게는 기록보다 우선한다`() {
        val h = Kit.history { session("2026-12-01") { ex(bench, 30.0, 10) } }
        val ww = listOf(WorkingWeight(Kit.id(bench), 50.0, 8, Kit.d("2026-12-04")))
        val r = rx(h, bench, ww)
        assertEquals(ReasonCode.USER_SET, r.reason.code)
        assertEquals(50.0, r.loadKg)
        assertEquals(8, r.targetReps) // 알려 준 횟수 그대로
        val v = view(h, bench, ww)!!
        assertEquals(StrengthSource.WORKING_WEIGHT, v.source)
        assertEquals(50.0, v.loadKg)
    }

    @Test
    fun `직접 알려 준 무게 뒤에 실제로 운동했으면 그 기록에서 이어 간다`() {
        val ww = listOf(WorkingWeight(Kit.id(bench), 50.0, 8, Kit.d("2026-11-30")))
        val h = Kit.history { session("2026-12-02") { ex(bench, 50.0, 8, rx = Kit.rx(50.0, 8, 8, 12, ReasonCode.USER_SET), effort = Effort.OK) } }
        val r = rx(h, bench, ww)
        assertEquals(ReasonCode.PROGRESS_REPS, r.reason.code)
        assertEquals(50.0, r.loadKg)
        assertEquals(9, r.targetReps) // 8회 처방을 따랐다고 '너무 무거움'으로 치지 않는다
    }

    @Test
    fun `최대 무게(1회)를 알려 주면 여러 번 들 수 있는 무게로 바꾼다`() {
        val ww = listOf(WorkingWeight(Kit.id(bench), 100.0, 1, Kit.d("2026-12-04")))
        val r = rx(emptyList(), bench, ww)
        assertEquals(ReasonCode.USER_SET, r.reason.code)
        assertEquals(10, r.targetReps)
        assertTrue(r.loadKg!! in 67.5..75.0, "${r.loadKg}")
        assertTrue(r.reason.text.contains("100kg"), r.reason.text)
    }

    @Test
    fun `같은 계열의 기록이 있으면 표가 아니라 그 기록에서 환산한다`() {
        val h = Kit.history {
            for (d in listOf("2026-11-28", "2026-12-01", "2026-12-03")) session(d) { ex(bench, 60.0, 10, rx = Kit.rx(60.0, 10, 10, 12), effort = Effort.OK) }
        }
        val cold = rx(emptyList(), dbBench)
        val transfer = rx(h, dbBench)
        assertEquals(ReasonCode.COLD_START, cold.reason.code)
        assertEquals(ReasonCode.TRANSFER, transfer.reason.code)
        assertTrue(transfer.loadKg!! > cold.loadKg!!, "${transfer.loadKg} vs ${cold.loadKg}")
        assertEquals(Kit.id(bench).toString(), transfer.reason.params["sourceExerciseId"])
    }

    @Test
    fun `한 손 양손을 헷갈린 덤벨 기록은 이상값으로 표시하고 근거에서 뺀다`() {
        val h = Kit.history {
            for (d in listOf("2026-11-26", "2026-11-29", "2026-12-02")) session(d) { ex(bench, 40.0, 10, rx = Kit.rx(40.0, 10, 10, 13), effort = Effort.OK) }
            session("2026-12-03") { ex(dbBench, 40.0, 10) } // 양손 합계를 한 손 칸에 적음
        }
        val v = view(h, dbBench)!!
        assertTrue(v.isOutlier)
        assertEquals(40.0, v.loadKg)
        val r = rx(h, dbBench)
        // 계열 환산으로 계산하되, 방금 적힌 40kg 보다 가벼운 까닭을 말한다(13장 5-8).
        assertEquals(ReasonCode.TOO_HEAVY_DOWN, r.reason.code)
        assertEquals("unverified", r.reason.params["variant"])
        assertTrue(r.reason.text.contains("40kg"), r.reason.text)
        assertTrue(r.loadKg!! in 10.0..16.0, "${r.loadKg}")
        assertFalse(view(h, bench)!!.isOutlier)
    }

    @Test
    fun `처방 없이 한 번 적힌 기록이 계열 환산의 2_5배 넘게 가벼우면 근거에서 뺀다(확인 질문은 하지 않는다)`() {
        // 13장 5-6: 가벼운 쪽도 복사된 숫자다(바벨 60kg 을 드는 사람의 덤벨 벤치에 한 손 8kg). 무거운 쪽과 달리 위험하지 않으니 묻지는 않는다.
        val h = Kit.history {
            for (d in listOf("2026-11-26", "2026-11-29", "2026-12-02")) session(d) { ex(bench, 60.0, 10, rx = Kit.rx(60.0, 10, 10, 12), effort = Effort.OK) }
            session("2026-12-03") { ex(dbBench, 8.0, 10) }
        }
        val r = rx(h, dbBench)
        assertTrue(view(h, dbBench)!!.isOutlier)
        assertEquals(12.0, r.loadKg) // 벤치 60kg 에서 환산한 무게를 처음 하는 종목 할인(10%)으로 낮춘 값
        assertFalse(r.askFirstSet && r.reason.text.contains("한 손"), r.reason.text)
        // 2.5배 안쪽이면 그대로 믿는다.
        val near = Kit.history {
            for (d in listOf("2026-11-26", "2026-11-29", "2026-12-02")) session(d) { ex(bench, 60.0, 10, rx = Kit.rx(60.0, 10, 10, 12), effort = Effort.OK) }
            session("2026-12-03") { ex(dbBench, 14.0, 10) }
        }
        assertFalse(view(near, dbBench)!!.isOutlier)
        assertEquals(14.0, rx(near, dbBench).loadKg)
    }

    @Test
    fun `머신을 처음 한 기록이 계열 환산의 2_5배를 넘으면 복사된 무게로 보고 버린다`() {
        val h = Kit.history {
            for (d in listOf("2026-11-26", "2026-11-29", "2026-12-02")) session(d) { ex(bench, 30.0, 10, rx = Kit.rx(30.0, 10, 10, 14), effort = Effort.OK) }
            session("2026-12-03") { ex("chest-press-machine", 110.0, 10) }
        }
        val r = rx(h, "chest-press-machine")
        assertEquals(ReasonCode.TOO_HEAVY_DOWN, r.reason.code)
        assertEquals("unverified", r.reason.params["variant"])
        assertTrue(r.loadKg!! <= 40.0, "${r.loadKg}")
        assertTrue(view(h, "chest-press-machine")!!.isOutlier)
    }

    @Test
    fun `머신 무게는 바벨과 1_6배 넘게 달라도 버리지 않는다(기구마다 저항이 다르다)`() {
        val h = Kit.history {
            for (d in listOf("2026-11-26", "2026-11-29", "2026-12-02")) session(d) { ex(bench, 30.0, 10, rx = Kit.rx(30.0, 10, 10, 14), effort = Effort.OK) }
            session("2026-12-03") { ex("chest-press-machine", 60.0, 10) }
        }
        assertEquals(60.0, rx(h, "chest-press-machine").loadKg)
        assertFalse(view(h, "chest-press-machine")!!.isOutlier)
    }

    @Test
    fun `한 번만 튄 무게는 버리고, 다시 나오면 진짜로 받아들인다`() {
        val lateral = "lateral-raises-dumbbell"
        val once = Kit.history {
            session("2026-11-24") { ex(lateral, 5.0, 15) }
            session("2026-11-27") { ex(lateral, 5.0, 15) }
            session("2026-12-01") { ex(lateral, 12.0, 15) }
        }
        assertEquals(5.0, rx(once, lateral).loadKg)
        assertEquals(12.0, view(once, lateral)!!.discardedLoadKg)
        val twice = Kit.history {
            session("2026-11-24") { ex(lateral, 5.0, 15) }
            session("2026-11-27") { ex(lateral, 5.0, 15) }
            session("2026-12-01") { ex(lateral, 12.0, 15) }
            session("2026-12-03") { ex(lateral, 12.0, 15) }
        }
        assertEquals(12.0, rx(twice, lateral).loadKg)
    }

    @Test
    fun `엔진이 처방한 무게는 한 번 튀어도 버리지 않는다`() {
        val lateral = "lateral-raises-dumbbell"
        val h = Kit.history {
            session("2026-11-24") { ex(lateral, 5.0, 15) }
            session("2026-11-27") { ex(lateral, 5.0, 15) }
            session("2026-12-01") { ex(lateral, 9.0, 12, rx = Kit.rx(9.0, 12, 12, 20), effort = Effort.OK) }
        }
        assertEquals(9.0, rx(h, lateral).loadKg)
    }

    @Test
    fun `낮춰 준 무게를 조용히 마친 세션은 근력 추정을 끌어내리지 않는다`() {
        val full = Kit.history {
            for (d in listOf("2026-10-01", "2026-10-04", "2026-10-07")) session(d) { ex(bench, 40.0, 12, rx = Kit.rx(40.0, 12, 10, 13), effort = Effort.OK) }
        }
        val reduced = full + Kit.history {
            session("2026-12-03", id = 9) { ex(bench, 35.0, 10, rx = Kit.rx(35.0, 10, 10, 14, ReasonCode.RETURN_AFTER_BREAK, base = 40.0)) }
        }
        fun own(h: List<PerformedSet>) = Prescriber(Kit.input(today, history = h)).strength.ownE1rm(Kit.id(bench))!!
        assertEquals(own(full), own(reduced), 0.01)
    }

    @Test
    fun `내 무게 목록은 무게 종목만, 종목 id 순서로 나온다`() {
        val h = Kit.history { session("2026-12-02") { ex(bench, 30.0, 10); ex("push-ups-bodyweight", 0.0, 12); ex("cable-pulldown", 30.0, 12) } }
        val views = Reco3.strength(Kit.input(today, history = h))
        assertEquals(listOf(Kit.id(bench), Kit.id("cable-pulldown")).sorted(), views.map { it.exerciseId })
        assertTrue(views.all { it.lastPerformedAt == Kit.d("2026-12-02") && it.e1rm!! > 0 })
    }
}
