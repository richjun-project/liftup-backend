package com.richjun.liftupai.domain.reco3.facade

import com.fasterxml.jackson.databind.JsonNode
import com.richjun.liftupai.domain.user.entity.ExperienceLevel
import com.richjun.liftupai.domain.workout.entity.PlanSourceType
import com.richjun.liftupai.domain.workout.entity.WorkoutType
import com.richjun.liftupai.global.time.AppTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.io.File
import java.time.ZoneId

/**
 * v3 응답 계약(.unlazy/reco3/contract): 하루 운동·종목 처방·내 무게의 모든 키, 무게 칸·한 손 덤벨·시간 종목,
 * 플랜·Day 없음, 기록 0 초보의 첫 세션, 시간대. 실제 응답(data 안쪽)을 build/reco3/contract-actual/ 에 남긴다.
 */
class Reco3DayApiContractTest : Reco3TestSupport() {
    @Autowired private lateinit var facade: Reco3Facade

    private val dayKeys = listOf(
        "day_number", "day_name", "workout_type", "estimated_duration", "completion_count", "engine_version", "day_reason", "exercises",
    )
    private val exerciseKeys = listOf(
        "exercise_id", "exercise_name", "category", "equipment", "image_url", "video_url", "sets", "min_reps", "max_reps", "target_reps",
        "rep_lo", "rep_hi", "target_seconds", "rest_seconds", "is_compound", "target_rpe", "suggested_weight", "load_unit", "load_steps",
        "step_down_kg", "step_up_kg", "warmup_sets", "reason", "ask_first_set", "adjust", "confidence", "prescription_id", "catch_up",
        "notes", "substitutes", "target_muscles", "injury_caution",
    )
    private val rxKeys = listOf(
        "exercise_id", "exercise_name", "sets", "min_reps", "max_reps", "target_reps", "rep_lo", "rep_hi", "target_seconds", "rest_seconds",
        "suggested_weight", "load_unit", "load_steps", "step_down_kg", "step_up_kg", "warmup_sets", "reason", "ask_first_set", "adjust",
        "confidence", "prescription_id", "catch_up", "injury_caution",
    )
    private val strengthKeys = listOf("exercise_id", "exercise_name", "load_kg", "reps", "load_unit", "source", "last_performed_at", "is_outlier")

    private fun assertKeys(node: JsonNode, keys: List<String>, label: String) {
        val missing = keys.filter { !node.has(it) }
        assertTrue(missing.isEmpty(), "$label 에 없는 키: $missing")
    }

    private fun v3Athlete(prefix: String) = athlete(prefix).also { switch.override("v2", "${it.id}") }

    @Test
    fun `day response has every contract key and is written for the contract check`() {
        val user = v3Athlete("contract-day")
        upperLowerPlan(user)
        benchHistory(user)

        val day = ok(dayApi(1))
        writeActual("day.json", day)
        assertKeys(day, dayKeys, "day")
        assertKeys(day.path("day_reason"), listOf("code", "text"), "day_reason")
        assertEquals("3.0.0", day.path("engine_version").asText())
        assertEquals(1, day.path("day_number").asInt())
        assertEquals("UPPER", day.path("workout_type").asText())

        val first = day.path("exercises")[0]
        assertEquals(bench().id, first.path("exercise_id").asLong(), "주력 종목이 맨 앞")
        for (e in day.path("exercises")) {
            assertKeys(e, exerciseKeys, "exercise ${e.path("exercise_name").asText()}")
            assertKeys(e.path("reason"), listOf("code", "text"), "reason")
            assertKeys(e.path("adjust"), listOf("easy_kg", "hard_kg"), "adjust")
            assertTrue(e.path("reason").path("text").asText().isNotBlank())
            assertTrue(e.path("confidence").asDouble() in 0.0..1.0)
        }
        // 계약 검사는 배열의 첫 원소를 본다: 첫 종목(바벨 주력)에 웜업·무게 칸·근육이 있어야 한다
        assertTrue(first.path("warmup_sets").size() > 0, "첫 주력 종목에는 웜업: $first")
        assertTrue(first.path("load_steps").size() > 0)
        assertTrue(first.path("target_muscles").size() > 0)
        assertTrue(first.path("warmup_sets").all { it.path("weight").asDouble() < first.path("suggested_weight").asDouble() })
        // 웜업은 세션의 첫 주력 종목에만
        assertTrue(day.path("exercises").drop(1).all { it.path("warmup_sets").size() == 0 })
    }

