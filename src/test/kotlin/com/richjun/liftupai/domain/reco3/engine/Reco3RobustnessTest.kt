package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Random

/**
 * 아무렇게나 만든 기록(이상한 무게·횟수·날짜, 미완료, 가짜 탭, 직접 입력 무게)을 넣어도
 * 예외 없이, 실행 가능한 처방이, 기록 순서와 상관없이 똑같이 나오는지. 씨앗은 고정이라 결과는 매번 같다.
 */
class Reco3RobustnessTest {
    private val today = Kit.d("2026-12-05")
    private val pool = Kit.rows.filter { it.planEligible }.map { it.ref }
    private val oddLoads = listOf(0.0, 0.5, 1.0, 2.5, 3.0, 7.5, 11.0, 20.0, 22.5, 27.5, 33.0, 40.0, 62.5, 100.0, 180.0, 599.0, 700.0, -5.0, Double.NaN)
    private val oddReps = listOf(0, 1, 2, 3, 5, 8, 10, 12, 15, 20, 30, 50, 100, 400)

    private fun <T> Random.pick(xs: List<T>): T = xs[nextInt(xs.size)]

    private fun scenario(seed: Long): Pair<EngineInput, List<Long>> {
        val r = Random(seed)
        val profile = ProfileSnapshot(
            sex = r.pick(Sex.values().toList()), age = r.pick(listOf(null, 15, 29, 55, 72)), weightKg = r.pick(listOf(null, 38.0, 69.0, 120.0)),
            heightCm = r.pick(listOf(null, 150.0, 172.0, 195.0)), level = r.pick(Level.values().toList()), goal = r.pick(Goal.values().toList()),
            locale = r.pick(listOf("ko", "en", "ja", "es")), pushupMax = r.pick(listOf(null, 0, 12, 60)), squatMax = r.pick(listOf(null, 0, 20, 80)),
        )
        val slugs = (1..8).map { r.pick(pool).slug }.distinct()
        val plan = PlanSnapshot(1, slugs.chunked(3).mapIndexed { i, chunk ->
            PlanDay(i + 1, "Day ${i + 1}", r.pick(listOf("UPPER", "LOWER", "PUSH", "PULL", "LEGS", "FULL_BODY", null)), chunk.mapIndexed { j, s -> PlanExercise(Kit.id(s), j + 1, sets = r.pick(listOf(null, 2, 3, 4))) })
        })
        val history = Kit.history {
            repeat(r.nextInt(14)) {
                val date = today.minusDays(r.nextInt(210).toLong() - 5)
                session(date.toString(), day = r.pick(listOf(null, 1, 2, 3, 9))) {
                    for (slug in slugs.filter { r.nextInt(3) > 0 }) {
                        val load = if (r.nextInt(4) == 0) r.pick(oddLoads) else r.pick(listOf(5.0, 10.0, 20.0, 30.0, 40.0))
                        val reps = if (r.nextInt(4) == 0) r.pick(oddReps) else 8 + r.nextInt(8)
                        val rx = if (r.nextBoolean()) IssuedRx(
                            loadKg = r.pick(listOf(null, load, 20.0, 35.0)), targetReps = r.pick(listOf(reps, 10, 12, 1)), repLo = 8, repHi = 15,
                            reasonCode = r.pick(ReasonCode.values().toList()), baseLoadKg = r.pick(listOf(null, null, 45.0, load)), tempo = r.nextInt(5) == 0,
                            targetSeconds = r.pick(listOf(null, 30)),
                        ) else null
                        ex(
                            slug, load, reps, sets = 1 + r.nextInt(4), completed = r.nextInt(5) > 0, rx = rx,
                            effort = r.pick(listOf(null, null, Effort.EASY, Effort.OK, Effort.HARD)), first = r.pick(listOf(null, null, null, Effort.EASY, Effort.HARD)),
                            tapped = r.nextInt(8) == 0, batch = r.nextInt(8) == 0, source = if (r.nextInt(10) == 0) SetSource.CHAT_LOG else SetSource.APP,
                            seconds = r.pick(listOf(null, null, 45)),
                        )
                    }
                }
            }
        }
        val ww = (0 until r.nextInt(3)).map { WorkingWeight(Kit.id(r.pick(slugs)), r.pick(oddLoads), r.pick(oddReps), today.minusDays(r.nextInt(250).toLong() - 3)) }
        val dismissals = (0 until r.nextInt(3)).map { CatchUpDismissal(Kit.id(r.pick(slugs)), today.minusDays(r.nextInt(40).toLong())) }
        val input = EngineInput(
            today = today, profile = profile, context = TrainingContext(r.pick(listOf(2, 4, 6)), r.pick(listOf(20, 45, 90))), plan = plan,
            history = history, catalog = Kit.catalog, exercises = Kit.refs, workingWeights = ww, catchUpDismissals = dismissals,
            activeSessionId = r.pick(listOf(null, null, 1L)),
        )
        return input to slugs.map { Kit.id(it) }
    }

