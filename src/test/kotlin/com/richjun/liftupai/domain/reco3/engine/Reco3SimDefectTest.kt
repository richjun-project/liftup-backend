package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 시뮬레이터(4,200명)가 찾은 결함의 회귀 테스트(DESIGN 13장 5). 테스트 이름 앞의 번호는 결함 번호다.
 */
class Reco3SimDefectTest {
    private val bench = "barbell-bench-press"
    private val squat = "barbell-full-squat"
    private val dbBench = "dumbbell-bench-press"
    private val chestPress = "chest-press-machine"

    private fun rx(today: String, h: List<PerformedSet>, slug: String, plan: PlanSnapshot? = null, profile: ProfileSnapshot = Kit.beginnerMale) =
        Reco3.exercise(Kit.input(today, profile = profile, history = h, plan = plan), Kit.id(slug)).also { Kit.assertFeasible(it) }

    private fun steady(h: Kit.History, slug: String, load: Double, dates: List<String>, lo: Int = 10, hi: Int = 12) {
        for (d in dates) h.session(d) { ex(slug, load, lo, rx = Kit.rx(load, lo, lo, hi), effort = Effort.OK) }
    }

    // ── 1. 이상값을 위쪽만 버리던 것 ─────────────────────────────────────────────

    @Test
    fun `결함1 자기 기록보다 훨씬 가벼운 복사 기록도 버린다 - 바벨 60kg 을 하던 사람에게 4kg 이 붙어도 60kg 근처`() {
        val h = Kit.history {
            steady(this, squat, 60.0, listOf("2026-11-24", "2026-11-27", "2026-11-30"))
            session("2026-12-03") { ex(squat, 4.0, 12) } // 교체하며 복사된 덤벨 무게. 처방 없음.
        }
        val r = rx("2026-12-05", h, squat)
        assertTrue(r.loadKg!! >= 55.0, "${r.loadKg}")
        assertFalse(r.loadSteps.contains(4.0), "${r.loadSteps}")
    }

    @Test
    fun `결함1 장비 최소 칸보다 가벼운 복사 무게는 칸으로 배우지 않는다 - 바벨 4kg 은 처방되지 않는다`() {
        val h = Kit.history { session("2026-12-03") { ex(squat, 4.0, 12) } }
        val r = rx("2026-12-05", h, squat)
        assertTrue(r.loadSteps.all { it >= 20.0 }, "${r.loadSteps}")
        assertTrue(r.loadKg!! >= 20.0)
    }

    @Test
    fun `결함1 처방을 보고 스스로 낮춘 가벼운 무게는 진짜 칸이다`() {
        val h = Kit.history { session("2026-12-03") { ex("ez-bar-biceps-curl-normal-grip", 7.5, 12, rx = Kit.rx(10.0, 10, 10, 12), effort = Effort.OK) } }
        val r = rx("2026-12-05", h, "ez-bar-biceps-curl-normal-grip")
        assertEquals(7.5, r.loadKg)
    }

    // ── 2. 무거운 복사 기록이 계열 근거 없이 남던 것 ──────────────────────────────

    @Test
    fun `결함2 계열 기록이 없어도 표의 4배를 넘는 첫 기록은 버린다 - 덤벨 런지 한 손 115kg`() {
        val h = Kit.history { session("2026-12-03") { ex("dumbbell-lunge", 115.0, 10) } }
        val r = rx("2026-12-05", h, "dumbbell-lunge")
        assertTrue(r.loadKg!! <= 20.0, "${r.loadKg}")
        assertEquals(ReasonCode.TOO_HEAVY_DOWN, r.reason.code)
        assertEquals("unverified", r.reason.params["variant"])
        assertTrue(Reco3.strength(Kit.input("2026-12-05", history = h)).first { it.exerciseId == Kit.id("dumbbell-lunge") }.isOutlier)
    }