    @Test
    fun `weighted exercises carry load steps, dumbbells are per hand and timed work has seconds`() {
        val user = v3Athlete("contract-units")
        upperLowerPlan(user)
        benchHistory(user)
        val day = ok(dayApi(1))

        val b = exerciseIn(day, bench().id)
        assertEquals("TOTAL", b.path("load_unit").asText())
        val db = exerciseIn(day, dumbbellBench().id)
        assertEquals("PER_HAND", db.path("load_unit").asText())
        assertTrue(db.path("suggested_weight").asDouble() in 10.0..30.0, "덤벨은 한 손 무게(20kg×10 기록): $db")
        for (e in listOf(b, db, exerciseIn(day, lateralRaise().id))) {
            val steps = e.path("load_steps").map { it.asDouble() }
            assertTrue(steps.isNotEmpty(), "무게 종목은 무게 칸이 있어야 한다: ${e.path("exercise_name").asText()}")
            assertTrue(steps.zipWithNext().all { (x, y) -> x < y }, "무게 칸은 오름차순: $steps")
            assertTrue(steps.any { kotlin.math.abs(it - e.path("suggested_weight").asDouble()) < 0.01 }, "처방 무게는 무게 칸 위에: $steps / ${e.path("suggested_weight")}")
            if (!e.path("step_up_kg").isNull) assertTrue(e.path("step_up_kg").asDouble() > e.path("suggested_weight").asDouble())
            if (!e.path("step_down_kg").isNull) assertTrue(e.path("step_down_kg").asDouble() < e.path("suggested_weight").asDouble())
        }
        val p = exerciseIn(day, plank().id)
        assertEquals("TIME", p.path("load_unit").asText())
        assertTrue(p.path("target_seconds").asInt() > 0, "시간 종목은 목표 초: $p")
        assertEquals(0.0, p.path("suggested_weight").asDouble())
    }

    @Test
    fun `every exercise gets a stored prescription with the same numbers`() {
        val user = v3Athlete("contract-rx-ids")
        upperLowerPlan(user)
        benchHistory(user)
        val day = ok(dayApi(1))
        for (e in day.path("exercises")) {
            val id = e.path("prescription_id")
            assertTrue(id.isIntegralNumber, "prescription_id: $e")
            val row = prescriptionRepository.findById(id.asLong()).orElseThrow()
            assertEquals(user.id, row.userId)
            assertEquals(e.path("exercise_id").asLong(), row.exerciseId)
            assertEquals(e.path("target_reps").asInt(), row.targetReps)
            assertEquals(e.path("sets").asInt(), row.sets)
            assertEquals(e.path("load_unit").asText(), row.loadUnit)
            assertEquals(1, row.planDayNumber)
            assertFalse(row.shadow)
            if (row.loadUnit != "TIME" && row.loadUnit != "NONE") assertEquals(e.path("suggested_weight").asDouble(), row.loadKg!!, 0.001)
        }
    }

    @Test
    fun `missing plan or day is the same 404 as v2`() {
        v3Athlete("contract-noplan")
        assertEquals(404, dayApi(1).status, "플랜 없음")

        val user = v3Athlete("contract-noday")
        upperLowerPlan(user)
        assertEquals(404, dayApi(9).status, "없는 Day")
    }

    @Test
    fun `zero-history beginner gets the first-session rule and no crash`() {
        val user = athlete("contract-first", level = ExperienceLevel.BEGINNER)
        switch.override("v2", "${user.id}")
        plan(
            user, PlanSourceType.TEMPLATE,
            Triple("전신 A", WorkoutType.FULL_BODY, listOf(squat(), bench(), row(), dumbbellBench(), lateralRaise(), curl(), plank())),
        )
        val day = ok(dayApi(1))
        assertEquals(4, day.path("exercises").size(), "첫 세션은 앞 종목 4개: ${day.path("exercises").map { it.path("exercise_name").asText() }}")
        for (e in day.path("exercises")) {
            assertTrue(e.path("suggested_weight").asDouble() >= 0.0)
            assertTrue(e.path("reason").path("code").asText().isNotBlank())
        }
        assertTrue(day.path("estimated_duration").asInt() in 10..90)
    }

    @Test
    fun `zero-history beginner with a plan they built keeps every exercise`() {
        // 2026-12-06 운영: 378 이 직접 만든 5종목 플랜이 첫 세션 규칙으로 4종목만 보였다
        val user = athlete("contract-first-custom", level = ExperienceLevel.BEGINNER)
        switch.override("v2", "${user.id}")
        plan(
            user, PlanSourceType.CUSTOM,
            Triple("전신 A", WorkoutType.FULL_BODY, listOf(squat(), bench(), row(), dumbbellBench(), lateralRaise(), curl(), plank())),
        )
        val day = ok(dayApi(1))
        assertEquals(7, day.path("exercises").size(), "직접 고른 종목 전부: ${day.path("exercises").map { it.path("exercise_name").asText() }}")
    }

    @Test
    fun `exercise rx API returns the engine prescription and is written for the contract check`() {
        val user = v3Athlete("contract-rx")
        upperLowerPlan(user)
        benchHistory(user)

        val rx = ok(rxApi(dumbbellBench().id))
        writeActual("exercise-rx.json", rx)
        assertKeys(rx, rxKeys, "exercise rx")
        assertEquals(dumbbellBench().id, rx.path("exercise_id").asLong())
        assertEquals("PER_HAND", rx.path("load_unit").asText())
        assertTrue(rx.path("load_steps").size() > 0)
        assertTrue(rx.path("prescription_id").isIntegralNumber)
        assertEquals(rx.path("target_reps").asInt(), rx.path("min_reps").asInt())
        assertEquals(rx.path("target_reps").asInt(), rx.path("max_reps").asInt())

        assertEquals(404, rxApi(9_999_999).status, "없는 종목")
    }

