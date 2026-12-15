package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 교차 리뷰(Astra 6.3 · Gemini Neon, 2026-12-15)가 찾은 엔진 결함의 회귀 테스트.
 * 각 테스트 이름에 리뷰가 든 장면과 예전 값을 적었다.
 */
class Reco3Review1215Test {
    private val today = "2026-12-05"
    private val bench = "barbell-bench-press"
    private val squat = "barbell-full-squat"
    private val dbBench = "dumbbell-bench-press"
    private val chestPress = "chest-press-machine"
    private val pushup = "push-ups-bodyweight"

    private fun input(h: List<PerformedSet>, profile: ProfileSnapshot = Kit.beginnerMale, ww: List<WorkingWeight> = emptyList(),
                      plan: PlanSnapshot? = null, day: String = today, blocked: Set<Long> = emptySet()) =
        Kit.input(day, profile = profile, history = h, workingWeights = ww, plan = plan).copy(blockedExerciseIds = blocked)

    private fun rx(h: List<PerformedSet>, slug: String, profile: ProfileSnapshot = Kit.beginnerMale, ww: List<WorkingWeight> = emptyList(),
                   plan: PlanSnapshot? = null, day: String = today) =
        Reco3.exercise(input(h, profile, ww, plan, day), Kit.id(slug)).also { Kit.assertFeasible(it) }

    private fun steady(h: Kit.History, slug: String, load: Double, dates: List<String>, lo: Int = 10, hi: Int = 12) {
        for (d in dates) h.session(d) { ex(slug, load, lo, rx = Kit.rx(load, lo, lo, hi), effort = Effort.OK) }
    }

    // ── 무게 반올림 ───────────────────────────────────────────────────────────

    @Test
    fun `소수 셋째 자리 무게(10_125kg) 하나로 엔진 전체가 예외를 던지지 않는다`() {
        // 예전: r2(10.125) = 10.13 으로 묶은 뒤 same(10.125, 10.13) 으로 다시 찾아 한 세트도 안 남고 minOf 가 NoSuchElementException.
        for (kg in listOf(10.125, 22.685, 45.355)) {
            val h = Kit.history { session("2026-12-02") { ex(dbBench, kg, 10) } }
            val s = Reco3.session(input(h, plan = Kit.plan(Kit.day(1, "가슴", "PUSH", bench, dbBench))), 1)
            assertEquals(2, s.exercises.size, "$kg")
            assertNotNull(rx(h, dbBench).loadKg)
        }
    }

    // ── 쉬고 돌아올 때의 기준 무게 ────────────────────────────────────────────