    @Test
    fun `결함2 플랜에 없는 종목이 플랜 종목 자리에 같은 숫자로 적혀 있으면 복사로 본다`() {
        val plan = Kit.plan(Kit.day(1, "가슴", "PUSH", bench, "barbell-seated-overhead-press"))
        val h = Kit.history {
            steady(this, bench, 50.0, listOf("2026-11-26", "2026-11-29"))
            // 벤치 자리를 덤벨 벤치로 교체: 처방 없이 50kg × 10 이 세 세트 그대로 복사됨. 플랜의 벤치는 이 세션에 없다.
            session("2026-12-02", day = 1) {
                ex(dbBench, 50.0, 10)
                ex("barbell-seated-overhead-press", 25.0, 10, rx = Kit.rx(25.0, 10, 10, 12), effort = Effort.OK)
            }
        }
        val r = rx("2026-12-05", h, dbBench, plan)
        assertTrue(r.loadKg!! <= 20.0, "${r.loadKg}")
        assertEquals(ReasonCode.TOO_HEAVY_DOWN, r.reason.code)
    }

    @Test
    fun `결함2 버린 기록보다 가벼워진 까닭을 허용된 사유로 말한다(G5)`() {
        val h = Kit.history { session("2026-12-03") { ex("dumbbell-lunge", 115.0, 10) } }
        val r = rx("2026-12-05", h, "dumbbell-lunge")
        assertTrue(r.reason.text.contains("115kg"), r.reason.text)
        val en = rx("2026-12-05", h, "dumbbell-lunge", profile = Kit.beginnerMale.copy(locale = "en"))
        assertTrue(en.reason.text.contains("115"), en.reason.text)
    }

    @Test
    fun `결함2 버린 복사 기록은 처방을 조금도 바꾸지 않는다 - 계열을 최근에 했다는 근거로도 쓰지 않는다`() {
        val plan = Kit.plan(Kit.day(1, "가슴", "PUSH", bench, "barbell-seated-overhead-press"))
        fun history(withCopy: Boolean) = Kit.history {
            steady(this, bench, 50.0, listOf("2026-08-20", "2026-08-23")) // 가슴 계열은 석 달 넘게 쉼
            session("2026-12-02", day = 1) {
                if (withCopy) ex(dbBench, 50.0, 10)
                ex("barbell-seated-overhead-press", 25.0, 10, rx = Kit.rx(25.0, 10, 10, 12), effort = Effort.OK)
            }
        }
        val with = rx("2026-12-05", history(true), dbBench, plan)
        val without = rx("2026-12-05", history(false), dbBench, plan)
        assertEquals(without.loadKg, with.loadKg)
        assertEquals(without.targetReps, with.targetReps)
        assertEquals(without.sets, with.sets)
    }

    // ── 3. 쉬고 온 감량 위에 정체 감량이 겹치던 것 ────────────────────────────────

    @Test
    fun `결함3 쉬고 와서 낮춘 무게로 한 세션 뒤에는 정체 감량을 하지 않는다`() {
        val h = Kit.history {
            for (d in listOf("2026-10-01", "2026-10-04", "2026-10-07")) session(d) { ex(bench, 50.0, 8, rx = Kit.rx(50.0, 10, 10, 12), effort = Effort.OK, repsEach = listOf(8, 8, 7)) }
            session("2026-12-03") { ex(bench, 45.0, 10, rx = Kit.rx(45.0, 10, 10, 12, ReasonCode.RETURN_AFTER_BREAK, base = 50.0), effort = Effort.OK) }
        }
        val r = rx("2026-12-05", h, bench)
        assertNotEquals(ReasonCode.STALL_RESET, r.reason.code)
        assertTrue(r.loadKg!! >= 45.0, "${r.loadKg}")
    }

    @Test
    fun `결함3 정체는 첫 세트가 세 번 연속 모자랄 때만 - 마지막 세트만 처지는 것은 정체가 아니다`() {
        val fade = Kit.history {
            for (d in listOf("2026-11-26", "2026-11-29", "2026-12-02")) session(d) { ex(bench, 50.0, 10, rx = Kit.rx(50.0, 10, 10, 12), effort = Effort.OK, repsEach = listOf(10, 9, 8)) }
        }
        assertNotEquals(ReasonCode.STALL_RESET, rx("2026-12-05", fade, bench).reason.code)
        assertEquals(50.0, rx("2026-12-05", fade, bench).loadKg)
    }

    // ── 4. 무게를 그대로 두고 "쉬고 왔다"고 말하던 것 ─────────────────────────────

