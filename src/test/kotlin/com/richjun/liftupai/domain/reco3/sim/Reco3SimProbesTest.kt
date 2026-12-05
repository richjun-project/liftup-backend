package com.richjun.liftupai.domain.reco3.sim

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.richjun.liftupai.domain.reco3.engine.Effort
import com.richjun.liftupai.domain.reco3.engine.EngineInput
import com.richjun.liftupai.domain.reco3.engine.ExerciseRx
import com.richjun.liftupai.domain.reco3.engine.IssuedRx
import com.richjun.liftupai.domain.reco3.engine.Kit
import com.richjun.liftupai.domain.reco3.engine.Level
import com.richjun.liftupai.domain.reco3.engine.PerformedSet
import com.richjun.liftupai.domain.reco3.engine.ProfileSnapshot
import com.richjun.liftupai.domain.reco3.engine.ReasonCode
import com.richjun.liftupai.domain.reco3.engine.Reco3
import com.richjun.liftupai.domain.reco3.engine.Sex
import com.richjun.liftupai.domain.reco3.engine.TrainingContext
import org.junit.jupiter.api.Test
import java.io.File
import java.time.LocalDate

/**
 * 시뮬레이터에서 찾은 엔진 결함 후보의 최소 재현. 판정(assert) 없이 입력 요약과 엔진 출력만 build/reco3/sim-probes.json 에 적는다.
 * 엔진은 고치지 않는다 — 드라이버가 판단할 재료.
 */
class Reco3SimProbesTest {

    private val profile = ProfileSnapshot(sex = Sex.MALE, age = 30, weightKg = 75.0, heightCm = 175.0, level = Level.BEGINNER, locale = "ko")
    private val ctx = TrainingContext(weeklyDays = 3, sessionMinutes = 60)
    private val out = LinkedHashMap<String, Any?>()

    /** 세션 하나: 시작 18:00, 세트는 [gap]초 간격으로 완료(기본 150초). */
    private class S(val sid: Long, val date: LocalDate, val gap: Long = 150, val startOffset: Long = 120) {
        val start = date.toEpochDay() * 86400 + 18 * 3600
        var clock = start + startOffset
        val sets = ArrayList<PerformedSet>()
        fun ex(slug: String, vararg loadReps: Pair<Double, Int>, rx: IssuedRx? = null, effort: Effort? = null, first: Effort? = null, gapSec: Long = gap) {
            for ((i, lr) in loadReps.withIndex()) {
                clock += gapSec
                sets += PerformedSet(sid, Kit.id(slug), date, i + 1, lr.first, lr.second, true, clock, start, rx = rx, effort = effort, firstSetEffort = first)
            }
        }
    }

    private fun d(s: String) = LocalDate.parse(s)
    private fun rx(load: Double, target: Int, lo: Int = 10, hi: Int = 12, code: ReasonCode = ReasonCode.PROGRESS_REPS, base: Double? = null) =
        IssuedRx(loadKg = load, targetReps = target, repLo = lo, repHi = hi, reasonCode = code, baseLoadKg = base)
    private fun input(today: String, vararg ss: S) =
        EngineInput(today = d(today), profile = profile, context = ctx, history = ss.flatMap { it.sets }, catalog = Kit.catalog, exercises = Kit.refs)
    private fun show(x: ExerciseRx) = linkedMapOf("slug" to x.slug, "load_kg" to x.loadKg, "target_reps" to x.targetReps, "sets" to x.sets,
        "reason" to x.reason.code.name, "base_load_kg" to x.baseLoadKg, "est_e1rm" to x.estE1rm, "below_ladder" to x.belowLadder)

