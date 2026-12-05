package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 무게 없는 종목(DESIGN 4.8): 횟수 → 템포 → 다음 단계, 버티기는 20 → 60초. */
class Reco3BodyweightTest {
    private val today = "2026-12-05"
    private val pushup = "push-ups-bodyweight"
    private val plank = "plank-on-elbows"
    private val strong = Kit.beginnerMale.copy(pushupMax = 15)

    private fun after(reps: Int, target: Int = reps, effort: Effort? = Effort.OK, tempo: Boolean = false, date: String = "2026-12-02", slug: String = pushup): ExerciseRx {
        val h = Kit.history { session(date) { ex(slug, 0.0, reps, rx = Kit.rx(null, target, 8, 15, tempo = tempo), effort = effort) } }
        return Reco3.exercise(Kit.input(today, strong, history = h), Kit.id(slug)).also { Kit.assertFeasible(it) }
    }

    private fun hold(seconds: Int, target: Int = seconds, effort: Effort? = Effort.OK, date: String = "2026-12-02"): ExerciseRx {
        val h = Kit.history { session(date) { ex(plank, 0.0, seconds, seconds = seconds, rx = Kit.rx(null, target, 20, 60, seconds = target), effort = effort) } }
        return Reco3.exercise(Kit.input(today, history = h), Kit.id(plank)).also { Kit.assertFeasible(it) }
    }

    @Test
    fun `처음에는 범위 시작 횟수, 무게 없음`() {
        val rx = Reco3.exercise(Kit.input(today, strong), Kit.id(pushup))
        Kit.assertFeasible(rx)
        assertEquals(ReasonCode.COLD_START, rx.reason.code)
        assertEquals(LoadUnit.NONE, rx.loadUnit)
        assertNull(rx.loadKg)
        assertEquals(8, rx.targetReps)
        assertEquals(8, rx.repLo)
        assertEquals(15, rx.repHi)
        assertNull(rx.swap)
        assertNull(rx.adjust)
    }

    @Test
    fun `목표를 채우면 1회 더`() {
        val rx = after(10)
        assertEquals(ReasonCode.PROGRESS_REPS, rx.reason.code)
        assertEquals(11, rx.targetReps)
        assertFalse(rx.tempo)
    }

    @Test
    fun `15회를 채우면 템포(내려갈 때 3초)로 넘어가 다시 8회부터`() {
        val rx = after(15)
        assertEquals(ReasonCode.PROGRESS_LOAD, rx.reason.code)
        assertTrue(rx.tempo)
        assertEquals(8, rx.targetReps)
        assertTrue(rx.reason.text.contains("3초"), rx.reason.text)
    }

    @Test
    fun `템포로도 15회를 채우면 다음 단계 동작을 권한다`() {
        val rx = after(15, tempo = true)
        assertEquals(ReasonCode.PROGRESS_LOAD, rx.reason.code)
        val swap = assertNotNull(rx.swap).let { rx.swap!! }
        assertEquals(SwapDirection.HARDER, swap.direction)
        assertEquals(5, Kit.profileOf(swap.slug).bwRank)
        assertEquals(Kit.id(swap.slug), swap.exerciseId)
        assertTrue(rx.reason.text.contains(Kit.ref(swap.slug).name), rx.reason.text)
    }

    @Test
    fun `가장 높은 단계에서는 템포 15회를 유지한다`() {
        val rx = after(15, tempo = true, slug = "archer-push-up")
        assertEquals(ReasonCode.PROGRESS_REPS, rx.reason.code)
        assertEquals(15, rx.targetReps)
        assertNull(rx.swap)
    }

    @Test
    fun `범위 시작보다 2회 넘게 모자라면 한 단계 쉬운 동작을 권한다`() {
        val rx = after(4, target = 8, effort = null)
        assertEquals(ReasonCode.TOO_HEAVY_DOWN, rx.reason.code)
        assertEquals(SwapDirection.EASIER, rx.swap!!.direction)
        assertEquals("knee-push-up", rx.swap!!.slug)
    }

    @Test
    fun `템포가 어려웠으면 단계를 내리지 않고 템포만 푼다`() {
        val rx = after(4, target = 8, effort = null, tempo = true)
        assertEquals(ReasonCode.TOO_HEAVY_DOWN, rx.reason.code)
        assertFalse(rx.tempo)
        assertNull(rx.swap)
        assertEquals(8, rx.targetReps)
    }

    @Test
    fun `힘들었으면 같은 목표, 쉬웠으면 3회 더`() {
        val hard = after(10, effort = Effort.HARD)
        assertEquals(ReasonCode.HARD_HOLD, hard.reason.code)
        assertEquals(10, hard.targetReps)
        val easy = after(10, effort = Effort.EASY)
        assertEquals(ReasonCode.EASY_UP, easy.reason.code)
        assertEquals(13, easy.targetReps)
    }

    @Test
    fun `조금 모자랐으면 한 만큼을 다시 목표로`() {
        val rx = after(9, target = 11, effort = null)
        assertEquals(ReasonCode.RETRY, rx.reason.code)
        assertEquals(9, rx.targetReps)
    }