    @Test
    fun `결함4 칸이 커서 낮출 수 없으면 쉬고 온 감량이라고 말하지 않는다`() {
        val h = Kit.history { session("2026-11-01") { ex(chestPress, 10.0, 10, rx = Kit.rx(10.0, 10, 10, 14), effort = Effort.OK) } }
        val r = rx("2026-11-21", h, chestPress) // 20일: 5% → 9.5kg, 칸은 5kg/10kg
        assertEquals(10.0, r.loadKg)
        assertNull(r.baseLoadKg) // 낮춘 처방이 아니다 → 다음 세션에 "원래 무게로 복귀"를 하지 않는다
        assertEquals("same", r.reason.params["variant"])
        assertEquals("0", r.reason.params["pct"])
        assertTrue(r.reason.text.contains("그대로"), r.reason.text)
        assertFalse(r.reason.text.contains("낮"), r.reason.text)
    }

    @Test
    fun `결함4 낮춘 무게는 목표 감량의 5퍼센트포인트 안쪽 칸을 고른다`() {
        val ladder = Ladder(Load.baseSteps(LadderKind.BARBELL))
        assertEquals(55.0, Load.snapReturn(ladder, 54.0, 60.0))
        assertEquals(52.5, Load.snapReturn(ladder, 51.5, 60.0))
        assertEquals(60.0, Load.snapReturn(Ladder(listOf(60.0)), 54.0, 60.0)) // 아래 칸이 없으면 그대로
        val stack = Ladder(Load.baseSteps(LadderKind.STACK))
        assertEquals(20.0, Load.snapReturn(stack, 18.0, 20.0)) // 15kg 은 −25% — 목표 −10% 에서 원래 무게보다 멀다
        assertEquals(35.0, Load.snapReturn(stack, 34.0, 40.0))
    }

    // ── 5. 한 세션에 같은 종목이 두 번 있으면 순서에 따라 답이 달라지던 것 ─────────

    @Test
    fun `결함5 같은 종목이 한 세션에 두 번 있어도 기록 순서와 무관하게 같은 처방`() {
        val h = Kit.history {
            steady(this, bench, 40.0, listOf("2026-11-26", "2026-11-29"))
            session("2026-12-02") {
                ex(bench, 40.0, 10, rx = Kit.rx(40.0, 10, 10, 12), effort = Effort.OK)
                ex(squat, 50.0, 10, rx = Kit.rx(50.0, 10, 10, 12), effort = Effort.OK)
                ex(bench, 45.0, 6, rx = Kit.rx(40.0, 10, 10, 12), effort = Effort.HARD) // 끝나고 다시 추가한 벤치(세트 번호가 1부터 다시)
            }
        }
        val base = rx("2026-12-05", h, bench)
        val rnd = java.util.Random(7)
        repeat(20) {
            val shuffled = h.shuffled(rnd)
            val r = rx("2026-12-05", shuffled, bench)
            assertEquals(base.loadKg, r.loadKg)
            assertEquals(base.targetReps, r.targetReps)
            assertEquals(base.reason.code, r.reason.code)
        }
    }

    // ── 6. 가짜 탭 판정이 설계(2.2)보다 느슨하던 것 ──────────────────────────────

    private fun retime(h: List<PerformedSet>, sessionId: Long, slug: String, gap: Long, startAfter: Long = 600): List<PerformedSet> {
        var i = 0
        return h.map { s ->
            if (s.sessionId != sessionId || s.exerciseId != Kit.id(slug)) s
            else s.copy(completedAtEpochSec = s.sessionStartEpochSec!! + startAfter + gap * i++)
        }
    }

    @Test
    fun `결함6 10초 이하 간격으로 세 세트 이상 찍으면 근거에서 뺀다 - 8초 간격`() {
        val h = Kit.history {
            steady(this, bench, 30.0, listOf("2026-11-26", "2026-11-29"))
            session("2026-12-02", id = 9) {
                ex(squat, 40.0, 10, rx = Kit.rx(40.0, 10, 10, 12), effort = Effort.OK)
                ex(bench, 80.0, 10)
            }
        }
        val r = rx("2026-12-05", retime(h, 9, bench, gap = 8), bench)
        assertTrue(r.loadKg!! <= 32.5, "${r.loadKg}")
        // 11초 간격이면 탭이 아니다(대신 자기 기록의 1.6배 밖이라 확인 대상).
        val real = retime(h, 9, bench, gap = 60)
        assertTrue(Reco3.strength(Kit.input("2026-12-05", history = real)).first { it.exerciseId == Kit.id(bench) }.loadKg > 0)
    }

