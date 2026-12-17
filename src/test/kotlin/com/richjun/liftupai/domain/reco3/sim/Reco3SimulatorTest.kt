package com.richjun.liftupai.domain.reco3.sim

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.richjun.liftupai.domain.reco3.engine.Reco3
import com.richjun.liftupai.domain.reco3.engine.Kit
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.LocalDate
import java.util.stream.IntStream

/**
 * DESIGN 9.1~9.2 의 가상 사용자 시뮬레이터.
 *
 * 사람의 진짜 능력은 [SimTruth] 의 곡선(Brzycki·Epley·Lombardi 중 하나, 개인 기울기 ±15%, 고립 종목 +20~40%)으로만 정한다.
 * 엔진의 e1RM 식(무게 × (1 + (횟수 + RIR)/30))은 시뮬레이터 어디서도 쓰지 않는다.
 * 엔진 처방을 매 세션 받아 사람이 하고, 앱·서버가 남길 형태(PerformedSet + IssuedRx + 피드백)로 기록을 붙인다.
 *
 * 합격선은 검증자(sim-thresholds.mjs)가 판정한다. 이 테스트는 예외·NaN·빈 분모처럼 측정 자체가 깨졌을 때만 실패한다.
 */
class Reco3SimulatorTest {

    @Test
    fun `simulated users through reco3`() {
        val t0 = System.currentTimeMillis()
        val accs = arrayOfNulls<Acc>(USERS)
        IntStream.range(0, USERS).parallel().forEach { i -> accs[i] = runUser(i) }
        val acc = Acc()
        for (a in accs) acc.merge(a!!)

        // 결정성(G10 보강): 앞쪽 사용자 몇 명을 처음부터 순서대로 다시 돌려 같은 결과인지 본다(병렬 실행·공유 상태 검사).
        for (i in 0 until RERUN) {
            val again = runUser(i)
            acc.inc("G10_checks")
            if (again.counts != accs[i]!!.counts || again.samples != accs[i]!!.samples) {
                acc.inc("G10"); acc.example("G10", "u$i full rerun differs")
            }
        }

        val m = metrics(acc)
        val nan = m.filterValues { it.isNaN() }.keys
        val report = linkedMapOf<String, Any?>(
            "version" to "reco3-sim-1/${engineVersion()}",
            "users" to USERS,
            "seed" to SEED,
            "curve_independent" to true,
            "metrics" to m,
            "denominators" to denominators(acc),
            "definitions" to DEFINITIONS,
            "info" to info(acc),
            "examples" to acc.examples,
            "elapsed_sec" to (System.currentTimeMillis() - t0) / 1000,
        )
        val out = File("build/reco3/sim-report.json")
        out.parentFile.mkdirs()
        ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValue(out, report)
        println("reco3 sim: ${m.entries.joinToString(" ") { "${it.key}=${"%.4f".format(it.value)}" }}")

        assertTrue(acc.n("NaN") == 0L, "engine produced NaN: ${acc.n("NaN")}")
        assertTrue(nan.isEmpty(), "metric with empty denominator: $nan")
    }

    private fun runUser(i: Int): Acc {
        val acc = Acc()
        val p = Person(i, SEED)
        val start = START.plusDays(Rng(Rng.mix(SEED xor 0x57A7L, i.toLong())).int(57).toLong())
        val tr = if (i in TRACE) StringBuilder() else null
        tr?.append("u$i ${p.kind} ${p.sex} age${p.age} bw${p.bw} h${p.heightCm} true=${p.trueLevel} reported=${p.reportedLevel} goal=${p.goal} ${p.weeklyDays}d ${p.sessionMinutes}m gym=${p.gym.kind} oldApp=${p.oldApp} curve=${p.curve.kind}/${"%.2f".format(p.curve.slope)}/${"%.2f".format(p.curve.iso)} setDrop=${"%.2f".format(p.setDrop)} extraReps=${p.extraReps}\n")
        SimUser(p, acc, tr).run(start)
        if (tr != null) File("build/reco3/trace").apply { mkdirs() }.resolve("u$i.txt").writeText(tr.toString())
        acc.inc("users")
        acc.inc("users_${p.kind}")
        return acc
    }

    private fun engineVersion(): String = runCatching {
        Reco3.session(com.richjun.liftupai.domain.reco3.engine.EngineInput(
            today = START, profile = com.richjun.liftupai.domain.reco3.engine.ProfileSnapshot(),
            catalog = Kit.catalog, exercises = Kit.refs,
        )).engineVersion
    }.getOrDefault("?")

