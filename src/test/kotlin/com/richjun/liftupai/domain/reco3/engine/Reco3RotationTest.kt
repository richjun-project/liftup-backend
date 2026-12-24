package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Day 회전과 건너뛴 Day 보충(DESIGN 3.2). */
class Reco3RotationTest {
    private val today = "2026-12-05"
    private val plan = Kit.plan(
        Kit.day(1, "상체 A", "UPPER", "barbell-bench-press", "cable-seated-row", "dumbbell-seated-shoulder-press", "ez-barbell-curl"),
        Kit.day(2, "하체 A", "LOWER", "barbell-full-squat", "barbell-romanian-deadlift", "leg-extension-machine", "plank-on-elbows"),
        Kit.day(3, "상체 B", "UPPER", "dumbbell-incline-bench-press", "cable-pulldown", "lateral-raises-dumbbell", "cable-pushdown"),
        Kit.day(4, "하체 B", "LOWER", "barbell-deadlift", "leg-press-machine-normal-stance", "lying-leg-curl-machine", "seated-calf-machine"),
    )
    private val ppl = Kit.plan(
        Kit.day(1, "밀기", "PUSH", "barbell-bench-press", "dumbbell-seated-shoulder-press", "cable-pushdown"),
        Kit.day(2, "당기기", "PULL", "cable-pulldown", "cable-seated-row", "ez-barbell-curl"),
        Kit.day(3, "하체", "LEGS", "barbell-full-squat", "barbell-romanian-deadlift", "leg-extension-machine"),
    )

    /** 그 Day 의 종목을 가벼운 무게로 3세트씩 한 세션. */
    private fun Kit.History.did(date: String, p: PlanSnapshot, dayNumber: Int, tag: Boolean = true, sets: Int = 3, extra: List<String> = emptyList()) =
        session(date, day = if (tag) dayNumber else null) {
            val day = p.days.first { it.dayNumber == dayNumber }
            for (pe in day.exercises) {
                val ref = Kit.refs.getValue(pe.exerciseId)
                val unit = Kit.catalog.resolve(ref).loadUnit
                ex(ref.slug, if (unit == LoadUnit.NONE || unit == LoadUnit.TIME) 0.0 else 20.0, if (unit == LoadUnit.TIME) 30 else 12, sets = sets)
            }
            for (slug in extra) ex(slug, 20.0, 12)
        }

    private fun next(p: PlanSnapshot?, h: List<PerformedSet> = emptyList()) = Reco3.nextDay(Kit.input(today, plan = p, history = h))

    @Test
    fun `플랜이 없으면 Day 도 없다`() {
        val c = next(null)
        assertNull(c.dayNumber)
        assertEquals(DayReasonCode.NO_PLAN, c.reason.code)
        val s = Reco3.session(Kit.input(today))
        assertTrue(s.exercises.isEmpty())
        assertEquals(DayReasonCode.NO_PLAN, s.dayReason.code)
        assertEquals(RECO3_ENGINE_VERSION, s.engineVersion)
    }

    @Test
    fun `처음에는 Day 1`() {
        val c = next(plan)
        assertEquals(1, c.dayNumber)
        assertEquals(DayReasonCode.FIRST_DAY, c.reason.code)
        assertTrue(c.reason.text.contains("상체 A"))
    }

    @Test
    fun `마지막으로 한 Day 의 다음 번호`() {
        val c = next(plan, Kit.history { did("2026-12-02", plan, 1) })
        assertEquals(2, c.dayNumber)
        assertEquals(DayReasonCode.NEXT_IN_ROTATION, c.reason.code)
        assertEquals(1, c.lastDoneDayNumber)
        assertEquals(Kit.d("2026-12-02"), c.lastDoneDate)
        assertTrue(c.reason.text.contains("상체 A"), c.reason.text)
    }

    @Test
    fun `마지막 Day 다음은 Day 1 로 돌아간다`() {
        assertEquals(1, next(plan, Kit.history { did("2026-11-28", plan, 3); did("2026-12-02", plan, 4) }).dayNumber)
    }

    @Test
    fun `달력이 아니라 줄 서기 — 3주를 쉬어도 다음 순서에서 이어 간다`() {
        assertEquals(3, next(plan, Kit.history { did("2026-11-10", plan, 1); did("2026-11-14", plan, 2) }).dayNumber)
    }

    @Test
    fun `두 세트만 하고 그만둔 세션은 한 것으로 치지 않는다`() {
        val h = Kit.history { session("2026-12-02", day = 1) { ex("barbell-bench-press", 30.0, 10, sets = 2) } }
        assertEquals(1, next(plan, h).dayNumber)
        assertEquals(DayReasonCode.FIRST_DAY, next(plan, h).reason.code)
    }