    @Test
    fun `결함6 두 세트만 빨리 찍은 것은 탭으로 보지 않는다`() {
        val h = Kit.history {
            session("2026-12-02", id = 9) { ex(bench, 30.0, 10, sets = 2, rx = Kit.rx(30.0, 10, 10, 12), effort = Effort.OK) }
        }
        val r = rx("2026-12-05", retime(h, 9, bench, gap = 5), bench)
        assertNotEquals(ReasonCode.COLD_START, r.reason.code)
        assertEquals(30.0, r.loadKg)
    }

    @Test
    fun `결함6 운동을 다 하고 끝에 몰아서 체크한 세션은 버리지 않는다(약한 근거)`() {
        val h = Kit.history {
            session("2026-12-02") {
                ex(bench, 30.0, 10, rx = Kit.rx(30.0, 10, 10, 12), batch = true)
                ex(squat, 40.0, 10, rx = Kit.rx(40.0, 10, 10, 12), batch = true)
            }
        }
        val r = rx("2026-12-05", h, bench)
        assertNotEquals(ReasonCode.COLD_START, r.reason.code)
        assertEquals(30.0, r.loadKg)
    }

    // ── 7. 낮춘 무게에서 올린다면서 오히려 내리던 것(파운드 원판) ──────────────────

    @Test
    fun `결함7 쉬고 와서 낮춘 무게를 다 채운 뒤에는 방금 든 무게보다 내려가지 않는다 - 파운드 칸`() {
        val h = Kit.history {
            for (d in listOf("2026-10-20", "2026-10-23")) session(d) { ex(bench, 29.5, 10, rx = Kit.rx(30.0, 10, 10, 12), effort = Effort.OK) }
            session("2026-12-03") { ex(bench, 27.2, 10, rx = Kit.rx(27.5, 10, 10, 12, ReasonCode.RETURN_AFTER_BREAK, base = 29.5), effort = Effort.OK) }
        }
        val r = rx("2026-12-05", h, bench)
        assertTrue(r.loadKg!! >= 27.2, "${r.loadKg}")
        assertTrue(r.loadKg!! <= 29.5, "${r.loadKg}")
        assertTrue(r.reason.code == ReasonCode.RETURN_UP || r.reason.code == ReasonCode.EASY_UP, "${r.reason.code}")
    }

    // ── 9. 처방한 칸이 헬스장에 없으면 진행이 멈추던 것 ───────────────────────────

    @Test
    fun `결함9 처방한 칸을 사용자가 옆 무게로 바꿔 들면 그 칸은 없는 칸으로 보고 다시 처방하지 않는다`() {
        val h = Kit.history {
            session("2026-11-26") { ex(bench, 27.0, 10, rx = Kit.rx(27.5, 10, 10, 12), effort = Effort.OK) }
            session("2026-11-29") { ex(bench, 27.0, 11, rx = Kit.rx(27.5, 11, 10, 12), effort = Effort.OK) }
            session("2026-12-02") { ex(bench, 27.0, 12, rx = Kit.rx(27.5, 12, 10, 12), effort = Effort.OK) }
        }
        val r = rx("2026-12-05", h, bench)
        assertFalse(r.loadSteps.contains(27.5), "${r.loadSteps}")
        assertNotEquals(27.5, r.loadKg)
        assertTrue(r.loadKg!! >= 27.0, "${r.loadKg}")
    }

    @Test
    fun `결함9 한 번도 써 보지 않은 윗칸으로 올렸다가 두 번 되돌아오면 그 위 칸을 처방하지 않는다 - 집 덤벨 최대 10kg`() {
        val curl = "dumbbell-curls"
        val h = Kit.history {
            session("2026-11-23") { ex(curl, 10.0, 12, rx = Kit.rx(10.0, 12, 10, 12), effort = Effort.OK) }
            session("2026-11-26") { ex(curl, 10.0, 12, rx = Kit.rx(12.0, 10, 10, 12), effort = Effort.OK) }
            session("2026-11-29") { ex(curl, 10.0, 13, rx = Kit.rx(12.0, 10, 10, 12), effort = Effort.OK) }
            session("2026-12-02") { ex(curl, 10.0, 14, rx = Kit.rx(12.0, 10, 10, 12), effort = Effort.OK) }
        }
        val r = rx("2026-12-05", h, curl)
        assertEquals(10.0, r.loadKg)
        assertTrue(r.loadSteps.none { it > 10.0 }, "${r.loadSteps}")
        assertTrue(r.targetReps >= 14, "${r.targetReps}")
    }

