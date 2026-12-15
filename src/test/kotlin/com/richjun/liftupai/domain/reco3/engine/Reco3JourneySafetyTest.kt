package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** API 여정에서 확인한 안전 경계. DESIGN 4.6 및 13·14장의 예외가 함께 적용돼야 한다. */
class Reco3JourneySafetyTest {
    private val bench = "barbell-bench-press"
    private val squat = "barbell-full-squat"
    private val machine = "chest-press-machine"
    private val today = "2026-04-24"

    @Test
    fun `beginner squat and hinge keep three reps in reserve for the first four visits`() {
        for (slug in listOf(squat, "barbell-deadlift")) {
            val h = Kit.History()
            repeat(5) { i ->
                val x = Reco3.exercise(Kit.input(today, history = h.sets), Kit.id(slug))
                if (i < 4) assertTrue(x.rirTarget!! >= 3, "$slug visit ${i + 1}: ${x.rirTarget}")
                else assertEquals(2.0, x.rirTarget)
                h.session("2026-04-${12 + 3 * i}") { ex(slug, 30.0, 10, rx = Kit.rx(30.0, 10, 10, 14)) }
            }
        }
    }

    @Test
    fun `even a single coarse step or a failed heavier attempt cannot bypass the first squat cap`() {
        val light = Kit.input(today, workingWeights = listOf(WorkingWeight(Kit.id(squat), 10.0, 10, Kit.d(today))))
        val x = Reco3.exercise(light, Kit.id(squat))
        assertTrue(x.adjust?.easyKg?.let { it <= 11.5 } != false, "10kg 다음 칸이 20kg이어도 15% 한도")
        val history = Kit.history {
            session("2026-04-21") {
                ex(squat, 30.0, 10, rx = Kit.rx(30.0, 10, 10, 14), first = Effort.EASY, sets = 2)
                ex(squat, 60.0, 2, completed = false, sets = 1)
            }
        }
        val next = Reco3.exercise(Kit.input(today, history = history), Kit.id(squat))
        assertTrue(next.loadKg!! in 30.0..34.5, "30kg 성공·60kg 미완료 → ${next.loadKg}")
    }

    @Test
    fun `no lower machine pin never turns into a low rep prescription for protected users`() {
        for (age in listOf(14, 65, 29)) {
            val h = Kit.history {
                session("2026-04-21") { ex(machine, 5.0, 3, rx = Kit.rx(5.0, 10, 10, 18), effort = Effort.HARD) }
            }
            val x = Reco3.exercise(Kit.input(today, Kit.beginnerMale.copy(age = age), h), Kit.id(machine))
            assertTrue(x.belowLadder)
            if (age == 29) assertEquals(3, x.targetReps) // 13·14장, 성인의 큰 한 칸은 실제 가능한 횟수를 우선한다.
            else assertTrue(x.targetReps >= 8, "$age / ${x.targetReps}")
            assertNull(x.adjust?.easyKg, "최저 칸도 못 한 직후에는 더 무거운 무게를 권하지 않는다")
        }
    }

    @Test
    fun `a newly cautious profile cannot inherit a five rep target`() {
        val h = Kit.history {
            session("2026-04-21") { ex(bench, 50.0, 5, rx = Kit.rx(50.0, 5, 5, 7), effort = Effort.OK) }
        }
        val p = Kit.beginnerMale.copy(age = 60, level = Level.INTERMEDIATE, goal = Goal.STRENGTH)
        val x = Reco3.exercise(Kit.input(today, p, h), Kit.id(bench))
        assertTrue(x.targetReps >= 8, "${x.targetReps}")
        assertTrue(x.loadKg!! < 50, "5회가 한계인 무게 그대로 8회를 시키지 않는다")
    }

    @Test
    fun `a protected first bodyweight step is not suggested to an injured beginner`() {
        val blocked = Kit.id("knee-push-up")
        val input = Kit.input(today).copy(blockedExerciseIds = setOf(blocked))
        val x = Reco3.exercise(input, Kit.id("diamond-push-up"))
        assertNotEquals(blocked, x.swap?.exerciseId)
        assertEquals(Kit.id("incline-push-up"), x.swap?.exerciseId)
    }

    @Test
    fun `blocked exercises are never added by substitutions while the saved day stays as chosen`() {
        val ids = setOf(Kit.id(squat), Kit.id("barbell-deadlift"))
        val plan = Kit.plan(Kit.day(1, "하체", "LOWER", squat), Kit.day(2, "상체", "UPPER", bench))
        val input = Kit.input(today, plan = plan).copy(blockedExerciseIds = ids)
        // 저장된 Day 의 종목은 사용자가 고른 것 — 빼지 않는다(12-16 대표 결정 대기).
        assertEquals(listOf(Kit.id(squat)), Reco3.session(input, 1).exercises.map { it.exerciseId })
        val other = Reco3.session(input, 2, swaps = mapOf(Kit.id(bench) to Kit.id(squat)))
        assertFalse(other.exercises.any { it.exerciseId in ids })
    }

