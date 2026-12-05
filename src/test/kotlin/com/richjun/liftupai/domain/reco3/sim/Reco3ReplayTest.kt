package com.richjun.liftupai.domain.reco3.sim

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.richjun.liftupai.domain.reco3.engine.EngineInput
import com.richjun.liftupai.domain.reco3.engine.ExerciseRef
import com.richjun.liftupai.domain.reco3.engine.ExerciseRx
import com.richjun.liftupai.domain.reco3.engine.Kit
import com.richjun.liftupai.domain.reco3.engine.LadderKind
import com.richjun.liftupai.domain.reco3.engine.Level
import com.richjun.liftupai.domain.reco3.engine.LoadUnit
import com.richjun.liftupai.domain.reco3.engine.PerformedSet
import com.richjun.liftupai.domain.reco3.engine.PlanDay
import com.richjun.liftupai.domain.reco3.engine.PlanExercise
import com.richjun.liftupai.domain.reco3.engine.PlanSnapshot
import com.richjun.liftupai.domain.reco3.engine.ProfileSnapshot
import com.richjun.liftupai.domain.reco3.engine.ReasonCode
import com.richjun.liftupai.domain.reco3.engine.Reco3
import com.richjun.liftupai.domain.reco3.engine.Sex
import com.richjun.liftupai.domain.reco3.engine.TrainingContext
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * DESIGN 9.3 실제 기록 재생. RECO3_DATA_DIR 의 users/sets/plans/exercises.jsonl 을 읽는다(없으면 건너뜀).
 *
 * 읽는 법(파사드가 아직 없어 여기서 정함):
 * - 세션마다 그 세션 시작 시각 직전까지의 기록만 넣는다: 시작이 더 이른 세션의 세트, 완료 세트는 완료 시각도 그 전이어야 한다.
 * - 근거는 완료 세트만(엔진이 completed 로 거른다). 세션 상태(status)는 보지 않는다. data_quality 가 있는 세션은 뺀다.
 * - 날짜 = 세션 시작 시각을 사용자 시간대로 바꾼 날(없으면 UTC). 옛 기록이라 IssuedRx·피드백은 없다.
 * - program_day 는 지금 플랜의 day_number 와 번호가 다르므로(대표 플랜 56 확인) 넣지 않는다. 회전은 재생 대상이 아니다.
 * - 한 세션의 처방 행 = 그 세션에서 한 종목 ∪ 그 사용자 플랜 종목 ∪ 그 전에 한 종목. 종목마다 Reco3.exercise.
 * 데이터 파일은 저장소로 복사하지 않고, 출력에는 이름·이메일·나이 같은 개인 정보를 넣지 않는다(대표 외 사용자는 순번으로만).
 */
class Reco3ReplayTest {

    private val om = ObjectMapper()

    class Row(val sessionId: Long, val exerciseId: Long, val slug: String, val date: LocalDate, val inSession: Boolean, val rx: ExerciseRx, val refLoadKg: Double?, val refOutlier: Boolean)

    class Viol { var g5 = 0; var g6 = 0; var g9 = 0; var zeroMachine = 0; var g5LastPerformed = 0; val examples = ArrayList<String>() }