    // ── 10. 칸이 큰 머신에서 "10% 낮춘다"가 절반이 되던 것 ────────────────────────

    @Test
    fun `결함10 아래 칸이 25퍼센트 넘게 가벼우면 무게를 지키고 횟수를 낮춘다 - 핀 머신 10kg 에서 5kg 으로 가지 않는다`() {
        val h = Kit.history {
            session("2026-12-02") { ex(chestPress, 10.0, 7, rx = Kit.rx(10.0, 10, 10, 14), effort = Effort.HARD, repsEach = listOf(7, 6, 6)) }
        }
        val r = rx("2026-12-05", h, chestPress)
        assertEquals(10.0, r.loadKg)
        assertTrue(r.targetReps < 10, "${r.targetReps}")
        assertEquals(ReasonCode.TOO_HEAVY_DOWN, r.reason.code)
    }

    @Test
    fun `결함10 낮출 때는 한 번에 25퍼센트를 넘지 않는다`() {
        val h = Kit.history {
            session("2026-12-02") { ex(bench, 60.0, 3, rx = Kit.rx(60.0, 10, 10, 12), effort = Effort.HARD, repsEach = listOf(1, 1, 1)) }
        }
        val r = rx("2026-12-05", h, bench)
        assertEquals(ReasonCode.TOO_HEAVY_DOWN, r.reason.code)
        assertEquals(45.0, r.loadKg)
    }

    // ── 첫 무게와 맞춰 가는 속도(G1·G2·G4) ──────────────────────────────────────

    @Test
    fun `첫 처방은 표로 계산한 무게보다 가볍고, 첫 세트가 쉬웠다면 계산한 무게까지 그 자리에서 올린다`() {
        val p = ProfileSnapshot(Sex.MALE, 30, 80.0, 178.0, Level.INTERMEDIATE)
        val r = rx("2026-12-05", emptyList(), bench, profile = p)
        assertTrue(r.askFirstSet)
        assertTrue(r.adjust!!.easyKg!! >= r.loadKg!! * 1.3, "${r.loadKg} ${r.adjust}")
        assertTrue(r.adjust!!.easyKg!! <= r.loadKg!! * 2.0 + 0.01, "${r.loadKg} ${r.adjust}") // 13장 7-1
    }

    @Test
    fun `피드백 없이 목표만 채운 기록으로는 횟수 범위 끝에서 한 칸씩만 올린다(G4)`() {
        val mid = Kit.history { session("2026-12-02") { ex(bench, 30.0, 12, rx = Kit.rx(30.0, 12, 10, 14)) } }
        assertEquals(30.0, rx("2026-12-05", mid, bench).loadKg)
        assertEquals(13, rx("2026-12-05", mid, bench).targetReps)
        val top = Kit.history { session("2026-12-02") { ex(bench, 30.0, 14, rx = Kit.rx(30.0, 14, 10, 14)) } }
        assertEquals(32.5, rx("2026-12-05", top, bench).loadKg)
    }

    // ── 3라운드(13장 7): 찾는 중 올림 ───────────────────────────────────────────

    @Test
    fun `3R 찾는 중에는 칸이 커도 횟수만 늘리지 않는다 - 레그컬 5kg 17회 쉬움이면 20회가 아니라 무게를 올린다`() {
        // u13(시드 20261205): 5kg x 12 처방에 17회 두 세트 + 쉬웠어요 → 다음 칸 10kg 가 2배라 '횟수만'(20회)이던 것.
        val curl = "lying-leg-curl-machine"
        val h = Kit.history {
            session("2026-12-01") { ex(curl, 5.0, 17, sets = 2, rx = Kit.rx(5.0, 12, 12, 20), effort = Effort.EASY, first = Effort.OK) }
        }
        val r = rx("2026-12-04", h, curl)
        assertEquals(ReasonCode.EASY_UP, r.reason.code, "${r.loadKg} x ${r.targetReps} ${r.reason}")
        assertTrue(r.loadKg!! > 5.0, "${r.loadKg}")
    }