    companion object {
        /** 검증자 추가(12-06): RECO3_SIM_SEED 로 다른 씨앗에서도 잴 수 있다. 기본은 처음 씨앗. */
        val SEED: Long = System.getenv("RECO3_SIM_SEED")?.toLongOrNull() ?: 20261205L
        /** 빠른 확인용으로만 RECO3_SIM_USERS 로 줄인다. 보고서의 users 는 실제로 돌린 수. */
        val USERS: Int = System.getenv("RECO3_SIM_USERS")?.toIntOrNull() ?: 4200
        val RERUN: Int get() = minOf(40, USERS)
        val START: LocalDate = LocalDate.of(2026, 1, 5)
        /** 디버그용: RECO3_SIM_TRACE=3,11 이면 그 사용자의 세션별 처방·수행을 build/reco3/trace/ 에 쓴다. */
        val TRACE: Set<Int> = System.getenv("RECO3_SIM_TRACE")?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.toSet().orEmpty()

        private fun rate(a: Acc, num: String, den: String): Double = if (a.n(den) == 0L) Double.NaN else a.n(num).toDouble() / a.n(den)

        fun metrics(a: Acc): LinkedHashMap<String, Double> = linkedMapOf(
            "G1_overshoot_rate" to rate(a, "G1_over", "G1_n"),
            "G1_overshoot10_rate" to rate(a, "G1_over10", "G1_n"),
            "G1_overconfident_overshoot_rate" to rate(a, "G1oc_over", "G1oc_n"),
            "G2_conv3_rate" to rate(a, "G2_ok3", "G2_n3"),
            "G2_conv5_rate" to rate(a, "G2_ok5", "G2_n5"),
            "G3_editor_conv2_rate" to rate(a, "G3_ok", "G3_n"),
            "G4_quiet_overshoot_rate" to rate(a, "G4_over", "G4_user_sessions"),
            "G4_quiet_auto_drops" to a.n("G4_drops").toDouble(),
            "G5_unexplained_drops" to a.n("G5").toDouble(),
            "G6_stacked_reductions" to a.n("G6").toDouble(),
            "G7_return_first_in_range_rate" to rate(a, "G7_ok", "G7_n"),
            "G7_recover3_rate" to rate(a, "G7r_ok", "G7r_n"),
            "G8_transfer_mismatch" to a.n("G8").toDouble(),
            "G9_infeasible" to a.n("G9").toDouble(),
            "G10_nondeterministic" to a.n("G10").toDouble(),
            "G11_beginner_main_gain_p50" to Acc.pct(a.samples["G11_gain"].orEmpty(), 0.5),
            "G11_tracking_error_p90" to Acc.pct(a.samples["G11_track"].orEmpty(), 0.9),
            "G12_fake_tap_changes" to a.n("G12").toDouble(),
        )

        private fun denominators(a: Acc): Map<String, Long> = linkedMapOf(
            "G1" to a.n("G1_n"), "G1_overconfident" to a.n("G1oc_n"), "G2_conv3" to a.n("G2_n3"), "G2_conv5" to a.n("G2_n5"),
            "G3" to a.n("G3_n"), "G4_quiet_user_sessions" to a.n("G4_user_sessions"), "G5_checks" to a.n("G5_checks"),
            "G7_first" to a.n("G7_n"), "G7_recover" to a.n("G7r_n"), "G8_family_checks" to a.n("G8_family_checks"),
            "G8_copy_checks" to a.n("G8_copy_checks"), "G9_checks" to a.n("G9_checks"), "G10_checks" to a.n("G10_checks"),
            "G11_users" to (a.samples["G11_gain"]?.size?.toLong() ?: 0L), "G12_checks" to a.n("G12_checks"),
            "sessions" to a.n("sessions"), "weighted_rx" to a.n("rx_weighted"),
        )

        private fun info(a: Acc): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            out["users_by_kind"] = a.counts.filterKeys { it.startsWith("users_") }
            out["G2_fail_codes"] = a.counts.filterKeys { it.startsWith("info_G2_fail_code_") }.toSortedMap()
            out["G1_session1_only_rate"] = rate(a, "info_G1_s1_over", "info_G1_s1_n")
            out["G1_rx_over_rm_p10_p50_p90"] = listOf(0.1, 0.5, 0.9).map { Acc.pct(a.samples["info_G1_rx_over_rm"].orEmpty(), it) }
            out["G1_plain_10RM_overshoot_rate"] = rate(a, "info_G1_plain10_over", "G1_n")
            out["G1_raw_overshoot_rate"] = rate(a, "info_G1_raw_over", "info_G1_raw_n")
            out["G1_raw_overshoot10_rate"] = rate(a, "info_G1_raw_over10", "info_G1_raw_n")
            out["G1_raw_overconfident_rate"] = rate(a, "info_G1oc_raw_over", "info_G1oc_raw_n")
            out["G1_floor_excluded"] = a.n("info_G1_floor_n").toDouble()
            out["G1oc_floor_excluded"] = a.n("info_G1oc_floor_n").toDouble()
            out["G7_ok_by_gym_steps"] = a.n("info_G7_ok_by_gym_steps").toDouble()
            // 수준을 다른 계열에서 증명한 사람의 첫 처방: [수, 초과, 10% 초과], 진짜 10RM 대비 비율
            out["proven_n_over_over10"] = listOf(a.n("info_proven_n").toDouble(), rate(a, "info_proven_over", "info_proven_n"), rate(a, "info_proven_over10", "info_proven_n"))
            out["proven_rx_over_rm_p10_p50_p90"] = listOf(0.1, 0.5, 0.9).map { Acc.pct(a.samples["info_proven_rx_over_rm"].orEmpty(), it) }
            for (k in listOf("MALE", "FEMALE")) out["G1_rate_$k"] = rate(a, "info_G1_${k}_over", "info_G1_${k}_n")
            for (u in listOf("TOTAL", "PER_HAND", "STACK", "ASSIST")) out["G1_rate_$u"] = rate(a, "info_G1_${u}_over", "info_G1_${u}_n")
            out["G8_family"] = a.n("G8_family"); out["G8_copy"] = a.n("G8_copy")
            out["G10_history_order"] = a.n("G10_order")
            out["G11_gain_p25_p50_p75"] = listOf(0.25, 0.5, 0.75).map { Acc.pct(a.samples["G11_gain"].orEmpty(), it) }
            out["G11_true_1RM_gain_p50"] = Acc.pct(a.samples["info_G11_true_gain"].orEmpty(), 0.5)
            out["G11_gain_from_exposure3_p50"] = Acc.pct(a.samples["info_G11_gain_from_expo3"].orEmpty(), 0.5)
            out["G11_end_rx_over_appr_p10_p50_p90"] = listOf(0.1, 0.5, 0.9).map { Acc.pct(a.samples["info_G11_end_over_appr"].orEmpty(), it) }
            out["G4_rate_sessions_1_4"] = rate(a, "info_G4_s1_4_over", "info_G4_s1_4_n")
            out["G4_rate_sessions_5_12"] = rate(a, "info_G4_s5_12_over", "info_G4_s5_12_n")
            for (f in listOf("lowfatigue", "highfatigue")) {
                out["G2_conv3_$f"] = rate(a, "info_G2_${f}_ok3", "info_G2_${f}_n3")
                out["G2_conv5_$f"] = rate(a, "info_G2_${f}_ok5", "info_G2_${f}_n5")
                out["G3_$f"] = rate(a, "info_G3_${f}_ok", "info_G3_${f}_n")
            }
            out["G7_family_already_resumed_n"] = a.n("info_G7_family_resumed_n")
            out["G7_family_already_resumed_ratio_p10_p50_p90"] = listOf(0.1, 0.5, 0.9).map { Acc.pct(a.samples["info_G7_family_resumed_ratio"].orEmpty(), it) }
            out["G7_fail_breakdown"] = a.counts.filterKeys { it.startsWith("info_G7_fail_") }.mapKeys { it.key.removePrefix("info_G7_fail_") }
            out["G2_fail_direction"] = listOf(3, 5).associate { x -> "expo$x" to mapOf("under" to a.n("info_G2_under$x"), "over" to a.n("info_G2_over$x"), "rx_over_appr_p10_p50_p90" to listOf(0.1, 0.5, 0.9).map { Acc.pct(a.samples["info_G2_ratio$x"].orEmpty(), it) }) }
            out["G3_fail_direction"] = mapOf("under" to a.n("info_G3_under"), "over" to a.n("info_G3_over"))
            out["G9_by_kind"] = a.counts.filterKeys { it.startsWith("info_G9_") }.mapKeys { it.key.removePrefix("info_G9_") }.toSortedMap()
            out["G5_repeat_after_shown_not_counted"] = a.n("info_G5_repeat_after_shown")
            out["G5_by_cause"] = mapOf("old_app_copy_record" to a.n("info_G5_by_copy"), "fake_batch_record" to a.n("info_G5_by_fake_batch"), "after_user_edited_up" to a.n("info_G5_by_edited"), "other" to a.n("info_G5_by_other"))
            out["G5_vs_true_performed"] = a.n("info_G5_truth")
            out["G5_vs_true_performed_after_old_app_copy"] = a.n("info_G5_truth_after_copy")
            out["G4_drops_after_old_app_copy"] = a.n("info_G4_drops_after_copy")
            out["G6_after_old_app_copy"] = a.n("info_G6_after_copy")
            out["skipped_lightest_too_heavy"] = a.n("info_skipped_too_heavy")
            out["duplicate_exercise_blocks"] = a.n("info_dup_blocks")
            out["deep_cut_over_25pct"] = a.n("info_deep_cut")
            out["G10_midsession"] = a.n("G10_midsession")
            out["G11_track_p50_p90"] = listOf(0.5, 0.9).map { Acc.pct(a.samples["G11_track"].orEmpty(), it) }
            out["fake_sessions"] = a.n("info_fake_sessions")
            out["fake_sessions_delayed_10min"] = a.n("info_fake_sessions_delayed")
            out["fake_delayed_changes"] = "${a.n("info_G12_delayed_changes")}/${a.n("info_G12_delayed_checks")}"
            out["skip_tap_changes"] = "${a.n("info_skiptap_changes")}/${a.n("info_skiptap_checks")}"
            out["swap_rx_over_10RM"] = "${a.n("info_swap_over")}/${a.n("info_swap_n")}"
            out["user_swaps"] = a.n("info_user_swaps"); out["additions"] = a.n("info_additions")
            out["bogus_copies"] = a.n("info_bogus_copies"); out["below_ladder_swaps"] = a.n("info_below_ladder_swaps")
            out["rx_not_in_users_gym"] = "${a.n("info_gym_unavailable")}/${a.n("rx_weighted")}"
            return out
        }