    @Test
    fun `완료 버튼을 안 눌러도 절반 넘게 했으면 한 것이다(완료 세트 6개)`() {
        val h = Kit.history { session("2026-12-02", day = 1) { ex("barbell-bench-press", 30.0, 10); ex("cable-seated-row", 25.0, 12) } }
        assertEquals(2, next(plan, h).dayNumber)
    }

    @Test
    fun `완료하지 않은 세트와 누르기만 한 세트는 세지 않는다`() {
        val unfinished = Kit.history { session("2026-12-02", day = 1) { ex("barbell-bench-press", 30.0, 10, completed = false); ex("cable-seated-row", 25.0, 12, completed = false) } }
        assertEquals(1, next(plan, unfinished).dayNumber)
        val tapped = Kit.history { session("2026-12-02", day = 1) { ex("barbell-bench-press", 30.0, 10, tapped = true); ex("cable-seated-row", 25.0, 12, tapped = true) } }
        assertEquals(1, next(plan, tapped).dayNumber)
    }

    @Test
    fun `세션에 Day 번호가 없으면 종목이 가장 많이 겹치는 Day 로 본다`() {
        assertEquals(4, next(plan, Kit.history { did("2026-12-02", plan, 3, tag = false) }).dayNumber)
    }

    @Test
    fun `플랜과 상관없는 운동은 순서를 바꾸지 않는다`() {
        val h = Kit.history {
            did("2026-11-30", plan, 1)
            session("2026-12-02") { ex("kettlebell-swing", 12.0, 15); ex("goblet-kettlebell-squats", 12.0, 12) }
        }
        assertEquals(2, next(plan, h).dayNumber)
    }

    @Test
    fun `다음 Day 의 근육을 어제 썼으면 그다음 Day 를 먼저 하고 원래 순서를 알려 준다`() {
        val h = Kit.history { did("2026-12-04", ppl, 3, extra = listOf("barbell-bench-press", "dumbbell-seated-shoulder-press")) }
        val c = next(ppl, h)
        assertEquals(2, c.dayNumber)
        assertEquals(DayReasonCode.RECOVERY_48H, c.reason.code)
        assertEquals(1, c.alternativeDayNumber)
        assertTrue(c.reason.text.contains("밀기") && c.reason.text.contains("당기기"), c.reason.text)
    }

    /** 2026-12-23 524 의 5일 플랜 모양: 상체(밀기+당기기) · 하체 · 밀기 · 당기기 · 하체 */
    private val five = Kit.plan(
        Kit.day(1, "上半身", "UPPER", "barbell-bench-press", "cable-seated-row", "cable-pulldown", "ez-barbell-curl"),
        Kit.day(2, "下半身", "LOWER", "barbell-full-squat", "barbell-romanian-deadlift", "leg-extension-machine"),
        Kit.day(3, "プッシュ", "PUSH", "dumbbell-incline-bench-press", "dumbbell-seated-shoulder-press", "cable-pushdown"),
        Kit.day(4, "プル", "PULL", "cable-pulldown", "cable-seated-row", "ez-barbell-curl"),
        Kit.day(5, "レッグ", "LEGS", "barbell-deadlift", "leg-press-machine-normal-stance", "lying-leg-curl-machine"),
    )

    @Test
    fun `오늘 운동을 이미 했으면 회복은 내일 기준 — 어제 쓴 등은 내일이면 48시간이 지나 Day 4 를 건너뛰지 않는다(12-23 524)`() {
        // 12-03 하체 · 12-04 상체(로우·풀다운·컬 포함) · 오늘 12-05 밀기를 끝냄 → 다음은 내일 이후라 Day 4(당기기)
        val h = Kit.history { did("2026-12-03", five, 2); did("2026-12-04", five, 1); did(today, five, 3) }
        val c = Reco3.nextDay(Kit.input(today, plan = five, history = h))
        assertEquals(4, c.dayNumber, c.reason.text)
        assertEquals(DayReasonCode.NEXT_IN_ROTATION, c.reason.code)
        assertNull(c.alternativeDayNumber)
        // 이튿날 아침에 열어도 같은 Day(완료 메시지 "다음은 Day 4"와 홈이 어긋나지 않는다)
        assertEquals(4, Reco3.nextDay(Kit.input("2026-12-06", plan = five, history = h)).dayNumber)
    }

    @Test
    fun `오늘 운동에서 다음 Day 의 근육을 썼으면 내일 기준으로도 48시간 안 — 그다음 Day 를 먼저`() {
        val h = Kit.history {
            did("2026-12-03", five, 2)
            did(today, five, 3, extra = listOf("cable-pulldown", "cable-seated-row"))
        }
        val c = Reco3.nextDay(Kit.input(today, plan = five, history = h))
        assertEquals(5, c.dayNumber, c.reason.text)
        assertEquals(DayReasonCode.RECOVERY_48H, c.reason.code)
        assertEquals(4, c.alternativeDayNumber)
    }