    @Test
    fun `1회 최대 무게를 알려 주고 14일 쉬면 그 무게가 아니라 10회 무게에서 5퍼센트 낮춘다 - 예전 95kg x 10회`() {
        val male70 = Kit.beginnerMale.copy(weightKg = 70.0)
        val ww = listOf(WorkingWeight(Kit.id(bench), 100.0, 1, Kit.d("2026-11-21")))
        val day13 = rx(emptyList(), bench, male70, ww, day = "2026-12-04")
        val day14 = rx(emptyList(), bench, male70, ww, day = "2026-12-05")
        assertTrue(day13.loadKg!! <= 75.0, "13일 ${day13.loadKg}")
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, day14.reason.code)
        assertTrue(day14.loadKg!! < day13.loadKg!!, "14일 ${day14.loadKg} vs 13일 ${day13.loadKg}")
        assertTrue(day14.loadKg!! <= 72.5, "${day14.loadKg}")
        assertTrue(day14.targetReps >= 8)
        // 원래 무게로 기억하는 것도 10회 무게다(100kg 이 아니다)
        assertTrue((day14.baseLoadKg ?: 0.0) <= 75.0, "${day14.baseLoadKg}")
    }

    @Test
    fun `100kg x 10회 처방에 1회만 하고 힘들었으면 29일 뒤에도 낮춘 무게에서 다시 낮춘다 - 예전 90kg`() {
        val h = Kit.history {
            session("2026-11-05") { ex(bench, 100.0, 1, rx = Kit.rx(100.0, 10, 10, 12), effort = Effort.HARD, repsEach = listOf(1, 1, 1)) }
        }
        val day28 = rx(h, bench, day = "2026-12-03")
        val day29 = rx(h, bench, day = "2026-12-04")
        assertEquals(75.0, day28.loadKg)
        assertTrue(day29.loadKg!! <= 75.0, "29일 ${day29.loadKg}")
        assertTrue((day29.baseLoadKg ?: day29.loadKg!!) <= 75.0, "${day29.baseLoadKg}")
    }

    @Test
    fun `224일 넘게 쉰 초보는 표 기본값 아래로 내려가지 않는다`() {
        val h = Kit.history { session("2026-03-01") { ex(bench, 22.5, 10, rx = Kit.rx(22.5, 10, 10, 12), effort = Effort.OK) } }
        val r = rx(h, bench)
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, r.reason.code)
        assertTrue(r.loadKg!! in 20.0..22.5, "${r.loadKg}")
    }

    // ── 같은 계열을 최근에 했다는 근거 ────────────────────────────────────────

    @Test
    fun `어제 무릎 푸시업 1회로 두 달 쉰 벤치의 쉰 기간 감량이 지워지지 않는다 - 예전 82_5kg 로 오히려 증량`() {
        val base = Kit.history { session("2026-10-06") { ex(bench, 80.0, 12, rx = Kit.rx(80.0, 12, 10, 12), effort = Effort.OK) } }
        val withKnee = base + Kit.history { session("2026-12-04", id = 90) { ex("knee-push-up", 0.0, 1, sets = 1, effort = Effort.HARD) } }
        val a = rx(base, bench)
        val b = rx(withKnee, bench)
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, b.reason.code)
        assertEquals(a.loadKg, b.loadKg)
        assertTrue(b.loadKg!! < 80.0, "${b.loadKg}")
    }

    @Test
    fun `같은 계열의 무게 종목을 최근에 했으면 쉰 것이 아니다 - 그 규칙은 그대로`() {
        val h = Kit.history {
            session("2026-10-06") { ex(bench, 60.0, 10, rx = Kit.rx(60.0, 10, 10, 12), effort = Effort.OK) }
            session("2026-12-03") { ex(dbBench, 22.0, 10, rx = Kit.rx(22.0, 10, 10, 12), effort = Effort.OK) }
        }
        // 이 종목만 오래됐고 같은 계열은 이틀 전에 했다 → 감량 없이 지난번 무게 그대로(이유 '그대로')
        val r = rx(h, bench)
        assertEquals(60.0, r.loadKg)
        assertNull(r.baseLoadKg)
    }

    // ── 조용한 사용자 ─────────────────────────────────────────────────────────

    /** 피드백 없이 엔진 처방대로만 한 기록: 20 → 22.5 → 25kg 로 두 번 올랐다. */
    private fun quietHistory(lastReps: Int) = Kit.history {
        session("2026-11-01") { ex(bench, 20.0, 16, rx = Kit.rx(20.0, 16, 10, 16)) }
        session("2026-11-04") { ex(bench, 22.5, 10, rx = Kit.rx(22.5, 10, 10, 16, ReasonCode.PROGRESS_LOAD)) }
        session("2026-11-07") { ex(bench, 22.5, 16, rx = Kit.rx(22.5, 16, 10, 16)) }
        session("2026-11-10") { ex(bench, 25.0, 10, rx = Kit.rx(25.0, 10, 10, 15, ReasonCode.PROGRESS_LOAD)) }
        session("2026-12-02") { ex(bench, 25.0, lastReps, rx = Kit.rx(25.0, lastReps, 10, 15)) }
    }

    @Test
    fun `피드백 없이 두 번 올린 뒤에는 범위 끝에서 바로 올리지 않고 확인을 켠다`() {
        val r = rx(quietHistory(15), bench)
        assertEquals(25.0, r.loadKg)
        assertEquals(ReasonCode.PROGRESS_REPS, r.reason.code)
        assertTrue(r.quietCheck)
    }

    @Test
    fun `피드백 없이 두 번 올린 뒤에도 범위 끝 + 4회를 채우면 한 칸 올린다 - 예전 30회까지 같은 무게`() {
        val r = rx(quietHistory(19), bench)
        assertEquals(27.5, r.loadKg)
        assertEquals(ReasonCode.PROGRESS_LOAD, r.reason.code)
    }

    // ── 초보·미성년·고령 보호 ─────────────────────────────────────────────────

    @Test
    fun `초보의 스쿼트 첫 4회는 횟수로 계산해도 15퍼센트 안에서 올린다 - 예전 40 에서 50kg`() {
        val h = Kit.history { session("2026-12-02") { ex(squat, 40.0, 20, rx = Kit.rx(40.0, 10, 10, 14)) } }
        val r = rx(h, squat)
        assertTrue(r.loadKg!! <= 46.0, "${r.loadKg}")
        assertTrue(r.loadKg!! > 40.0, "${r.loadKg}")
    }

    @Test
    fun `14세가 알려 준 벤치 30kg x 3회는 8회 이상 하는 무게로 바꾼다`() {
        val teen = ProfileSnapshot(sex = Sex.FEMALE, age = 14, weightKg = 45.0, heightCm = 158.0, level = Level.BEGINNER, locale = "ko")
        val ww = listOf(WorkingWeight(Kit.id(bench), 30.0, 3, Kit.d("2026-12-03")))
        val r = rx(emptyList(), bench, teen, ww)
        assertTrue(r.targetReps >= 8, "${r.targetReps}")
        assertTrue(r.loadKg!! < 30.0, "${r.loadKg}")
    }

    @Test
    fun `성인은 알려 준 3회 무게를 그대로 쓴다`() {
        val adult = Kit.beginnerMale.copy(level = Level.INTERMEDIATE, goal = Goal.STRENGTH)
        val ww = listOf(WorkingWeight(Kit.id(bench), 80.0, 3, Kit.d("2026-12-03")))
        val r = rx(emptyList(), bench, adult, ww)
        assertEquals(80.0, r.loadKg)
        assertEquals(3, r.targetReps)
    }

    @Test
    fun `65세가 머신 10kg 첫 세트 5회에 힘들었으면 한 칸 내린다 - 예전 10kg x 5회`() {
        val senior = ProfileSnapshot(sex = Sex.FEMALE, age = 65, weightKg = 60.0, heightCm = 158.0, level = Level.BEGINNER, locale = "ko")
        val h = Kit.history {
            session("2026-12-02") { ex(chestPress, 10.0, 5, rx = Kit.rx(10.0, 10, 10, 14), effort = Effort.HARD, repsEach = listOf(5, 5, 4)) }
        }
        val r = rx(h, chestPress, senior)
        assertEquals(5.0, r.loadKg)
        assertTrue(r.targetReps >= 8)
    }

    @Test
    fun `미성년·고령은 기록이 있어도 여유를 한 회 더 둔다`() {
        val senior = Kit.beginnerMale.copy(age = 65)
        val h = Kit.history { steady(this, bench, 30.0, listOf("2026-11-28", "2026-12-01")) }
        assertEquals(3.0, rx(h, bench, senior).rirTarget)
        assertEquals(2.0, rx(h, bench).rirTarget)
    }

    // ── 칸이 큰 장비 ──────────────────────────────────────────────────────────

    @Test
    fun `5kg 핀 머신 10kg 의 힘들었어요 칸은 25퍼센트 한도라 없다 - 쉬웠어요 칸은 있다(13장 5-2)`() {
        // 리뷰는 "최소 한 칸"(4.3)을 요구했지만 13장 5-2 가 25% 한도로 바꿨고, 한 칸(50%)을 주면 시뮬레이터 G2 가 71.1 → 69.8% 로 떨어진다.
        // 앱은 hardKg 가 없어도 첫 세트 확인을 띄운다(exercise_card.dart) — 답 없이 모자랄 때의 자동 낮춤만 건너뛴다.
        val h = Kit.history { steady(this, chestPress, 10.0, listOf("2026-11-28", "2026-12-01"), hi = 14) }
        val r = rx(h, chestPress)
        assertEquals(10.0, r.loadKg)
        assertNull(r.adjust?.hardKg)
        assertNotNull(r.adjust?.easyKg)
    }

    @Test
    fun `최근에 못 채운 칸으로는 범위 끝에서 바로 다시 올리지 않는다 - 5kg 과 10kg 을 오가던 것`() {
        val h = Kit.history {
            session("2026-11-20") { ex(chestPress, 10.0, 4, rx = Kit.rx(10.0, 10, 10, 18, ReasonCode.PROGRESS_LOAD), repsEach = listOf(4, 3, 3)) }
            session("2026-12-02") { ex(chestPress, 5.0, 18, rx = Kit.rx(5.0, 18, 10, 18)) }
        }
        val r = rx(h, chestPress)
        assertEquals(5.0, r.loadKg)
        assertEquals(ReasonCode.PROGRESS_REPS, r.reason.code)
        assertEquals(19, r.targetReps)
    }

    // ── 맨몸 ─────────────────────────────────────────────────────────────────

    @Test
    fun `맨몸 동작이 힘들었고 목표도 못 채웠으면 같은 목표를 되풀이하지 않는다 - 10회 목표에 6회`() {
        val h = Kit.history { session("2026-12-02") { ex(pushup, 0.0, 6, rx = Kit.rx(null, 10, 8, 15), effort = Effort.HARD) } }
        val r = rx(h, pushup)
        assertEquals(8, r.targetReps)
    }

    @Test
    fun `푸시업 템포까지 마치고 다음 단계로 가면 무릎 푸시업으로 돌려보내지 않는다`() {
        val h = Kit.history { session("2026-12-02") { ex(pushup, 0.0, 15, rx = Kit.rx(null, 15, 8, 15, tempo = true)) } }
        val next = rx(h, "close-grip-push-up")
        assertNull(next.swap, "${next.swap}")
        assertEquals(ReasonCode.COLD_START, next.reason.code)
    }

    // ── 보충 ─────────────────────────────────────────────────────────────────

    private val plan = Kit.plan(
        Kit.day(1, "상체 A", "UPPER", "barbell-bench-press", "cable-seated-row", "dumbbell-seated-shoulder-press", "ez-barbell-curl"),
        Kit.day(2, "하체 A", "LOWER", "barbell-full-squat", "barbell-romanian-deadlift", "leg-extension-machine", "plank-on-elbows"),
        Kit.day(3, "상체 B", "UPPER", "dumbbell-incline-bench-press", "cable-pulldown", "lateral-raises-dumbbell", "cable-pushdown"),
        Kit.day(4, "하체 B", "LOWER", "barbell-deadlift", "leg-press-machine-normal-stance", "lying-leg-curl-machine", "seated-calf-machine"),
    )

    private fun Kit.History.upper(date: String, dayNumber: Int, extra: (Kit.History.Session.() -> Unit)? = null) = session(date, day = dayNumber) {
        for (pe in plan.days.first { it.dayNumber == dayNumber }.exercises) {
            val ref = Kit.refs.getValue(pe.exerciseId)
            ex(ref.slug, 20.0, 12)
        }
        extra?.invoke(this)
    }

    private val upperOnly = Kit.history {
        upper("2026-11-14", 1); upper("2026-11-18", 3); upper("2026-11-24", 1); upper("2026-12-01", 3)
    }

    @Test
    fun `어제 보충으로 스쿼트를 했으면 오늘 또 넣지 않는다`() {
        val first = Reco3.session(input(upperOnly, plan = plan, day = "2026-12-04"), 1)
        assertTrue(first.exercises.first().catchUp)
        val h = upperOnly + Kit.history {
            upper("2026-12-04", 1) { ex(squat, 20.0, 10, sets = 2, rx = Kit.rx(20.0, 10, 10, 16, ReasonCode.CATCH_UP)) }
        }
        val next = Reco3.session(input(h, plan = plan, day = "2026-12-05"), 3)
        assertFalse(next.exercises.any { it.catchUp }, next.exercises.joinToString { it.slug })
    }

    @Test
    fun `부상으로 막힌 종목은 보충으로 넣지 않는다`() {
        val blocked = setOf(Kit.id(squat), Kit.id("barbell-romanian-deadlift"), Kit.id("barbell-deadlift"), Kit.id("leg-press-machine-normal-stance"))
        val s = Reco3.session(input(upperOnly, plan = plan, blocked = blocked), 1)
        assertFalse(s.exercises.any { it.exerciseId in blocked }, s.exercises.joinToString { it.slug })
    }

    // ── 플랜을 바꾼 뒤의 Day 번호 ─────────────────────────────────────────────

    @Test
    fun `다른 플랜의 Day 번호는 지금 플랜의 Day 로 치지 않는다`() {
        val ppl = Kit.plan(
            Kit.day(1, "밀기", "PUSH", "barbell-bench-press", "dumbbell-seated-shoulder-press", "cable-pushdown"),
            Kit.day(2, "당기기", "PULL", "cable-pulldown", "cable-seated-row", "ez-barbell-curl"),
            Kit.day(3, "하체", "LEGS", "barbell-full-squat", "barbell-romanian-deadlift", "leg-extension-machine"),
        ).copy(planId = 7)
        // 어제 예전 플랜(id 7)의 Day 3(하체)를 했다 → 새 4일 플랜(id 1)의 Day 3(상체 B)를 한 것이 아니다.
        val h = Kit.history {
            session("2026-12-04", day = 3) {
                for (pe in ppl.days[2].exercises) ex(Kit.refs.getValue(pe.exerciseId).slug, 20.0, 12)
            }
        }.map { it.copy(planId = 7) }
        val c = Reco3.nextDay(input(h, plan = plan))
        assertNotEquals(3, c.lastDoneDayNumber, "${c.lastDoneDayNumber}")
        assertEquals(2, c.lastDoneDayNumber) // 종목이 가장 많이 겹치는 하체 A
    }

    // ── 계열이 두 종목일 때 ───────────────────────────────────────────────────

    @Test
    fun `도르래 머신 한 번 때문에 세 번 한 바벨 벤치가 계열에서 빠지지 않는다`() {
        val inter = Kit.beginnerMale.copy(level = Level.INTERMEDIATE, weightKg = 75.0)
        val barbell = Kit.history {
            for (d in listOf("2026-11-24", "2026-11-27", "2026-11-30")) session(d) { ex(bench, 80.0, 8, rx = Kit.rx(80.0, 8, 8, 10), effort = Effort.OK) }
        }
        val withMachine = barbell + Kit.history { session("2026-12-02", id = 77) { ex(chestPress, 40.0, 10) } }
        val a = rx(barbell, dbBench, inter)
        val b = rx(withMachine, dbBench, inter)
        assertEquals(a.loadKg, b.loadKg, "머신 전 ${a.loadKg} / 후 ${b.loadKg}")
    }

    // ── 같은 날의 "내 무게" ───────────────────────────────────────────────────

    @Test
    fun `아침에 알려 준 내 무게보다 저녁의 실제 운동이 나중 기록이다`() {
        val h = Kit.history {
            session("2026-12-04") { ex(bench, 40.0, 3, rx = Kit.rx(40.0, 10, 10, 12), effort = Effort.HARD, repsEach = listOf(3, 3, 2)) }
        }
        val start = h.first().sessionStartEpochSec!!
        val morning = listOf(WorkingWeight(Kit.id(bench), 40.0, 10, Kit.d("2026-12-04"), savedAtEpochSec = start - 8 * 3600))
        val r = rx(h, bench, ww = morning)
        assertEquals(ReasonCode.TOO_HEAVY_DOWN, r.reason.code)
        assertTrue(r.loadKg!! < 40.0, "${r.loadKg}")
        // 시각을 모르는 예전 입력은 예전처럼 그날 운동 뒤로 본다
        val unknown = listOf(WorkingWeight(Kit.id(bench), 40.0, 10, Kit.d("2026-12-04")))
        assertEquals(40.0, rx(h, bench, ww = unknown).loadKg)
    }

    // ── 없는 칸 추론 ──────────────────────────────────────────────────────────

    @Test
    fun `바벨에서 쉬웠다면서 무게를 한 번 유지했다고 모든 바벨 종목 위 칸이 사라지지 않는다`() {
        val h = Kit.history {
            session("2026-11-30") { ex(bench, 30.0, 14, rx = Kit.rx(30.0, 14, 10, 14), effort = Effort.OK) }
            session("2026-12-02") { ex(squat, 30.0, 10, rx = Kit.rx(32.5, 10, 10, 14, ReasonCode.EASY_UP), effort = Effort.EASY) }
        }
        // 처방받고 쓰지 않은 32.5kg 한 칸은 없는 칸으로 볼 수 있다(13장 5-9). 하지만 그 위 칸은 남아 있어야 한다 —
        // 예전에는 바벨 30kg 위 칸이 모두 지워져 모든 바벨 종목이 '가장 무거운 칸'에 갇혔다.
        val r = rx(h, bench)
        assertNotNull(r.stepUpKg, r.loadSteps.toString())
        assertTrue(r.stepUpKg!! > 30.0, "${r.stepUpKg}")
    }

    // ── 한 손 기준 확인 ───────────────────────────────────────────────────────

    @Test
    fun `덤벨 한 손 칸에 양손 합계로 보이는 무게를 적으면 처방은 존중하되 확인 대상으로 표시한다`() {
        val h = Kit.history {
            steady(this, bench, 40.0, listOf("2026-11-24", "2026-11-27", "2026-11-30"))
            session("2026-12-02") { ex(dbBench, 32.0, 11, rx = Kit.rx(10.0, 10, 10, 12, ReasonCode.TRANSFER)) }
        }
        val view = Reco3.strength(input(h)).first { it.exerciseId == Kit.id(dbBench) }
        assertTrue(view.isOutlier)
        assertEquals(32.0, view.loadKg)
        // 그 기록이 바벨 벤치 환산을 끌어올리지 않는다(계열 계산에서 뺀다)
        val benchAlone = Kit.history { steady(this, bench, 40.0, listOf("2026-11-24", "2026-11-27", "2026-11-30")) }
        val incline = "dumbbell-incline-bench-press"
        assertEquals(rx(benchAlone, incline).loadKg, rx(h, incline).loadKg)
    }

    // ── 카탈로그 ──────────────────────────────────────────────────────────────

    @Test
    fun `원암 케이블 로우는 두 팔 시티드 로우 비율의 절반이다`() {
        val p = Kit.profileOf("single-arm-cable-row-left")
        assertEquals(Family.PULL_H, p.family)
        assertTrue(p.ratio!! < 0.6, "${p.ratio}")
    }

    @Test
    fun `45도 싱글레그 레그프레스는 무게 종목이다`() {
        val p = Kit.profileOf("single-leg-incline-45-degree-leg-press-machine")
        assertTrue(p.weighted, "${p.loadUnit}")
    }

    // ── 빈 봉도 무거울 때 다른 종목으로 ───────────────────────────────────────

    @Test
    fun `파사드가 넘긴 교체로 빈 봉도 무거운 종목을 같은 계열 종목으로 바꿔 처방한다`() {
        val woman = ProfileSnapshot(sex = Sex.FEMALE, age = 30, weightKg = 51.0, heightCm = 160.0, level = Level.NOVICE, locale = "ko")
        val dayPlan = Kit.plan(Kit.day(1, "하체", "LOWER", squat, "leg-extension-machine"))
        val raw = Reco3.session(input(emptyList(), woman, plan = dayPlan), 1)
        assertTrue(raw.exercises.first { it.slug == squat }.belowLadder)
        val goblet = Kit.id("dumbbell-goblet-squat")
        val s = Reco3.session(input(emptyList(), woman, plan = dayPlan), 1, swaps = mapOf(Kit.id(squat) to goblet))
        val sub = s.exercises.first()
        assertEquals(goblet, sub.exerciseId)
        assertEquals(Kit.id(squat), sub.swappedFromExerciseId)
        assertFalse(sub.belowLadder)
        assertTrue(sub.reason.text.contains("빈 봉"), sub.reason.text)
        Kit.assertFeasible(sub)
    }
}
