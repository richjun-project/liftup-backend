package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** DESIGN.md 에 적힌 숫자 예시(5.3, 4.2, 3.6, 2.4)와 9.3 대표 재생 기대 범위를 그대로 검증한다. */
class Reco3DesignExamplesTest {
    private fun cold(profile: ProfileSnapshot, slug: String) = Reco3.exercise(Kit.input("2026-12-05", profile), Kit.id(slug))

    // ── 5.3 숫자 예시 ────────────────────────────────────────────────

    @Test
    fun `5_3 초보 남성 69kg 172cm 바벨 벤치는 계산값 25kg 보다 가볍게 빈 봉 20kg x 10, 쉬웠어요면 25kg`() {
        // 13장 5-2(2026-12-06): 5.3 의 25kg 은 "계산값"으로 남고, 첫 처방은 그보다 36% 가볍게(16.6kg → 빈 봉 20kg) 낸다.
        val rx = cold(ProfileSnapshot(Sex.MALE, 29, 69.0, 172.0, Level.BEGINNER), "barbell-bench-press")
        assertEquals(20.0, rx.loadKg)
        assertEquals(10, rx.targetReps)
        assertEquals(ReasonCode.COLD_START, rx.reason.code)
        assertEquals(4.0, rx.rirTarget)
        assertEquals(37.95, rx.estE1rm!!, 0.01)
        assertTrue(rx.askFirstSet)
        assertEquals(25.0, rx.adjust!!.easyKg)
        assertEquals(null, rx.adjust!!.hardKg) // 빈 봉 아래 칸은 없다
        assertFalse(rx.belowLadder)
    }

    @Test
    fun `5_3 입문 여성 51kg 스쿼트 자리는 e1RM 31, 첫 처방은 빈 봉도 무거워 다른 종목을 권하고, 고블릿 스쿼트는 한 개 4kg x 10(쉬웠어요면 7kg)`() {
        // 13장 5-2: 가볍게 낸 첫 처방(약 12kg)이 빈 봉의 85% 에 못 미친다 → belowLadder. 고블릿은 계산값 7kg 에서 4kg(쉬웠어요면 6kg).
        val p = ProfileSnapshot(Sex.FEMALE, 27, 51.0, null, Level.NOVICE)
        val squat = cold(p, "barbell-full-squat")
        assertEquals(31.08, squat.estE1rm!!, 0.01)
        assertEquals(20.0, squat.loadKg)
        assertEquals(10, squat.targetReps)
        assertTrue(squat.belowLadder)
        val goblet = cold(p, "dumbbell-goblet-squat")
        assertEquals(4.0, goblet.loadKg)
        assertEquals(7.0, goblet.adjust!!.easyKg) // 13장 7-1: 계산값 쪽까지(최대 2배)
        assertEquals(10, goblet.targetReps)
        assertEquals(LoadUnit.TOTAL, goblet.loadUnit) // 덤벨 한 개를 드는 종목
    }

    @Test
    fun `5_3 초보 남성 94kg 175cm 는 유효 체중 83 으로 계산값 30kg, 첫 처방은 빈 봉 20kg x 10 이고 쉬웠어요면 30kg`() {
        val p = ProfileSnapshot(Sex.MALE, 31, 94.0, 175.0, Level.BEGINNER)
        assertEquals(82.69, Rules.effectiveBodyWeight(p), 0.01)
        val rx = cold(p, "barbell-bench-press")
        assertEquals(45.48, rx.estE1rm!!, 0.01)
        assertEquals(20.0, rx.loadKg) // 13장 5-2: 계산값 30kg 보다 36% 가볍게
        assertEquals(30.0, rx.adjust!!.easyKg)
        assertEquals(10, rx.targetReps)
    }

    @Test
    fun `5_3 상급 남성 63kg 바벨 로우는 계산값 45kg, 첫 처방은 20kg x 8 과 첫 세트 확인(쉬웠어요면 40kg)`() {
        // 13장 5-2: 자기 신고 수준은 첫 처방에 42%만 반영한다(과신한 초보 보호). 수준이 맞다면 첫 세트 답으로 그 자리에서 올라간다.
        val rx = cold(ProfileSnapshot(Sex.MALE, 33, 63.0, null, Level.ADVANCED), "barbell-bent-over-row-pronated-grip")
        assertEquals(63.0, rx.estE1rm!!, 0.01)
        assertEquals(20.0, rx.loadKg)
        assertEquals(40.0, rx.adjust!!.easyKg) // 13장 7-1: 계산값에 한참 못 미치면 첫 세트 답으로 계산값 쪽까지(최대 2배)
        assertEquals(8, rx.targetReps)
        assertTrue(rx.askFirstSet)
    }

    // ── 4.2 범위 표, 3.6 환산, 2.4 옛 기록 ───────────────────────────

    @Test
    fun `4_2 무게 칸 크기로 정한 횟수 범위 표`() {
        assertEquals(10, Load.repHi(8, 80.0, 82.5))
        assertEquals(11, Load.repHi(8, 40.0, 42.5))
        assertEquals(15, Load.repHi(10, 50.0, 55.0))
        assertEquals(18, Load.repHi(10, 10.0, 12.0))
        assertEquals(20, Load.repHi(12, 5.0, 6.0))
    }