    @Test
    fun `3R 표 계산값에 한참 못 미친 가벼운 첫 무게가 쉬웠으면 한 번에 계산값 쪽으로 - 10퍼센트 한 칸이 아니다`() {
        val ext = "leg-extension-machine"
        val first = rx("2026-12-01", emptyList(), ext)
        val start = first.loadKg!!
        val h = Kit.history {
            session("2026-12-01") { ex(ext, start, first.targetReps, sets = 2, rx = Kit.rx(start, first.targetReps, first.repLo, first.repHi), effort = Effort.EASY, first = Effort.OK) }
        }
        val r = rx("2026-12-04", h, ext)
        assertEquals(ReasonCode.EASY_UP, r.reason.code)
        assertTrue(r.loadKg!! >= start * 1.35, "$start → ${r.loadKg}")
        // 첫 세트 확인의 '쉬웠어요'도 그 자리에서 계산값 쪽으로(최대 2배)
        assertTrue(first.adjust!!.easyKg!! >= start * 1.35 && first.adjust!!.easyKg!! <= start * 2.0 + 0.01, "${first.adjust}")
    }

    @Test
    fun `3R 계산값의 74~80퍼센트에서 쉬웠어도 다음 처방은 계산값을 넘지 않는다 - Gemini 리뷰`() {
        // 예전: '쉬웠다' 한 번 farBelow 비율이 max(1.35, prior/load) 라 prior/load 가 1.25~1.35 이면 prior 를 넘었다(80kg → 82.5kg).
        val strong = ProfileSnapshot(sex = Sex.MALE, age = 30, weightKg = 100.0, heightCm = 182.0, level = Level.EXPERT, goal = Goal.GENERAL, locale = "ko")
        val cold = rx("2026-12-01", emptyList(), bench, profile = strong)
        val lo = cold.repLo
        val prior = cold.estE1rm!! / (1 + (lo + 4.0) / 30.0)
        val steps = cold.loadSteps.ifEmpty { listOf(cold.loadKg!!) }
        val load = (generateSequence(20.0) { it + 2.5 }.takeWhile { it < prior * 0.80 }.lastOrNull() ?: steps.first())
        val h = Kit.history {
            session("2026-12-02") { ex(bench, load, lo, rx = Kit.rx(load, lo, lo, lo + 6), effort = Effort.EASY, first = Effort.OK) }
        }
        val r = rx("2026-12-05", h, bench, profile = strong)
        assertEquals(ReasonCode.EASY_UP, r.reason.code, "$load → ${r.loadKg} prior=$prior")
        assertTrue(r.loadKg!! > load && r.loadKg!! <= prior + 0.01, "$load → ${r.loadKg} prior=$prior")
    }

    // ── 2라운드(13장 6) ─────────────────────────────────────────────────────────

    @Test
    fun `2R 잘못 누른 힘듦 한 번은 그 뒤 그 무게를 쉽게 해내면 지워진다 - 큰 걸음이 다시 열린다`() {
        val h = Kit.history {
            session("2026-11-29") { ex(bench, 40.0, 10, rx = Kit.rx(40.0, 10, 10, 12), effort = Effort.HARD) }
            session("2026-12-02") { ex(bench, 40.0, 10, rx = Kit.rx(40.0, 10, 10, 12), effort = Effort.EASY, first = Effort.EASY) }
        }
        val r = rx("2026-12-05", h, bench, profile = Kit.beginnerMale.copy(level = Level.INTERMEDIATE, weightKg = 80.0))
        assertEquals(ReasonCode.EASY_UP, r.reason.code)
        assertTrue(r.loadKg!! >= 50.0, "${r.loadKg}") // 한 칸(42.5)이 아니라 35% 안의 큰 걸음
        assertTrue(r.askFirstSet)
    }

