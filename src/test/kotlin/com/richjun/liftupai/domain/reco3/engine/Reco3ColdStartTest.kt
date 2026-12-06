package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** [B] 기록이 없을 때(DESIGN 5): 표 기본값, 여유, 상한, 첫 세트 확인. */
class Reco3ColdStartTest {
    private val today = "2026-12-05"
    private val bench = "barbell-bench-press"
    private val base = ProfileSnapshot(Sex.MALE, 29, 69.0, null, Level.BEGINNER)

    private fun cold(p: ProfileSnapshot, slug: String) = Reco3.exercise(Kit.input(today, p), Kit.id(slug)).also { Kit.assertFeasible(it) }

    @Test
    fun `수준별 배수는 1, 1_25, 1_6, 2_0, 2_3`() {
        val b = Rules.tableE1rm(Family.PUSH_H, base)
        assertEquals(37.95, b, 0.01)
        val expected = mapOf(Level.BEGINNER to 1.0, Level.NOVICE to 1.25, Level.INTERMEDIATE to 1.6, Level.ADVANCED to 2.0, Level.EXPERT to 2.3)
        for ((level, m) in expected) assertEquals(b * m, Rules.tableE1rm(Family.PUSH_H, base.copy(level = level)), 0.01, "$level")
    }

    @Test
    fun `여성은 상체 0_60, 하체 0_75`() {
        val f = base.copy(sex = Sex.FEMALE)
        assertEquals(0.60, Rules.tableE1rm(Family.PUSH_H, f) / Rules.tableE1rm(Family.PUSH_H, base), 1e-6)
        assertEquals(0.75, Rules.tableE1rm(Family.SQUAT, f) / Rules.tableE1rm(Family.SQUAT, base), 1e-6)
    }

    @Test
    fun `나이 배수 — 18세 미만과 60세 이상 0_8, 50대 0_9`() {
        fun m(age: Int?) = Rules.tableE1rm(Family.PUSH_H, base.copy(age = age)) / Rules.tableE1rm(Family.PUSH_H, base)
        assertEquals(0.8, m(16), 1e-6)
        assertEquals(1.0, m(35), 1e-6)
        assertEquals(0.9, m(55), 1e-6)
        assertEquals(0.8, m(65), 1e-6)
        assertEquals(1.0, m(null), 1e-6)
    }

    @Test
    fun `기준 종목의 체중 대비 비율`() {
        fun ratio(f: Family) = Rules.tableE1rm(f, base) / 69.0
        assertEquals(0.55, ratio(Family.PUSH_H), 1e-6)
        assertEquals(0.65, ratio(Family.SQUAT), 1e-6)
        assertEquals(0.85, ratio(Family.HINGE), 1e-6)
        assertEquals(0.36, ratio(Family.PUSH_V), 1e-6)
        assertEquals(0.50, ratio(Family.PULL_H), 1e-6)
        assertEquals(0.55, ratio(Family.PULL_V), 1e-6)
        for (f in Family.values().filter { it.strength }) assertTrue(Rules.tableE1rm(f, base) > 0, "$f")
    }

    @Test
    fun `키에 비해 체중이 많이 나가면 유효 체중으로 계산한다`() {
        assertEquals(69.0, Rules.effectiveBodyWeight(base.copy(heightCm = 172.0)), 0.01)
        assertTrue(Rules.effectiveBodyWeight(base.copy(weightKg = 110.0, heightCm = 170.0)) < 110.0)
        assertEquals(110.0, Rules.effectiveBodyWeight(base.copy(weightKg = 110.0)), 0.01) // 키를 모르면 그대로
    }

    @Test
    fun `처음 하는 종목은 여유 4회로 가볍게, 첫 세트 확인을 켜고, 첫 2주는 2세트`() {
        val rx = cold(base, bench)
        assertEquals(ReasonCode.COLD_START, rx.reason.code)
        assertEquals(4.0, rx.rirTarget)
        assertTrue(rx.askFirstSet)
        assertEquals(0.0, rx.confidence)
        assertEquals(2, rx.sets)
        assertEquals(rx.repLo, rx.targetReps)
        assertTrue(rx.reason.text.contains("처음"), rx.reason.text)
        assertEquals(null, rx.baseLoadKg) // 처음이라 둔 여유는 '감량'이 아니다
    }

    @Test
    fun `첫 처방을 답 없이 마치면 같은 무게로 1회 더 — 돌아갈 원래 무게가 없다`() {
        val first = cold(base, bench)
        val issued = IssuedRx(first.loadKg, first.targetReps, first.repLo, first.repHi, first.reason.code, first.baseLoadKg)
        val h = Kit.history { session("2026-12-02") { ex(bench, first.loadKg!!, first.targetReps, sets = 2, rx = issued) } }
        val next = Reco3.exercise(Kit.input(today, base, history = h), Kit.id(bench))
        assertEquals(ReasonCode.PROGRESS_REPS, next.reason.code)
        assertEquals(first.loadKg, next.loadKg)
        assertEquals(first.targetReps + 1, next.targetReps)
    }

    @Test
    fun `60세 이상과 18세 미만은 여유를 1회 더 둔다`() {
        assertEquals(5.0, cold(base.copy(age = 65), bench).rirTarget)
        assertEquals(5.0, cold(base.copy(age = 16), bench).rirTarget)
        assertTrue(cold(base.copy(age = 65), bench).loadKg!! <= cold(base, bench).loadKg!!)
    }