    @Test
    fun `3_6 바벨 벤치 40kg x 10 은 덤벨 벤치 한 손 16kg 근처로 환산된다`() {
        val h = Kit.history {
            session("2026-11-25") { ex("barbell-bench-press", 40.0, 10, rx = Kit.rx(40.0, 10, 10, 14), effort = Effort.OK) }
            session("2026-11-29") { ex("barbell-bench-press", 40.0, 11, rx = Kit.rx(40.0, 11, 10, 14), effort = Effort.OK) }
            session("2026-12-02") { ex("barbell-bench-press", 40.0, 12, rx = Kit.rx(40.0, 12, 10, 14), effort = Effort.OK) }
        }
        val rx = Reco3.exercise(Kit.input("2026-12-05", history = h), Kit.id("dumbbell-bench-press"))
        assertEquals(ReasonCode.TRANSFER, rx.reason.code)
        assertEquals(LoadUnit.PER_HAND, rx.loadUnit)
        assertTrue(rx.loadKg!! in 12.0..16.0, "한 손 ${rx.loadKg}kg") // 40 × 0.40 = 16, 처음이라 여유를 1회 더 둔다
        assertTrue(rx.reason.text.contains("바벨 벤치프레스") && rx.reason.text.contains("40kg"), rx.reason.text)
        assertTrue(rx.askFirstSet)
    }

    @Test
    fun `2_4 옛 기록 2_5kg 5kg 10kg 이 섞여 있으면 기준은 10kg`() {
        val h = Kit.history {
            session("2026-10-11") { ex(CeoHistory.INCLINE, 10.0, 13, sets = 4); ex(CeoHistory.BENCH, 30.0, 10) }
            session("2026-10-20") { ex(CeoHistory.INCLINE, 5.0, 13, sets = 2) }
            session("2026-12-03") { ex(CeoHistory.INCLINE, 2.5, 13) }
        }
        val rx = Reco3.exercise(Kit.input("2026-12-05", history = h), Kit.id(CeoHistory.INCLINE))
        assertEquals(10.0, rx.loadKg)
        val view = Reco3.strength(Kit.input("2026-12-05", history = h)).first { it.exerciseId == Kit.id(CeoHistory.INCLINE) }
        assertEquals(10.0, view.loadKg)
    }

    // ── 9.3 대표 기록 재생 ───────────────────────────────────────────

    @Test
    fun `9_3 10-20 인클라인 덤벨 프레스는 10kg 유지(지금 시스템 5kg)`() {
        val rx = CeoHistory.rxAt(98, CeoHistory.INCLINE)
        assertTrue(rx.loadKg!! in 9.0..10.0, "${rx.loadKg}")
        assertEquals(10.0, rx.loadKg)
        assertEquals(14, rx.targetReps) // 지난번 13회 → 1회 더
    }

    @Test
    fun `9_3 10-20 케이블 풀다운은 35kg(지금 시스템 20kg)`() {
        val rx = CeoHistory.rxAt(98, CeoHistory.PULLDOWN)
        assertTrue(rx.loadKg!! in 30.0..35.0, "${rx.loadKg}")
        assertEquals(35.0, rx.loadKg)
    }