    @Test
    fun `replay real records through reco3`() {
        val dirName = System.getenv("RECO3_DATA_DIR")
        assumeTrue(dirName != null && File(dirName, "sets.jsonl").isFile, "RECO3_DATA_DIR 없음 — 재생 건너뜀")
        val dir = File(dirName!!)
        fun lines(name: String): List<JsonNode> = File(dir, name).readLines().filter { it.isNotBlank() }.map { om.readTree(it) }

        val refs: Map<Long, ExerciseRef> = lines("exercises.jsonl").associate { n ->
            val id = n["id"].asLong()
            id to ExerciseRef(id = id, slug = n["slug"].asText(), name = n["name"].asText(), equipment = n["equipment"].asText(),
                movementPattern = n["movement_pattern"]?.takeIf { !it.isNull }?.asText() ?: "", category = n["category"]?.takeIf { !it.isNull }?.asText())
        }
        val users = lines("users.jsonl").associateBy { it["user_id"].asLong() }
        val sets = lines("sets.jsonl")
        val plans = lines("plans.jsonl")

        val userIds = sets.map { it["user_id"].asLong() }.distinct().sorted()
        val all = ArrayList<Row>()
        val vAll = Viol()
        var ceoRows: List<Row> = emptyList()
        var vCeo = Viol()
        val outliers = sortedSetOf<Long>()
        val perUser = ArrayList<Map<String, Any?>>()

        for ((ui, uid) in userIds.withIndex()) {
            val u = users[uid]
            val zone = runCatching { ZoneId.of(u?.get("time_zone")?.asText()) }.getOrDefault(ZoneOffset.UTC)
            val profile = profileOf(u)
            val context = TrainingContext(weeklyDays = u.int("weekly_days") ?: 3, sessionMinutes = u.int("duration") ?: 60)
            val plan = planOf(plans.filter { it["user_id"].asLong() == uid })
            val mine = sets.filter { it["user_id"].asLong() == uid }
            val badSessions = mine.filter { !(it["data_quality"]?.isNull ?: true) }.map { it["session_id"].asLong() }.toSet()
            val usable = mine.filter { it["session_id"].asLong() !in badSessions }
            val sessions = usable.groupBy { it["session_id"].asLong() }.entries
                .sortedWith(compareBy({ epoch(it.value.first()["start_utc"].asText()) }, { it.key }))
            val v = Viol()
            val rows = ArrayList<Row>()
            for ((sid, ss) in sessions) {
                val startUtc = ss.first()["start_utc"].asText()
                val startEpoch = epoch(startUtc)
                val today = LocalDateTime.parse(startUtc).atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDate()
                val history = usable.filter { epoch(it["start_utc"].asText()) < startEpoch && it["session_id"].asLong() != sid }.map { n ->
                    val doneAt = n["completed_at_utc"]?.takeIf { !it.isNull }?.asText()?.let { epoch(it) }
                    val completed = n["completed"].asBoolean() && (doneAt == null || doneAt < startEpoch)
                    val sStart = epoch(n["start_utc"].asText())
                    PerformedSet(
                        sessionId = n["session_id"].asLong(), exerciseId = n["exercise_id"].asLong(),
                        date = LocalDateTime.parse(n["start_utc"].asText()).atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDate(),
                        setNumber = n["set_number"].asInt(), loadKg = n["weight"].asDouble(), reps = n["reps"].asInt(),
                        completed = completed, completedAtEpochSec = if (completed) doneAt else null, sessionStartEpochSec = sStart,
                    )
                }
                val input = EngineInput(today = today, profile = profile, context = context, plan = plan, history = history,
                    catalog = Kit.catalog, exercises = refs)
                val views = Reco3.strength(input).associateBy { it.exerciseId }
                views.values.filter { it.isOutlier }.forEach { outliers += it.exerciseId }
                val inSession = ss.map { it["exercise_id"].asLong() }.toSet()
                val ids = (inSession + plan?.days.orEmpty().flatMap { d -> d.exercises.map { it.exerciseId } } + history.map { it.exerciseId })
                    .filter { it in refs }.distinct().sorted()
                for (id in ids) {
                    val rx = Reco3.exercise(input, id)
                    val view = views[id]
                    val row = Row(sid, id, refs.getValue(id).slug, today, id in inSession, rx, view?.loadKg, view?.isOutlier ?: false)
                    rows += row
                    check(row, input, history, v, ui)
                }
            }
            // 마지막 기록까지 다 넣은 상태의 이상값도 본다(마지막 세션 기록이 이상값인 경우).
            val lastDay = sessions.lastOrNull()?.value?.first()?.get("start_utc")?.asText()?.let {
                LocalDateTime.parse(it).atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDate().plusDays(1)
            }
            if (lastDay != null) {
                val hist = usable.map { n ->
                    PerformedSet(n["session_id"].asLong(), n["exercise_id"].asLong(),
                        LocalDateTime.parse(n["start_utc"].asText()).atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDate(),
                        n["set_number"].asInt(), n["weight"].asDouble(), n["reps"].asInt(), n["completed"].asBoolean(),
                        n["completed_at_utc"]?.takeIf { !it.isNull }?.asText()?.let { epoch(it) }, epoch(n["start_utc"].asText()))
                }
                Reco3.strength(EngineInput(today = lastDay, profile = profile, context = context, plan = plan, history = hist, catalog = Kit.catalog, exercises = refs))
                    .filter { it.isOutlier }.forEach { outliers += it.exerciseId }
            }
            all += rows
            vAll.g5 += v.g5; vAll.g6 += v.g6; vAll.g9 += v.g9; vAll.zeroMachine += v.zeroMachine; vAll.g5LastPerformed += v.g5LastPerformed
            v.examples.forEach { if (vAll.examples.size < 40) vAll.examples += it }
            perUser += linkedMapOf("user" to "#${ui + 1}", "sessions" to sessions.size, "prescriptions" to rows.size,
                "G5" to v.g5, "G6" to v.g6, "G9" to v.g9, "zero_load_machine" to v.zeroMachine)
            if (uid == CEO) { ceoRows = rows; vCeo = v }
        }

        File("build/reco3").mkdirs()
        val w = om.writer().with(SerializationFeature.INDENT_OUTPUT)
        w.writeValue(File("build/reco3/replay-ceo.json"), linkedMapOf(
            "rows" to ceoRows.map { r ->
                linkedMapOf("session_id" to r.sessionId, "date" to r.date.toString(), "exercise_id" to r.exerciseId, "slug" to r.slug,
                    "in_session" to r.inSession, "load_kg" to r.rx.loadKg, "target_reps" to r.rx.targetReps, "sets" to r.rx.sets,
                    "reason_code" to r.rx.reason.code.name, "base_load_kg" to r.rx.baseLoadKg, "engine_ref_kg" to r.refLoadKg,
                    "ref_is_outlier" to r.refOutlier, "load_unit" to r.rx.loadUnit.name)
            },
            "violations" to linkedMapOf("G5" to vCeo.g5, "G6" to vCeo.g6, "G9" to vCeo.g9, "zero_load_machine" to vCeo.zeroMachine),
            "violation_examples" to vCeo.examples,
            "info" to linkedMapOf("G5_vs_last_performed_L" to vCeo.g5LastPerformed),
            "outliers" to outliers.toList(),
            "definitions" to DEFINITIONS,
        ))
        w.writeValue(File("build/reco3/replay-users.json"), linkedMapOf(
            "users" to userIds.size,
            "prescriptions" to all.size,
            "violations" to linkedMapOf("G5" to vAll.g5, "G6" to vAll.g6, "G9" to vAll.g9, "zero_load_machine" to vAll.zeroMachine),
            "violation_examples" to vAll.examples,
            "info" to linkedMapOf("G5_vs_last_performed_L" to vAll.g5LastPerformed,
                "reason_codes" to all.groupingBy { it.rx.reason.code.name }.eachCount().toSortedMap()),
            "per_user" to perUser,
            "definitions" to DEFINITIONS,
        ))
        println("reco3 replay: users=${userIds.size} prescriptions=${all.size} ceoRows=${ceoRows.size} " +
            "ceo G5/G6/G9=${vCeo.g5}/${vCeo.g6}/${vCeo.g9} all G5/G6/G9/zero=${vAll.g5}/${vAll.g6}/${vAll.g9}/${vAll.zeroMachine} outliers=$outliers")
        assertTrue(all.isNotEmpty(), "no prescriptions replayed")
        assertTrue(all.none { it.rx.loadKg?.isNaN() == true || it.rx.confidence.isNaN() }, "NaN in replay")
    }