    @Test
    fun `2R 이 근처에서 적당·힘듦이 두 번 넘게 나왔으면 쉬움이 이어져도 한 걸음씩만 올린다`() {
        // u348: 45kg 에서 힘듦·적당이 여러 번 → 쉬움 두 번에 47.5 → 62.5kg 으로 뛰었다가 실패하던 것.
        val h = Kit.history {
            session("2026-11-20") { ex(squat, 45.0, 10, rx = Kit.rx(45.0, 10, 10, 12), effort = Effort.HARD) }
            session("2026-11-23") { ex(squat, 45.0, 10, rx = Kit.rx(45.0, 10, 10, 12), effort = Effort.OK) }
            session("2026-11-26") { ex(squat, 45.0, 12, rx = Kit.rx(45.0, 12, 10, 12), effort = Effort.EASY) }
            session("2026-11-29") { ex(squat, 47.5, 10, rx = Kit.rx(47.5, 10, 10, 12), effort = Effort.EASY) }
        }
        val r = rx("2026-12-02", h, squat, profile = Kit.beginnerMale.copy(level = Level.INTERMEDIATE))
        assertEquals(ReasonCode.EASY_UP, r.reason.code)
        assertTrue(r.loadKg!! <= 52.5, "${r.loadKg}")
        assertTrue(r.loadKg!! > 47.5, "${r.loadKg}")
    }

    @Test
    fun `2R 같은 세션에서 된 무게와 안 된 무게가 있으면 그 사이로 처방한다 - 완료 못 한 세트도 본다`() {
        val failed = Kit.history {
            session("2026-12-02") {
                ex(bench, 40.0, 10, sets = 1, rx = Kit.rx(40.0, 10, 10, 12), first = Effort.EASY, effort = Effort.HARD)
                ex(bench, 55.0, 4, sets = 1, rx = Kit.rx(40.0, 10, 10, 12), first = Effort.EASY, effort = Effort.HARD)
            }
        }
        // 한 세트씩이면 나중 무게(55kg × 4회)가 기준 → 너무 무거움: 쉬웠던 40 과 못 든 55 의 가운데부터.
        val a = rx("2026-12-05", failed, bench)
        assertEquals(47.5, a.loadKg)
        val unfinished = Kit.history {
            session("2026-12-02") {
                ex(bench, 40.0, 10, sets = 1, rx = Kit.rx(40.0, 10, 10, 12), first = Effort.EASY, effort = Effort.HARD)
                ex(bench, 55.0, 0, sets = 2, completed = false, rx = Kit.rx(40.0, 10, 10, 12), first = Effort.EASY, effort = Effort.HARD)
            }
        }
        // 올린 무게를 끝내지 못했다(완료 표시 없음): 40kg 은 됐고 55kg 은 안 됐다 → 47.5kg. 종목 끝의 "힘들었다"는 55kg 에 대한 말이다.
        val b = rx("2026-12-05", unfinished, bench)
        assertEquals(47.5, b.loadKg)
        assertEquals(ReasonCode.EASY_UP, b.reason.code)
        assertEquals("between", b.reason.params["variant"])
        assertTrue(b.reason.text.contains("40kg") && b.reason.text.contains("47.5kg"), b.reason.text)
    }

    @Test
    fun `2R 첫 세트가 힘들어 낮췄는데 낮춘 무게가 쉬웠으면 적어도 원래 처방 무게로 돌아간다`() {
        val h = Kit.history {
            session("2026-12-02") {
                ex(bench, 40.0, 10, sets = 1, rx = Kit.rx(40.0, 10, 10, 12), first = Effort.HARD, effort = Effort.EASY)
                ex(bench, 35.0, 10, sets = 2, rx = Kit.rx(40.0, 10, 10, 12), first = Effort.HARD, effort = Effort.EASY)
            }
        }
        val r = rx("2026-12-05", h, bench)
        assertEquals(40.0, r.loadKg)
        assertEquals(ReasonCode.EASY_UP, r.reason.code)
    }

    @Test
    fun `2R 계열 기록이 한 번뿐이면 환산 처방을 더 가볍게 낸다 - 기록이 쌓이면 환산 할인 10퍼센트에 가까워진다`() {
        fun history(n: Int) = Kit.history {
            for (d in listOf("2026-11-26", "2026-11-29", "2026-12-02").takeLast(n)) session(d) { ex(bench, 60.0, 10, rx = Kit.rx(60.0, 10, 10, 12), effort = Effort.OK) }
        }
        val one = rx("2026-12-05", history(1), dbBench)
        val three = rx("2026-12-05", history(3), dbBench)
        assertEquals(ReasonCode.TRANSFER, one.reason.code)
        assertTrue(one.loadKg!! < three.loadKg!!, "${one.loadKg} ${three.loadKg}")
        assertTrue(one.loadKg!! > rx("2026-12-05", emptyList(), dbBench).loadKg!!, "${one.loadKg}")
        // 추정 근력 자체는 할인과 무관하다(G8: 기록 없는 종목 사이의 환산은 그대로 일치).
        assertTrue(one.estE1rm!! > 0 && three.estE1rm!! >= one.estE1rm!!)
    }