        val DEFINITIONS: Map<String, String> = linkedMapOf(
            "truth" to "진짜 능력 = 계열 1RM(성별·수준·체중·키·나이 규준 × 개인 편차) × 종목 비율 × 개인 종목 편차(자유중량 σ0.10, 머신 추가 σ0.15, 보조 σ0.10, 종목별 공통 편향 σ0.08). " +
                "횟수-무게 = 사람마다 Brzycki/Epley/Lombardi 중 하나, (횟수−1)에 기울기 0.85~1.15, 고립 종목은 1.2~1.4배. 엔진 e1RM 식은 쓰지 않는다.",
            "appr(T)" to "적정 무게 = 그날 컨디션을 뺀 진짜 1RM × 그 사람 곡선에서 (T+2)회가 한계인 비율(여유 2회).",
            "rm(T)" to "max(10, T)회가 한계인 무게(그 사람 곡선). 목표가 10회보다 많으면 그 목표 횟수의 한계 무게(설계 문장의 10RM 보다 엄격).",
            "step" to "사용자 체육관에 실제로 있는 무게 칸에서 appr 를 감싸는 두 칸의 간격(실제로 드는 무게 기준, 보조 머신은 체중−보조).",
            "G1" to "진짜 수준이 초보·입문이고 과신형이 아닌 사람이, 무게 종목을 처음 처방받은 순간(그 사람의 첫 4세션 안)의 처방이 rm(T)를 넘는 비율. overshoot10 = rm(T)×1.10 초과. overconfident = 수준을 2단계 높게 적은 사람만 따로. 검증자 개정(12-06): 그 체육관의 가장 가벼운 칸이 이미 rm(T)를 넘는 경우(장비 바닥)는 분모에서 뺀다 — info.G1_floor_excluded, 원래 정의 값은 info.G1_raw_*.",
            "G2" to "성실형(피드백 97%, 처방대로 하고 여유를 남김)의 그 종목 3번째·5번째 처방이 appr(T) ±10% 안이거나 1칸 안인 비율.",
            "G3" to "수정형(처방을 보고 늘 자기 적정 무게 — appr 에 칸 고르기 잡음 2% — 로 바꾸고 실제 횟수를 적음, 피드백 없음)의 그 종목 2번째 처방이 appr(T)에서 1칸 안인 비율.",
            "G4_overshoot" to "조용형(피드백·첫 세트 답 없음, 늘 목표 횟수를 기록) 사용자의 첫 12세션 중, 그 세션 처방 가운데 하나라도 appr+1칸을 넘는 세션의 비율.",
            "G4_auto_drops" to "조용형이 직전에 처방 무게 그대로 했는데 다음 처방이 더 낮고 이유가 RETURN_AFTER_BREAK 가 아닌 횟수(그 사이 구버전 앱 복사 기록이 낀 경우는 info 로 따로, G5 에는 들어감).",
            "G5" to "그 종목 직전 수행 무게(앱 기록 기준 설계 4.2 의 L: 완료 세트에서 가장 많이 쓴 무게, 180일 안, 가짜 탭 세션 제외 — 단 시작 10분 뒤 끝에 몰아 누른 것은 설계 2.2 의 약한 근거이므로 넣음. 세션 안에서 건너뛰고 누른 종목도 설계 2.2 대로 10초 안 3세트 이상이면 빼고 2세트면 넣음; CATCH_UP 은 params.loadReason 의 무게 이유로 판정)의 90% 미만 처방이 그 기록 뒤 처음 나왔는데(기록 뒤 이미 그 무게 이하가 보였으면 같은 감량이라 다시 세지 않음) 이유가 RETURN_AFTER_BREAK·TOO_HEAVY_DOWN·STALL_RESET·RECOVERY_SESSION·USER_SET 이 아닌 횟수. 진짜로 든 무게 기준 값은 info.G5_vs_true_performed.",
            "G6" to "엔진이 낮춘 처방(base>load)을 수정·HARD·목표 미달 없이 마쳤고 그 사이 계열을 14일 넘게 쉬지 않았는데 다음 처방이 그 낮춘 무게보다 또 낮은 횟수. 직전 실제 무게의 75%−1칸보다 깊은 감량은 이유와 함께 info.deep_cut_over_25pct.",
            "G7" to "복귀형(8세션 뒤 42일 또는 112일 쉼): first_in_range = 42일 쉰 사람의, 쉬기 전 2주 안에 한 종목 중 그 계열을 복귀 뒤 아직 안 한(설계 4.4 계열 기준 28일 이상) 종목의 복귀 첫 처방이 쉬기 전 L(앱 기록)의 85~95%(구간 안에 엔진이 아는 칸 — 설계 칸 ∪ 기록한 무게 — 이 없으면 구간 바로 옆 칸)인 비율. " +
                "recover3 = 복귀로 낮아진 종목 중 복귀 뒤 매번 '무리 없이 마친'(설계 4.4: 피드백 OK/EASY, 모든 완료 세트가 목표 횟수 이상) 경우, 복귀 3번째 처방까지 쉬기 전 무게로 돌아온 비율(쉰 기간 무관). 검증자 개정(12-06): 또는 그 체육관에 실제로 있는 칸 기준으로 구간 안에 칸이 없고 처방이 그 체육관의 바로 옆 칸이면 인정(info.G7_ok_by_gym_steps).",
            "G8" to "(a) 기록 없는 종목으로 바꿨을 때 TRANSFER/COLD_START 처방의 estE1rm/비율이 같은 계열 다른 '기록 없는' 종목과 다른 횟수(반올림 허용) + " +
                "(c) 구버전 앱 교체에서 이전 종목 무게가 그대로 기록된 엉터리 세트 때문에 다음 처방이 rm(T)를 넘고 그 세트를 뺀 처방보다 1칸 넘게 높은 횟수.",
            "G9" to "세트 1~5, 휴식 45~180초, 목표 3~30회(시간 종목은 초>0이고 무게 없음), 무게 종목은 무게>0(보조는 ≥0), 설계 4.2 표의 최소(바벨 20·EZ 10·덤벨 1·케틀벨 4·핀/원판 5) 이상이고 설계 4.2 기본 칸 ∪ 그 사람 체육관 칸 ∪ 최근 180일 그 사람이 기록한 무게 중 하나인 것. 아니면 1건.",
            "G10" to "같은 입력 재호출, 같은 기록의 순서 섞기, 세션 중간 재조회(진행 중 세션 세트 포함·activeSessionId), 사용자 전체 재실행에서 출력이 달라진 횟수.",
            "G11" to "진짜 초보 성실형(12주 이상 기록)의 Day1 첫 무게 종목: gain = 84일 안 마지막 처방 ÷ 그 종목 첫 처방 − 1 의 중앙값(3번째 처방 기준은 info). tracking = |그 마지막 처방 − 그때 appr| 에서 체육관 칸 때문에 피할 수 없는 거리를 뺀 값 ÷ appr 의 90분위.",
            "G12" to "가짜 탭 세션(세션을 연 뒤 0.5~8분 안에 모든 세트를 1초 간격으로 누름) 다음 세션에서, 플랜의 모든 종목 처방(무게·목표 횟수·세트)이 그 세트를 뺀 기록의 처방과 다른 횟수. 10분 뒤에 몰아 누른 경우와 세션 중 한 종목만 연타한 경우는 info 로 따로.",
        )
    }
}