    @Test
    fun `engine defect probes`() {
        // P1: 처방대로 바벨 벤치 30kg 을 해 오다가, 구버전 앱 교체 복사로 "바벨 벤치 10kg×12"(처방·피드백 없음)가 한 번 남음.
        //     설계 13.2: 처방 없는 기록이 계열 환산의 1.6배 밖이면 버림. 엔진 Evidence.markOutliers 2) 는 "위쪽만 버린다".
        run {
            val a = S(1, d("2026-03-02")).apply { ex("barbell-bench-press", 30.0 to 10, 30.0 to 10, 30.0 to 10, rx = rx(30.0, 10), effort = Effort.OK) }
            val b = S(2, d("2026-03-05")).apply { ex("barbell-bench-press", 30.0 to 11, 30.0 to 11, 30.0 to 11, rx = rx(30.0, 11), effort = Effort.OK) }
            val c = S(3, d("2026-03-09")).apply { ex("barbell-bench-press", 10.0 to 12, 10.0 to 12, 10.0 to 12) }
            out["P1_low_copy_kept"] = linkedMapOf(
                "history" to "bench 30x10 (rx, OK) 03-02, 30x11 (rx, OK) 03-05, 10x12x3 (no rx, no effort) 03-09",
                "without_copy" to show(Reco3.exercise(input("2026-03-12", a, b), Kit.id("barbell-bench-press"))),
                "with_copy" to show(Reco3.exercise(input("2026-03-12", a, b, c), Kit.id("barbell-bench-press"))),
                "expected_by_design" to "13.2 에 따라 10kg 세트를 버리고 30kg 기준 진행. 10kg 바벨은 빈 봉(20kg)보다 가벼워 실행 불가(4.2 표 최소 20kg).",
            )
        }
        // P2: 덤벨 사이드 레터럴 5kg 을 해 오다가 구버전 복사로 15kg×12(처방 없음). 같은 계열의 다른 프리웨이트 기록이 없어 PEER 비교가 안 된다.
        run {
            val a = S(1, d("2026-03-02")).apply { ex("lateral-raises-dumbbell", 5.0 to 12, 5.0 to 12, 5.0 to 12, rx = rx(5.0, 12, 12, 15), effort = Effort.OK) }
            val c = S(2, d("2026-03-05")).apply { ex("lateral-raises-dumbbell", 15.0 to 12, 15.0 to 12, 15.0 to 12) }
            out["P2_high_copy_kept"] = linkedMapOf(
                "history" to "lateral raise DB 5x12 (rx, OK) 03-02, 15x12x3 (no rx) 03-05",
                "without_copy" to show(Reco3.exercise(input("2026-03-08", a), Kit.id("lateral-raises-dumbbell"))),
                "with_copy" to show(Reco3.exercise(input("2026-03-08", a, c), Kit.id("lateral-raises-dumbbell"))),
                "expected_by_design" to "13.2: 처방 없는 기록이 계열 환산 대비 1.6배 밖이면 버림 → 5kg 근처 유지.",
            )
        }
        // P3: 체스트 프레스 45kg 처방 → 첫 세트 '쉬웠어요' 로 50kg 2세트. 47일 쉰 뒤 첫 처방.
        run {
            val a = S(1, d("2026-03-01")).apply { ex("chest-press-machine", 40.0 to 12, 40.0 to 12, 40.0 to 12, rx = rx(40.0, 12, 12, 15), effort = Effort.OK) }
            val b = S(2, d("2026-03-15")).apply { ex("chest-press-machine", 45.0 to 12, 50.0 to 12, 50.0 to 12, rx = rx(45.0, 12, 12, 15, ReasonCode.EASY_UP), first = Effort.EASY) }
            val r = Reco3.exercise(input("2026-05-01", a, b), Kit.id("chest-press-machine"))
            out["P3_return_not_reduced"] = linkedMapOf(
                "history" to "chest press 40x12x3 (rx, OK) 03-01; 03-15 rx 45x12, first set EASY, did 45x12 50x12 50x12. today 05-01 (47 days)",
                "rx" to show(r),
                "ratio_to_pre_break_L" to r.loadKg?.let { it / 50.0 },
                "expected_by_design" to "9.2 G7: 쉬기 전(L=50)의 85~95% → 45kg 칸(4.4 의 28~55일 −10%).",
            )
        }
        // P4: 2세트 종목을 하지 않고 1초 간격으로 두 번 누름(세션은 정상 진행, 시작 25분 뒤). 가짜 탭 규칙은 10초 안 3세트부터.
        run {
            val a = S(1, d("2026-03-02")).apply { ex("barbell-bench-press", 30.0 to 10, 30.0 to 10, rx = rx(30.0, 10), effort = Effort.OK) }
            val b = S(2, d("2026-03-05"), startOffset = 1500).apply { ex("barbell-bench-press", 30.0 to 11, 30.0 to 11, rx = rx(30.0, 11), gapSec = 1) }
            val b3 = S(2, d("2026-03-05"), startOffset = 1500).apply { ex("barbell-bench-press", 30.0 to 11, 30.0 to 11, 30.0 to 11, rx = rx(30.0, 11), gapSec = 1) }
            out["P4_two_set_tap_counts"] = linkedMapOf(
                "history" to "bench 30x10x2 (rx, OK) 03-02; 03-05 rx 30x11 two sets tapped 1s apart (no feedback)",
                "without_tapped" to show(Reco3.exercise(input("2026-03-08", a), Kit.id("barbell-bench-press"))),
                "with_2_tapped_sets" to show(Reco3.exercise(input("2026-03-08", a, b), Kit.id("barbell-bench-press"))),
                "with_3_tapped_sets" to show(Reco3.exercise(input("2026-03-08", a, b3), Kit.id("barbell-bench-press"))),
                "note" to "설계 2.2 의 가짜 탭 기준(10초 안 3세트)대로 동작. 세트가 2개인 종목(첫 4세션·복귀 세션)은 연타해도 근거가 된다 — 설계 빈틈 후보.",
            )
        }
        // P5: 같은 세션에 같은 종목이 두 덩어리(세트 번호 1..2 가 두 번). 기록 순서만 바꿔 넣는다.
        run {
            val a = S(1, d("2026-03-02")).apply { ex("barbell-bench-press", 30.0 to 10, 30.0 to 10, rx = rx(30.0, 10), effort = Effort.OK) }
            val b = S(2, d("2026-03-05")).apply {
                ex("barbell-bench-press", 32.5 to 10, 32.5 to 10, rx = rx(32.5, 10), effort = Effort.HARD)
                ex("barbell-bench-press", 27.5 to 12, 27.5 to 12)
            }
            val fwd = Reco3.exercise(input("2026-03-08", a, b), Kit.id("barbell-bench-press"))
            val rev = Reco3.exercise(EngineInput(today = d("2026-03-08"), profile = profile, context = ctx, history = (a.sets + b.sets).reversed(), catalog = Kit.catalog, exercises = Kit.refs), Kit.id("barbell-bench-press"))
            out["P5_duplicate_block_order"] = linkedMapOf(
                "history" to "03-05 한 세션에 bench 32.5x10x2(rx, HARD) 와 27.5x12x2(rx 없음) 가 같은 세트 번호 1..2 로",
                "history_in_order" to show(fwd), "history_reversed" to show(rev), "same" to (fwd == rev),
                "note" to "Evidence.buildSessions: sortedBy{setNumber} 동률 → rx·effort·L 이 입력 순서로 정해짐. 실제 기록(37세션)에는 이런 중복이 없었음.",
            )
        }
        File("build/reco3").mkdirs()
        ObjectMapper().writer().with(SerializationFeature.INDENT_OUTPUT).writeValue(File("build/reco3/sim-probes.json"), out)
        println(ObjectMapper().writer().with(SerializationFeature.INDENT_OUTPUT).writeValueAsString(out))
    }
}