    @Test
    fun `이틀이 지났으면 원래 순서대로`() {
        val h = Kit.history { did("2026-12-03", ppl, 3, extra = listOf("barbell-bench-press", "dumbbell-seated-shoulder-press")) }
        val c = next(ppl, h)
        assertEquals(1, c.dayNumber)
        assertNull(c.alternativeDayNumber)
    }

    @Test
    fun `직접 고른 Day 를 처방하고 이유를 USER_PICK 으로 적는다`() {
        val s = Reco3.session(Kit.input(today, plan = plan), 3)
        assertEquals(3, s.dayNumber)
        assertEquals(DayReasonCode.USER_PICK, s.dayReason.code)
        assertEquals(plan.days[2].exercises.map { it.exerciseId }, s.exercises.map { it.exerciseId })
    }

    @Test
    fun `세션 처방은 플랜 순서 그대로이고 웜업은 첫 주력 복합에만 붙는다`() {
        val h = Kit.history { session("2026-12-02", day = 4) { ex("barbell-bench-press", 60.0, 10, rx = Kit.rx(60.0, 10, 10, 12), effort = Effort.OK); ex("barbell-deadlift", 80.0, 10, sets = 3) } }
        val s = Reco3.session(Kit.input(today, plan = plan, history = h))
        assertEquals(1, s.dayNumber)
        assertEquals(plan.days[0].exercises.map { it.exerciseId }, s.exercises.map { it.exerciseId })
        assertTrue(s.exercises[0].warmups.isNotEmpty())
        assertTrue(s.exercises.drop(1).all { it.warmups.isEmpty() })
        assertTrue(s.removedExerciseIds.isEmpty())
        assertTrue(s.estimatedMinutes in 10..90, "${s.estimatedMinutes}")
        s.exercises.forEach { Kit.assertFeasible(it) }
    }

    private val upperOnly = Kit.history {
        did("2026-11-14", plan, 1); did("2026-11-18", plan, 3); did("2026-11-24", plan, 1); did("2026-12-01", plan, 3)
    }

    @Test
    fun `하체를 2주 넘게 건너뛰면 하체 주력 1종목 2세트를 맨 앞에 넣고 고립 종목 하나를 뺀다`() {
        val s = Reco3.session(Kit.input(today, plan = plan, history = upperOnly), 1)
        val first = s.exercises.first()
        assertTrue(first.catchUp)
        assertEquals("barbell-full-squat", first.slug)
        assertEquals(2, first.sets)
        assertEquals(ReasonCode.CATCH_UP, first.reason.code)
        assertTrue(first.reason.text.contains("하체") && first.reason.text.contains("3주"), first.reason.text)
        assertEquals(listOf(Kit.id("ez-barbell-curl")), s.removedExerciseIds)
        assertEquals(4, s.exercises.size)
        assertEquals(1, s.exercises.count { it.catchUp })
        s.exercises.forEach { Kit.assertFeasible(it) }
    }

    @Test
    fun `하체 Day 를 하는 날에는 보충이 없다`() {
        val s = Reco3.session(Kit.input(today, plan = plan, history = upperOnly), 2)
        assertFalse(s.exercises.any { it.catchUp })
    }

    @Test
    fun `하체를 최근에 했으면 보충이 없다`() {
        val h = upperOnly + Kit.history { session("2026-11-27", day = 2, id = 50) { ex("barbell-full-squat", 40.0, 10); ex("barbell-romanian-deadlift", 30.0, 10) } }
        assertFalse(Reco3.session(Kit.input(today, plan = plan, history = h), 1).exercises.any { it.catchUp })
    }

    @Test
    fun `보충을 오늘 뺐으면 다시 넣지 않고, 4주 안에 두 번 뺐으면 넣지 않는다`() {
        val squat = Kit.id("barbell-full-squat")
        fun has(vararg dates: String) = Reco3.session(
            Kit.input(today, plan = plan, history = upperOnly, dismissals = dates.map { CatchUpDismissal(squat, Kit.d(it)) }), 1,
        ).exercises.any { it.catchUp }
        assertTrue(has())
        assertFalse(has(today))
        assertTrue(has("2026-11-25"))
        assertFalse(has("2026-11-12", "2026-11-25"))
        assertTrue(has("2026-10-01", "2026-11-25")) // 4주가 지난 것은 세지 않는다
    }

    @Test
    fun `다른 세션이 3회 미만이면 보충하지 않는다`() {
        val h = Kit.history { did("2026-11-14", plan, 1); did("2026-12-01", plan, 3) }
        assertFalse(Reco3.session(Kit.input(today, plan = plan, history = h), 1).exercises.any { it.catchUp })
    }
}