    // ── 판정 ─────────────────────────────────────────────────────────

    private fun check(r: Row, input: EngineInput, history: List<PerformedSet>, v: Viol, ui: Int) {
        val rx = r.rx
        val lp = Kit.catalog.resolve(input.exercises.getValue(r.exerciseId))
        val bw = input.profile.weightKg ?: (if (input.profile.sex == Sex.FEMALE) 55.0 else 65.0)
        fun eff(kg: Double) = if (lp.loadUnit == LoadUnit.ASSIST) bw - kg else kg
        val tag = "#${ui + 1} s${r.sessionId} ${r.slug}"
        // G9
        val bad = ArrayList<String>()
        if (rx.sets !in 1..5) bad += "sets ${rx.sets}"
        if (rx.restSeconds !in 45..180) bad += "rest ${rx.restSeconds}"
        if (rx.loadUnit == LoadUnit.TIME) {
            if ((rx.targetSeconds ?: 0) <= 0) bad += "seconds ${rx.targetSeconds}"
        } else if (rx.targetReps !in 3..30) bad += "reps ${rx.targetReps}"
        if (lp.weighted) {
            val l = rx.loadKg
            val kind = lp.ladder!!
            val learned = history.filter { it.completed && !it.date.isBefore(input.today.minusDays(180)) }
                .filter { h -> input.exercises[h.exerciseId]?.let { Kit.catalog.resolve(it).ladder } == kind }.map { r2(it.loadKg) }.toSet()
            when {
                l == null || l.isNaN() -> bad += "load $l"
                lp.loadUnit == LoadUnit.ASSIST && l < 0 -> bad += "assist $l"
                lp.loadUnit != LoadUnit.ASSIST && l <= 0 -> bad += "zero load"
                SimUser.designSteps(kind).none { kotlin.math.abs(it - l) < 0.005 } && learned.none { kotlin.math.abs(it - l) < 0.005 } -> bad += "off ladder $l"
            }
            if ((kind == LadderKind.STACK || kind == LadderKind.PLATE) && (l == null || l <= 0.0)) { v.zeroMachine++; ex(v, "zero_load_machine $tag $l") }
        } else if (rx.loadKg != null) bad += "load on bodyweight"
        if (bad.isNotEmpty()) { v.g9++; ex(v, "G9 $tag ${bad.joinToString()}") }
        if (!lp.weighted || rx.loadKg == null) return
        val e = eff(rx.loadKg!!)
        val step = rx.stepDownKg?.let { kotlin.math.abs(eff(rx.loadKg!!) - eff(it)) } ?: 0.0
        // G5: 엔진이 기준으로 삼는 무게(Reco3.strength, 이상값이면 기준 아님)의 90% 미만인데 허용 이유가 아님
        val ref = r.refLoadKg?.takeIf { !r.refOutlier }?.let { eff(it) }
        if (ref != null && e < 0.9 * ref - 1e-9 && SimUser.loadCode(rx) !in SimUser.ALLOWED_DROP) { v.g5++; ex(v, "G5 $tag ref ${r.refLoadKg} → ${rx.loadKg} ${rx.reason.code}") }
        // G6: 기억한 원래 무게(baseLoadKg)가 기준보다 1칸 넘게 낮다(낮춘 무게를 기준으로 다시 낮춤), 또는 한 번의 감량 한도(25%)보다 깊다
        if (ref != null) {
            val base = rx.baseLoadKg?.let { eff(it) }
            if (base != null && base < ref - step - 1e-9) { v.g6++; ex(v, "G6 $tag base ${rx.baseLoadKg} < ref ${r.refLoadKg}") }
            else if (e < 0.75 * ref - step - 1e-9) { v.g6++; ex(v, "G6 $tag ${rx.loadKg} < 75% of ref ${r.refLoadKg} (${rx.reason.code})") }
        }
        // 정보: 직전에 실제로 한 무게(L: 그 종목 마지막 완료 세션에서 가장 많이 쓴 무게)와 비교
        val lastSid = history.filter { it.exerciseId == r.exerciseId && it.completed && it.reps >= 1 }.maxByOrNull { it.sessionStartEpochSec ?: 0 }?.sessionId
        if (lastSid != null) {
            val done = history.filter { it.sessionId == lastSid && it.exerciseId == r.exerciseId && it.completed && it.reps >= 1 }
            val lKg = done.groupBy { r2(it.loadKg) }.entries.sortedWith(compareByDescending<Map.Entry<Double, List<PerformedSet>>> { it.value.size }
                .thenByDescending { en -> en.value.maxOf { it.setNumber } }).first().key
            if (e < 0.9 * eff(lKg) - 1e-9 && SimUser.loadCode(rx) !in SimUser.ALLOWED_DROP && !r.refOutlier) v.g5LastPerformed++
        }
    }