    @Test
    fun `첫 세트 확인의 두 갈래는 실제 칸이다`() {
        val rx = cold(base.copy(level = Level.EXPERT), bench)
        val a = rx.adjust!!
        // 13장 5-2·7-1: 첫 처방은 가볍게 내므로 "쉬웠다"면 표로 계산한 무게 쪽으로 올린다(계산값에 한참 못 미치면 최대 2배, 계산값을 넘지 않음). "힘들었다"는 25% 안에서.
        assertTrue(a.easyKg!! > rx.loadKg!! && a.easyKg!! <= rx.loadKg!! * 2.0 + 0.01, "$a")
        assertTrue(a.hardKg!! < rx.loadKg!! && a.hardKg!! >= rx.loadKg!! * 0.75, "$a")
        assertEquals(0.0, a.easyKg!! % 2.5)
        assertEquals(0.0, a.hardKg!! % 2.5)
    }

    @Test
    fun `수준이 높을수록 처음 무게가 무겁고 목표에 따라 시작 횟수가 달라진다`() {
        val loads = Level.values().map { cold(base.copy(level = it), bench).loadKg!! }
        assertEquals(loads.sorted(), loads)
        assertTrue(loads.last() > loads.first())
        assertEquals(10, cold(base, bench).targetReps)
        assertEquals(8, cold(base.copy(level = Level.INTERMEDIATE, goal = Goal.MUSCLE), bench).targetReps)
        assertEquals(5, cold(base.copy(level = Level.INTERMEDIATE, goal = Goal.STRENGTH), bench).targetReps)
        assertEquals(10, cold(base.copy(level = Level.INTERMEDIATE, goal = Goal.FAT_LOSS), bench).targetReps)
        assertEquals(12, cold(base, "lateral-raises-dumbbell").targetReps)
        assertEquals(10, cold(base, "cable-pulldown").targetReps)
    }

    @Test
    fun `온보딩의 맨몸 횟수가 많으면 더 무겁게, 적으면 더 가볍게 시작한다`() {
        val none = cold(base, bench).estE1rm!!
        assertTrue(cold(base.copy(pushupMax = 40), bench).estE1rm!! > none)
        assertTrue(cold(base.copy(pushupMax = 0), bench).estE1rm!! < none)
        assertEquals(none, cold(base.copy(squatMax = 50), bench).estE1rm!!, 0.01) // 스쿼트 횟수는 상체에 영향 없음
    }

    @Test
    fun `처음 하는 종목은 표 기본값 무게의 1_3배를 넘지 않는다`() {
        val h = Kit.history {
            for (d in listOf("2026-11-28", "2026-12-01", "2026-12-03")) session(d) { ex(bench, 100.0, 10, rx = Kit.rx(100.0, 10, 10, 12), effort = Effort.OK) }
        }
        val rx = Reco3.exercise(Kit.input(today, base, history = h), Kit.id("dumbbell-bench-press"))
        val ratio = Kit.profileOf("dumbbell-bench-press").ratio!!
        val cap = 1.3 * 37.95 * ratio / (1 + 12 / 30.0)
        assertEquals(ReasonCode.TRANSFER, rx.reason.code)
        assertTrue(rx.loadKg!! <= cap * 1.03, "${rx.loadKg} > $cap")
        assertTrue(rx.askFirstSet)
        assertTrue(rx.adjust!!.easyKg != null) // 한 번의 답으로 올릴 수 있다
    }

    @Test
    fun `가장 가벼운 칸도 너무 무거우면 표시해서 다른 종목을 권하게 한다`() {
        val small = ProfileSnapshot(Sex.FEMALE, 70, 36.0, null, Level.NOVICE)
        val rx = cold(small, "barbell-deadlift")
        assertEquals(20.0, rx.loadKg)
        assertTrue(rx.belowLadder)
        assertFalse(cold(base, bench).belowLadder)
    }

    @Test
    fun `체중을 모르면 기본 체중으로 계산하고 성별이 OTHER 여도 처방이 나온다`() {
        val unknown = ProfileSnapshot(sex = Sex.OTHER, age = null, weightKg = null, heightCm = null, level = Level.BEGINNER)
        val rx = cold(unknown, bench)
        assertTrue(rx.loadKg!! >= 20.0)
        assertTrue(Rules.bodyWeight(unknown) in 50.0..80.0)
        assertTrue(Rules.bodyWeight(base.copy(weightKg = -5.0)) in 50.0..80.0) // 말이 안 되는 체중은 기본값으로
    }

    @Test
    fun `이유 문장은 사용자 언어로 나온다`() {
        val en = cold(base.copy(locale = "en-US"), bench).reason.text
        val ja = cold(base.copy(locale = "ja"), bench).reason.text
        val fr = cold(base.copy(locale = "fr"), bench).reason.text
        assertTrue(en.contains("first time"), en)
        assertTrue(ja.any { it in '぀'..'ヿ' }, ja)
        assertEquals(en, fr)
    }

    @Test
    fun `플랜용 181종 전부 — 네 가지 사람에게 실행 가능한 첫 처방이 나온다`() {
        val people = listOf(
            base,
            ProfileSnapshot(Sex.FEMALE, 27, 45.0, 158.0, Level.NOVICE, Goal.FAT_LOSS, "en"),
            ProfileSnapshot(Sex.MALE, 41, 110.0, 181.0, Level.EXPERT, Goal.STRENGTH, "ja"),
            ProfileSnapshot(Sex.FEMALE, 72, 40.0, null, Level.BEGINNER, Goal.GENERAL, "ko", pushupMax = 0, squatMax = 3),
        )
        val plan = Kit.rows.filter { it.planEligible }
        assertEquals(181, plan.size)
        for (p in people) for (row in plan) {
            val rx = Reco3.exercise(Kit.input(today, p), row.ref.id)
            Kit.assertFeasible(rx)
            assertTrue(rx.reason.code == ReasonCode.COLD_START || rx.reason.code == ReasonCode.USER_SET, "${row.ref.slug}: ${rx.reason.code}")
        }
    }
}