    @Test
    fun `아무 기록 400가지 — 종목 처방이 항상 실행 가능하다`() {
        for (seed in 1L..400L) {
            val (input, ids) = scenario(seed)
            for (id in ids) {
                val rx = runCatching { Reco3.exercise(input, id) }.getOrElse { throw AssertionError("seed $seed, ${Kit.refs[id]?.slug}", it) }
                runCatching { Kit.assertFeasible(rx) }.getOrElse { throw AssertionError("seed $seed: ${it.message}", it) }
                assertTrue(rx.confidence in 0.0..1.0 && (rx.estE1rm == null || rx.estE1rm!!.isFinite()), "seed $seed ${rx.slug}")
                rx.baseLoadKg?.let { assertTrue(rx.loadUnit == LoadUnit.ASSIST || it > rx.loadKg!!, "seed $seed ${rx.slug}: base $it <= ${rx.loadKg}") }
                assertTrue(rx.warmups.all { it.loadKg < rx.loadKg!! && it.reps > 0 }, "seed $seed ${rx.slug}")
            }
        }
    }

    @Test
    fun `아무 기록 400가지 — 세션 처방과 다음 Day 가 예외 없이 나오고 플랜 안의 Day 다`() {
        for (seed in 1L..400L) {
            val (input, _) = scenario(seed)
            val choice = Reco3.nextDay(input)
            val dayNumbers = input.plan!!.days.map { it.dayNumber }
            assertTrue(choice.dayNumber in dayNumbers, "seed $seed: ${choice.dayNumber}")
            val s = Reco3.session(input)
            assertEquals(choice.dayNumber, s.dayNumber, "seed $seed")
            val day = input.plan!!.days.first { it.dayNumber == s.dayNumber }
            assertEquals(day.exercises.size + s.exercises.count { it.catchUp } - s.removedExerciseIds.size, s.exercises.size, "seed $seed")
            assertEquals(s.exercises.size, s.exercises.map { it.exerciseId }.distinct().size, "seed $seed: 같은 종목이 두 번")
            assertTrue(s.exercises.count { it.catchUp } <= 1 && s.removedExerciseIds.size <= 1, "seed $seed")
            s.exercises.forEach { Kit.assertFeasible(it) }
            for (n in dayNumbers) Reco3.session(input, n).exercises.forEach { Kit.assertFeasible(it) }
            assertTrue(Reco3.session(input, 99).exercises.isEmpty())
        }
    }

    @Test
    fun `아무 기록 200가지 — 기록과 입력의 순서를 섞어도 결과가 같다`() {
        for (seed in 1L..200L) {
            val (input, ids) = scenario(seed)
            val shuffled = input.copy(
                history = input.history.shuffled(Random(seed)), workingWeights = input.workingWeights.reversed(),
                catchUpDismissals = input.catchUpDismissals.reversed(),
            )
            assertEquals(Reco3.session(input), Reco3.session(shuffled), "seed $seed")
            assertEquals(Reco3.strength(input), Reco3.strength(shuffled), "seed $seed")
            assertEquals(ids.map { Reco3.exercise(input, it) }, ids.map { Reco3.exercise(shuffled, it) }, "seed $seed")
        }
    }

    @Test
    fun `내 무게 목록의 무게는 항상 양수이고 종목마다 하나다`() {
        for (seed in 1L..200L) {
            val (input, _) = scenario(seed)
            val views = Reco3.strength(input)
            assertEquals(views.size, views.map { it.exerciseId }.distinct().size, "seed $seed")
            for (v in views) {
                assertTrue(v.loadKg.isFinite() && v.loadKg >= 0 && v.reps >= 1, "seed $seed: $v")
                assertTrue(v.confidence in 0.0..1.0, "seed $seed: $v")
                assertTrue(v.loadUnit !in setOf(LoadUnit.NONE, LoadUnit.TIME), "seed $seed: $v")
            }
        }
    }
}