    @Test
    fun `9_3 11-28 6주 만의 바벨 벤치는 27_5kg 과 RETURN_AFTER_BREAK(지금 시스템 20kg)`() {
        val rx = CeoHistory.rxAt(132, CeoHistory.BENCH)
        assertTrue(rx.loadKg!! in 25.0..27.5, "${rx.loadKg}")
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, rx.reason.code)
        assertEquals(30.0, rx.baseLoadKg) // 원래 무게를 기억한다
        assertTrue(rx.reason.text.contains("10%") && rx.reason.text.contains("30kg"), rx.reason.text)
    }

    @Test
    fun `9_3 11-28 케이블 시티드 로우는 20kg(지금 시스템 12_5kg)`() {
        val rx = CeoHistory.rxAt(132, CeoHistory.SEATED_ROW)
        assertTrue(rx.loadKg!! in 20.0..22.5, "${rx.loadKg}")
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, rx.reason.code)
    }

    @Test
    fun `9_3 12-03 인클라인 덤벨 프레스는 10kg — 11-28 에 벤치를 했으므로 쉰 것이 아니다(지금 시스템 2_5kg)`() {
        val rx = CeoHistory.rxAt(137, CeoHistory.INCLINE)
        assertTrue(rx.loadKg!! in 9.0..10.0, "${rx.loadKg}")
        assertEquals(null, rx.baseLoadKg) // 감량이 아니다
    }

    @Test
    fun `9_3 12-03 케이블 풀다운은 30kg 과 RETURN_AFTER_BREAK(지금 시스템 12_5kg)`() {
        val rx = CeoHistory.rxAt(137, CeoHistory.PULLDOWN)
        assertTrue(rx.loadKg!! in 27.5..32.5, "${rx.loadKg}")
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, rx.reason.code)
        assertEquals(35.0, rx.baseLoadKg)
    }

    @Test
    fun `9_3 12-03 케이블 시티드 로우는 11-28 에 직접 고른 27_5kg 이 기준`() {
        val rx = CeoHistory.rxAt(137, CeoHistory.SEATED_ROW)
        assertTrue(rx.loadKg!! in 25.0..30.0, "${rx.loadKg}")
        assertTrue(rx.loadKg!! >= 27.5)
    }

    @Test
    fun `9_3 시티드 덤벨 숄더프레스 42_5kg 은 이상값으로 표시되고 근거에서 빠진다`() {
        val input = CeoHistory.inputBefore(137).copy(today = Kit.d("2026-12-05"), history = CeoHistory.sets)
        val view = Reco3.strength(input).first { it.exerciseId == Kit.id(CeoHistory.SEATED_PRESS) }
        assertTrue(view.isOutlier)
        assertEquals(LoadUnit.PER_HAND, view.loadUnit)
        // 처방은 같은 계열의 덤벨 교차 숄더프레스(한 손 7.5kg)에서 환산한다 — 42.5kg 이 굳지 않는다.
        val rx = Reco3.exercise(input, Kit.id(CeoHistory.SEATED_PRESS))
        assertTrue(rx.loadKg!! in 5.0..9.0, "${rx.loadKg}")
        // 다른 종목은 이상값이 아니다.
        val flagged = Reco3.strength(input).filter { it.isOutlier }.map { it.exerciseId }
        assertEquals(listOf(Kit.id(CeoHistory.SEATED_PRESS)), flagged)
    }

    @Test
    fun `9_3 한 번 튄 덤벨 플라이 25kg 은 버리고 10kg 을 기준으로 둔다`() {
        val input = CeoHistory.inputBefore(137).copy(today = Kit.d("2026-12-05"), history = CeoHistory.sets)
        val view = Reco3.strength(input).first { it.exerciseId == Kit.id(CeoHistory.FLY) }
        assertEquals(10.0, view.loadKg)
        assertEquals(25.0, view.discardedLoadKg)
        assertEquals(10.0, Reco3.exercise(input, Kit.id(CeoHistory.FLY)).loadKg)
    }

    @Test
    fun `9_3 전 구간 — 횟수는 정수 목표, 무게는 실제 칸, 이유 없는 하락과 겹친 감량이 없다`() {
        val allowedDrop = setOf(ReasonCode.RETURN_AFTER_BREAK, ReasonCode.TOO_HEAVY_DOWN, ReasonCode.STALL_RESET, ReasonCode.RECOVERY_SESSION, ReasonCode.USER_SET)
        var rows = 0
        for (sid in CeoHistory.sessionDates.keys.sorted()) {
            val input = CeoHistory.inputBefore(sid)
            val views = Reco3.strength(input).associateBy { it.exerciseId }
            for (exId in CeoHistory.sets.filter { it.sessionId == sid }.map { it.exerciseId }.distinct()) {
                val rx = Reco3.exercise(input, exId)
                rows++
                Kit.assertFeasible(rx)
                // G5: 엔진이 믿는 직전 무게보다 10% 넘게 낮으면 허용된 이유가 있어야 한다.
                val trusted = views[exId]?.takeIf { !it.isOutlier }
                if (trusted != null && rx.loadUnit != LoadUnit.ASSIST && rx.loadKg!! < trusted.loadKg * 0.9) {
                    assertTrue(rx.reason.code in allowedDrop, "s$sid ${rx.slug}: ${trusted.loadKg} → ${rx.loadKg} (${rx.reason.code})")
                }
                // 한 번에 25% 넘게 내리지 않는다.
                if (trusted != null && rx.loadUnit != LoadUnit.ASSIST) {
                    assertTrue(rx.loadKg!! >= trusted.loadKg * 0.75 - 0.01, "s$sid ${rx.slug}: ${trusted.loadKg} → ${rx.loadKg}")
                }
            }
        }
        assertTrue(rows >= 100, "rows=$rows")
    }

    @Test
    fun `9_3 오늘(12-05) 대표가 보게 될 숫자 — 반 토막 난 무게가 하나도 없다`() {
        val input = CeoHistory.inputBefore(137).copy(today = Kit.d("2026-12-05"), history = CeoHistory.sets)
        fun kg(slug: String) = Reco3.exercise(input, Kit.id(slug)).loadKg!!
        assertEquals(30.0, kg(CeoHistory.BENCH))        // 11-28 의 20kg 이 아니라 30kg
        assertEquals(10.0, kg(CeoHistory.INCLINE))      // 2.5kg 이 아니라 10kg
        assertTrue(kg(CeoHistory.PULLDOWN) in 30.0..35.0) // 12.5kg 이 아니라
        assertTrue(kg(CeoHistory.SEATED_ROW) in 27.5..30.0)
        assertTrue(kg(CeoHistory.ROW) in 25.0..30.0)
        assertTrue(kg(CeoHistory.EZ_CURL) in 27.5..32.5)
    }
}