    @Test
    fun `strength API lists what the engine leans on and is written for the contract check`() {
        val user = v3Athlete("contract-strength")
        upperLowerPlan(user)
        benchHistory(user)

        val strength = ok(strengthApi())
        writeActual("strength.json", strength)
        val items = strength.path("items")
        assertTrue(items.size() > 0)
        items.forEach { assertKeys(it, strengthKeys, "strength item") }
        val b = items.first { it.path("exercise_id").asLong() == bench().id }
        assertEquals("HISTORY", b.path("source").asText())
        assertEquals("TOTAL", b.path("load_unit").asText())
        assertTrue(b.path("load_kg").asDouble() in 50.0..70.0, "벤치 60kg×8 기록: $b")
        assertTrue(items.none { it.path("load_unit").asText() == "TIME" }, "시간 종목은 무게가 없다")
    }

    @Test
    fun `last performed date is the user's local date`() {
        val user = v3Athlete("contract-tz")
        upperLowerPlan(user)
        // UTC 15:30 시작 = 서울 다음 날 00:30
        val utcStart = AppTime.utcNow().toLocalDate().minusDays(4).atTime(15, 30)
        logSession(user, 0, Entry(bench(), 60.0, 8), startUtc = utcStart)

        val b = ok(strengthApi()).path("items").first { it.path("exercise_id").asLong() == bench().id }
        val seoulDate = utcStart.atZone(ZoneId.of("UTC")).withZoneSameInstant(ZoneId.of("Asia/Seoul")).toLocalDate()
        assertEquals(seoulDate.toString(), b.path("last_performed_at").asText())
        assertEquals(utcStart.toLocalDate().plusDays(1), seoulDate)
        assertNotNull(b.path("load_kg"))
    }

    private fun statements(block: () -> Unit): Long {
        stats().clear()
        block()
        return stats().prepareStatementCount
    }

    @Test
    fun `the facade reads a fixed number of queries however long the day is`() {
        val small = v3Athlete("q-small")
        plan(small, Triple("상체", WorkoutType.UPPER, listOf(bench(), dumbbellBench(), lateralRaise(), plank())))
        logSession(small, 3, Entry(bench(), 60.0, 8), Entry(dumbbellBench(), 20.0, 10), Entry(lateralRaise(), 10.0, 12), Entry(plank(), 0.0, 45))
        val big = v3Athlete("q-big")
        plan(big, Triple("전신", WorkoutType.FULL_BODY, listOf(squat(), bench(), row(), dumbbellBench(), lateralRaise(), curl(), plank())))
        logSession(big, 3, Entry(squat(), 80.0, 6), Entry(bench(), 60.0, 8), Entry(row(), 50.0, 10), Entry(dumbbellBench(), 20.0, 10),
            Entry(lateralRaise(), 10.0, 12), Entry(curl(), 12.0, 12), Entry(plank(), 0.0, 45))

        // 처음 한 번은 처방을 쓴다(종목마다 INSERT). 두 번째부터는 재사용 — 읽기만 남는다.
        facade.session(small.id, 1, "ko", record = true)
        facade.session(big.id, 1, "ko", record = true)
        val s4 = statements { facade.session(small.id, 1, "ko", record = true) }
        val s7 = statements { facade.session(big.id, 1, "ko", record = true) }
        assertEquals(s4, s7, "종목 수가 늘어도 파사드 쿼리 수는 같아야 한다(종목별 쿼리 없음): 4종목 $s4, 7종목 $s7")
        // 18 = 설정·프로필 2 + 그 컬렉션 6(장비·부상·목표 — v2 와 같은 UserTrainingContextResolver) + 플랜·Day·플랜 종목·기록·진행 중 세션
        //      ·내 무게·뺀 보충·완료 수·번역 9 + 처방 재사용 조회 1. 종목 수와 무관.
        assertTrue(s4 <= 18, "파사드 쿼리 수: $s4")

        // API 전체(대체 후보 포함) — 보고용으로 남긴다
        switch.override("v2", "${big.id}")
        loginAs(big)
        ok(dayApi(1))
        val v3Day = statements { ok(dayApi(1)) }
        val v3Rx = statements { ok(rxApi(dumbbellBench().id)) }
        val v3Strength = statements { ok(strengthApi()) }
        switch.override("v2")
        val v2Day = statements { ok(dayApi(1)) }
        File("build/reco3").mkdirs()
        File("build/reco3/query-counts.txt").writeText(
            "facade.session(4 exercises, reuse)=$s4\nfacade.session(7 exercises, reuse)=$s7\n" +
                "GET day v3 (7 exercises, incl. substitutes)=$v3Day\nGET day v2 (same user)=$v2Day\n" +
                "GET exercise rx v3=$v3Rx\nGET strength v3=$v3Strength\n"
        )
        assertTrue(v3Day <= v2Day + s4, "v3 하루 응답이 v2 보다 파사드 몫 이상 무겁지 않다: v3 $v3Day / v2 $v2Day")
    }
}