    private fun ex(v: Viol, s: String) { if (v.examples.size < 40) v.examples += s }

    // ── 입력 만들기 ──────────────────────────────────────────────────

    private fun JsonNode?.int(k: String): Int? = this?.get(k)?.takeIf { !it.isNull }?.asInt()
    private fun JsonNode?.dbl(k: String): Double? = this?.get(k)?.takeIf { !it.isNull }?.asDouble()

    private fun profileOf(u: JsonNode?): ProfileSnapshot = ProfileSnapshot(
        sex = when (u?.get("gender")?.asText()?.lowercase()) { "female" -> Sex.FEMALE; "male" -> Sex.MALE; null -> Sex.MALE; else -> Sex.OTHER },
        age = u.int("age"), weightKg = u.dbl("weight"), heightCm = u.dbl("height"),
        level = runCatching { Level.valueOf(u!!["experience"].asText()) }.getOrDefault(Level.BEGINNER),
        locale = "ko",
    )

    /** 그 사용자의 가장 최근 플랜(plan_id 최대). */
    private fun planOf(rows: List<JsonNode>): PlanSnapshot? {
        val pid = rows.maxOfOrNull { it["plan_id"].asLong() } ?: return null
        val mine = rows.filter { it["plan_id"].asLong() == pid }
        return PlanSnapshot(pid, mine.groupBy { it["day_number"].asInt() }.toSortedMap().map { (d, xs) ->
            PlanDay(d, xs.first()["day_name"]?.asText() ?: "Day $d", xs.first()["workout_type"]?.takeIf { !it.isNull }?.asText(),
                xs.sortedBy { it["order"].asInt() }.map { PlanExercise(it["exercise_id"].asLong(), it["order"].asInt(), it.int("sets")) })
        })
    }