    @Test
    fun `a coarse return step cannot silently cut a third after a long break`() {
        val h = Kit.history {
            session("2025-09-01") { ex(machine, 15.0, 10, rx = Kit.rx(15.0, 10, 10, 16), effort = Effort.OK) }
        }
        val p = Kit.beginnerMale.copy(level = Level.INTERMEDIATE)
        val x = Reco3.exercise(Kit.input(today, p, h), Kit.id(machine))
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, x.reason.code)
        assertEquals(15.0, x.loadKg, "15kg에서 다음 칸 10kg은 감량 한도 밖이다")
        assertTrue(x.askFirstSet)
        assertNull(x.baseLoadKg)
    }

    @Test
    fun `a missed hard hold is retried in achievable five second steps`() {
        val slug = "plank-on-elbows"
        val h = Kit.history {
            session("2026-04-21") {
                ex(slug, 0.0, 27, seconds = 27, rx = Kit.rx(null, 60, 20, 60, seconds = 60), effort = Effort.HARD)
            }
        }
        val next = Reco3.exercise(Kit.input(today, history = h), Kit.id(slug))
        assertEquals(25, next.targetSeconds)
        assertEquals(ReasonCode.RETRY, next.reason.code)
        Kit.assertFeasible(next)
    }

    @Test
    fun `a repeat substitute retains its return reason and recovery weight`() {
        val h = Kit.history {
            session("2026-03-10") { ex(machine, 40.0, 10, rx = Kit.rx(40.0, 10, 10, 14), effort = Effort.OK) }
        }
        val input = Kit.input(today, history = h, plan = Kit.plan(Kit.day(1, "가슴", "PUSH", bench)))
        val x = Reco3.session(input, 1, swaps = mapOf(Kit.id(bench) to Kit.id(machine))).exercises.single()
        assertEquals(Kit.id(bench), x.swappedFromExerciseId)
        assertEquals(35.0, x.loadKg)
        assertEquals(40.0, x.baseLoadKg)
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, x.reason.code)
        assertTrue(x.reason.text.contains("40"))
    }

    @Test
    fun `a failed first pushup is not credited as mastering that step`() {
        val h = Kit.history {
            session("2026-04-21") {
                ex("push-ups-bodyweight", 0.0, 2, sets = 2, rx = Kit.rx(null, 8, 8, 15), effort = Effort.HARD)
            }
        }
        val next = Reco3.exercise(Kit.input(today, history = h), Kit.id("diamond-push-up"))
        assertEquals(Kit.id("knee-push-up"), next.swap?.exerciseId)
    }

    @Test
    fun `a hard hold within a step or missed only on later sets can be repeated`() {
        val slug = "plank-on-elbows"
        for (seconds in listOf(listOf(55, 53), listOf(60, 45), listOf(60, 60))) {
            val history = Kit.history {
                session("2026-04-21") {
                    ex(slug, 0.0, seconds.first(), repsEach = seconds, rx = Kit.rx(null, 60, 20, 60, seconds = 60), effort = Effort.HARD)
                }
            }
            val next = Reco3.exercise(Kit.input(today, history = history), Kit.id(slug))
            assertEquals(60, next.targetSeconds, "$seconds")
            assertEquals(ReasonCode.HARD_HOLD, next.reason.code)
        }
    }

    @Test
    fun `a successful intermediate first set adjustment keeps the pre-break load in reach`() {
        // 112일 전 50kg, 복귀 40kg → 쉬움으로 45kg, 종목 끝 적당. 45kg이 새 원래 무게가 아니다.
        fun next(first: Effort?, effort: Effort?, reps: Int, start: Double = 40.0): ExerciseRx {
            val h = Kit.history {
                session("2025-12-30") { ex(machine, 50.0, 10, rx = Kit.rx(50.0, 10, 10, 14), effort = Effort.OK) }
                session("2026-04-21") {
                    ex(machine, 40.0, 10, loadsEach = listOf(start, 45.0), repsEach = listOf(10, reps),
                        rx = Kit.rx(40.0, 10, 10, 14, ReasonCode.RETURN_AFTER_BREAK, base = 50.0), first = first, effort = effort)
                }
            }
            return Reco3.exercise(Kit.input(today, history = h), Kit.id(machine)).also(Kit::assertFeasible)
        }
        val up = next(Effort.EASY, Effort.OK, 10)
        assertEquals(50.0, up.loadKg)
        assertEquals(ReasonCode.RETURN_UP, up.reason.code)
        assertNull(up.baseLoadKg)
        assertEquals(45.0, next(Effort.EASY, Effort.HARD, 10).loadKg)
        assertEquals(45.0, next(Effort.EASY, Effort.OK, 9).loadKg)
        assertEquals(45.0, next(Effort.EASY, null, 10).loadKg)
        assertEquals(45.0, next(null, Effort.OK, 10).loadKg)
        assertEquals(45.0, next(Effort.EASY, Effort.OK, 10, start = 45.0).loadKg)
    }

    @Test
    fun `a failed first bodyweight level cannot put a protected trainee on compound triples`() {
        val slug = "bodyweight-glute-bridge"
        val h = Kit.history {
            session("2026-04-21") { ex(slug, 0.0, 2, sets = 2, rx = Kit.rx(null, 8, 8, 15), effort = Effort.HARD) }
        }
        for (age in listOf(14, 65)) {
            val next = Reco3.exercise(Kit.input(today, Kit.beginnerMale.copy(age = age), h), Kit.id(slug))
            Kit.assertFeasible(next)
            assertTrue(next.isCompound)
            assertEquals(8, next.targetReps)
            assertEquals(ReasonCode.TOO_HEAVY_DOWN, next.reason.code)
            assertTrue(next.reason.text.contains("쉬운"))
        }
        // 보호 대상이 아닌 경우 14장 15항의 수행치부터 재시도하는 규칙은 그대로.
        assertEquals(3, Reco3.exercise(Kit.input(today, history = h), Kit.id(slug)).targetReps)
    }
}