    @Test
    fun `2R 쉬웠다고 하면서도 더 무거운 처방을 따르지 않았으면 한 번으로 그 위 칸을 뺀다`() {
        val curl = "dumbbell-curls"
        val h = Kit.history {
            session("2026-11-29") { ex(curl, 10.0, 12, rx = Kit.rx(10.0, 12, 10, 12), effort = Effort.EASY) }
            session("2026-12-02") { ex(curl, 10.0, 12, rx = Kit.rx(12.0, 10, 10, 12), effort = Effort.EASY) }
        }
        val r = rx("2026-12-05", h, curl)
        assertEquals(10.0, r.loadKg)
        assertTrue(r.loadSteps.none { it > 10.0 }, "${r.loadSteps}")
        assertTrue(r.targetReps > 12, "${r.targetReps}")
    }

    @Test
    fun `2R G6 완료 표시 없이 피드백만 남긴 날도 그 계열을 한 날이다 - 낮춘 무게를 오랜만이라며 또 낮추지 않는다`() {
        // u2610: 50 → 47.5(쉬고 옴)로 마친 뒤, 다음 세션은 세트를 완료 표시 없이 하고 "힘들었어요"만 남겼다.
        // 그날을 안 세면 쉰 기간이 65일로 보여 50kg 의 85% = 42.5kg 을 낸다(낮춘 47.5kg 보다 또 낮음).
        fun history(withUnticked: Boolean) = Kit.history {
            session("2026-09-01") { ex(bench, 50.0, 10, rx = Kit.rx(50.0, 10, 10, 12), effort = Effort.OK) }
            session("2026-10-01") { ex(bench, 47.5, 10, rx = Kit.rx(47.5, 10, 10, 12, ReasonCode.RETURN_AFTER_BREAK, base = 50.0), effort = Effort.OK) }
            if (withUnticked) session("2026-11-25") { ex(bench, 50.0, 10, completed = false, rx = Kit.rx(50.0, 10, 10, 12, ReasonCode.RETURN_UP), effort = Effort.HARD) }
        }
        val r = rx("2026-12-05", history(true), bench)
        assertTrue(r.loadKg!! >= 47.5, "${r.loadKg}")
        val away = rx("2026-12-05", history(false), bench) // 정말 65일을 쉰 사람은 설계대로 15% 낮춘다
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, away.reason.code)
        assertEquals(42.5, away.loadKg)
        assertEquals(50.0, away.baseLoadKg) // 낮춘 47.5 가 아니라 원래 50 에서 계산한다
    }

    @Test
    fun `2R G6 13일 안에 이미 낸 감량 처방보다 더 낮추지 않는다 - 완료 표시 없이 지나간 세션`() {
        // u2610: 47.5kg(원래 50)을 받은 세션에서 아무것도 완료 표시하지 않았다. 12일 뒤 쉰 기간이 길어졌다며 45kg 을 내던 것.
        fun history(daysAgoIssued: String?) = Kit.history {
            session("2026-10-20") { ex(bench, 50.0, 10, rx = Kit.rx(50.0, 10, 10, 12), effort = Effort.OK) }
            if (daysAgoIssued != null) session(daysAgoIssued) {
                ex(bench, 47.5, 10, completed = false, rx = Kit.rx(47.5, 10, 10, 12, ReasonCode.RETURN_AFTER_BREAK, base = 50.0))
            }
        }
        val plain = rx("2026-12-01", history(null), bench) // 42일: 10% → 45kg
        assertEquals(45.0, plain.loadKg)
        val reissued = rx("2026-12-01", history("2026-11-19"), bench) // 12일 전에 47.5kg 을 이미 냈다
        assertEquals(47.5, reissued.loadKg)
        assertEquals(50.0, reissued.baseLoadKg)
        assertEquals(ReasonCode.RETURN_AFTER_BREAK, reissued.reason.code)
        val old = rx("2026-12-01", history("2026-11-10"), bench) // 21일 전이면 달력대로
        assertEquals(45.0, old.loadKg)
    }
}