    private fun epoch(utc: String): Long = LocalDateTime.parse(utc).toEpochSecond(ZoneOffset.UTC)

    companion object {
        const val CEO = 22L
        val DEFINITIONS = linkedMapOf(
            "input" to "세션 시작 직전까지의 기록만(시작이 더 이른 세션, 완료 세트는 완료 시각도 그 전), 날짜는 사용자 시간대, data_quality 세션 제외, program_day·IssuedRx·피드백 없음",
            "rows" to "세션마다 (그 세션 종목 ∪ 플랜 종목 ∪ 전에 한 종목) × Reco3.exercise. in_session=그날 실제로 한 종목",
            "G5" to "처방 < 엔진 기준 무게(Reco3.strength 의 loadKg, 이상값이면 기준 아님) × 0.9 이고 이유가 RETURN_AFTER_BREAK·TOO_HEAVY_DOWN·STALL_RESET·RECOVERY_SESSION·USER_SET 밖. info.G5_vs_last_performed_L 은 기준을 직전 완료 세션의 L 로 바꾼 값",
            "G6" to "baseLoadKg 가 엔진 기준 무게보다 1칸(stepDown 폭) 넘게 낮음, 또는 처방이 기준의 75% 에서 1칸 뺀 것보다 낮음",
            "G9" to "세트 1~5, 휴식 45~180, 목표 3~30(시간 종목은 초>0), 무게 종목은 무게>0(보조 ≥0)이고 설계 4.2 기본 칸 ∪ 그 사용자가 최근 180일 같은 장비 종류로 기록한 무게",
            "zero_load_machine" to "핀·원판 머신 처방 무게가 없거나 0",
            "outliers" to "각 세션 시작 시점과 마지막 기록 뒤의 Reco3.strength 에서 isOutlier=true 인 종목",
        )
    }
}