    @Test
    fun `4주 넘게 쉬었으면 2회 줄여 시작한다`() {
        val rx = after(12, date = "2026-10-20")
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, rx.reason.code)
        assertEquals(10, rx.targetReps)
    }

    @Test
    fun `처방 없는 옛 기록의 많은 횟수도 범위 안으로 맞춘다`() {
        val h = Kit.history { session("2026-12-02") { ex(pushup, 0.0, 40) } }
        val rx = Reco3.exercise(Kit.input(today, strong, history = h), Kit.id(pushup))
        Kit.assertFeasible(rx)
        assertTrue(rx.targetReps in 8..15)
    }

    @Test
    fun `시작 단계 — 온보딩 푸시업 횟수`() {
        fun rank(n: Int?, level: Level = Level.BEGINNER) = Bodyweight.startRank(Kit.beginnerMale.copy(pushupMax = n, level = level), BwLadder.PUSH, 7)
        assertEquals(2, rank(0))
        assertEquals(2, rank(2))
        assertEquals(3, rank(3))
        assertEquals(3, rank(9))
        assertEquals(4, rank(10))
        assertEquals(4, rank(24))
        assertEquals(5, rank(25))
        assertEquals(3, rank(null))
        assertEquals(4, rank(null, Level.INTERMEDIATE))
        assertEquals(2, Bodyweight.startRank(Kit.beginnerMale.copy(squatMax = 15), BwLadder.HIP, 3))
        assertEquals(1, Bodyweight.startRank(Kit.beginnerMale.copy(squatMax = 0), BwLadder.HIP, 3))
    }

    @Test
    fun `처음인데 플랜의 동작이 시작 단계보다 높으면 쉬운 동작을 권한다`() {
        val weak = Kit.beginnerMale.copy(pushupMax = 1)
        val rx = Reco3.exercise(Kit.input(today, weak), Kit.id(pushup))
        assertEquals(ReasonCode.COLD_START, rx.reason.code)
        assertEquals(SwapDirection.EASIER, rx.swap!!.direction)
        assertEquals("incline-push-up", rx.swap!!.slug)
        // 이미 쉬운 동작이면 권하지 않는다.
        assertNull(Reco3.exercise(Kit.input(today, weak), Kit.id("incline-push-up")).swap)
    }

    @Test
    fun `플랭크는 20초에서 시작한다`() {
        val rx = Reco3.exercise(Kit.input(today), Kit.id(plank))
        Kit.assertFeasible(rx)
        assertEquals(LoadUnit.TIME, rx.loadUnit)
        assertEquals(20, rx.targetSeconds)
        assertEquals(20, rx.targetReps)
        assertEquals(20, rx.repLo)
        assertEquals(60, rx.repHi)
    }

    @Test
    fun `플랭크는 목표를 버티면 5초씩 늘린다`() {
        assertEquals(25, hold(20).targetSeconds)
        assertEquals(50, hold(47, target = 45).targetSeconds)
        assertEquals(60, hold(58, target = 55).targetSeconds)
        assertEquals(ReasonCode.PROGRESS_REPS, hold(30).reason.code)
    }

    @Test
    fun `플랭크 60초를 채우면 다음 단계, 힘들었으면 그대로, 못 버텼으면 한 만큼`() {
        val up = hold(60)
        assertEquals(ReasonCode.PROGRESS_LOAD, up.reason.code)
        assertEquals("side-plank", up.swap!!.slug)
        assertEquals(20, up.targetSeconds)
        assertEquals(40, hold(40, effort = Effort.HARD).targetSeconds)
        val retry = hold(33, target = 40, effort = null)
        assertEquals(ReasonCode.RETRY, retry.reason.code)
        assertEquals(30, retry.targetSeconds)
    }

    @Test
    fun `구버전 앱이 초를 횟수 칸에 적어도 읽는다`() {
        val h = Kit.history { session("2026-12-02") { ex(plank, 0.0, 30) } }
        val rx = Reco3.exercise(Kit.input(today, history = h), Kit.id(plank))
        assertEquals(35, rx.targetSeconds)
    }

    @Test
    fun `유산소는 플랜에 저장된 시간을 그대로 쓴다`() {
        val cardio = Kit.rows.first { val p = Kit.catalog.resolve(it.ref); p.loadUnit == LoadUnit.TIME && p.role == Role.CARDIO && p.family != Family.MOBILITY }.ref
        val plan = PlanSnapshot(1, listOf(PlanDay(1, "유산소", "CARDIO", listOf(PlanExercise(cardio.id, 1, sets = 1, seconds = 900)))))
        val rx = Reco3.session(Kit.input(today, plan = plan)).exercises.single()
        Kit.assertFeasible(rx)
        assertEquals(900, rx.targetSeconds)
        assertEquals(15, rx.targetReps) // 분
        assertEquals(1, rx.sets)
        assertEquals(ReasonCode.USER_SET, rx.reason.code)
        assertEquals(600, Reco3.exercise(Kit.input(today), cardio.id).targetSeconds) // 저장값이 없으면 10분
    }

    @Test
    fun `코어는 10에서 20회, 전신 컨디셔닝은 15에서 30회`() {
        val crunch = Reco3.exercise(Kit.input(today), Kit.id("abdominal-crunches"))
        assertEquals(10 to 20, crunch.repLo to crunch.repHi)
        val jack = Reco3.exercise(Kit.input(today), Kit.id("jumping-jack"))
        assertEquals(15 to 30, jack.repLo to jack.repHi)
        Kit.assertFeasible(crunch); Kit.assertFeasible(jack)
    }
}
