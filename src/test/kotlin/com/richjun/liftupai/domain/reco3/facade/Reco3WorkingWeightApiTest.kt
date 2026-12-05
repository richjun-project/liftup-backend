package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.global.time.AppTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.ZoneId

/**
 * PUT /api/v2/reco/working-weights/{exerciseId}: v2 는 404, 저장 + 다시 계산한 처방, 내 무게 화면(WORKING_WEIGHT),
 * 같은 날 다시 고치면 한 줄, 하루 운동에도 반영, 잘못된 값은 400/404.
 */
class Reco3WorkingWeightApiTest : Reco3TestSupport() {
    @Autowired private lateinit var workingWeightRepository: RecoWorkingWeightRepository

    private fun v3User(prefix: String): User = athlete(prefix).also {
        switch.override("v2", "${it.id}")
        upperLowerPlan(it)
        benchHistory(it)
    }

    private fun stored(userId: Long) = workingWeightRepository.findAll().filter { it.userId == userId }

    @Test
    fun `v2 users get 404 and nothing is stored`() {
        val user = athlete("ww-v2")
        val r = putWorkingWeight(bench().id, """{"load_kg":80,"reps":5}""")
        assertEquals(404, r.status)
        assertTrue(stored(user.id).isEmpty())
        assertEquals(404, strengthApi().status)
    }

    @Test
    fun `saving returns the stored value, a recomputed rx and shows up as WORKING_WEIGHT`() {
        val user = v3User("ww-save")
        val before = ok(rxApi(bench().id)).path("suggested_weight").asDouble()

        val r = ok(putWorkingWeight(bench().id, """{"load_kg":85,"reps":5}"""))
        assertEquals(bench().id, r.path("exercise_id").asLong())
        assertEquals(85.0, r.path("load_kg").asDouble())
        assertEquals(5, r.path("reps").asInt())
        assertEquals(AppTime.currentUserDate(ZoneId.of("Asia/Seoul")).toString(), r.path("set_date").asText(), "사용자 시간대 날짜")
        val rx = r.path("rx")
        assertTrue(rx.isObject, "다시 계산한 처방: $r")
        assertTrue(rx.path("suggested_weight").asDouble() > before, "더 센 내 무게 → 처방이 오른다 ($before → ${rx.path("suggested_weight")})")
        assertTrue(rx.path("prescription_id").isNull, "미리보기 처방은 남기지 않는다")

        val item = ok(strengthApi()).path("items").first { it.path("exercise_id").asLong() == bench().id }
        assertEquals("WORKING_WEIGHT", item.path("source").asText())
        assertEquals(85.0, item.path("load_kg").asDouble())
        assertEquals(5, item.path("reps").asInt())
    }

    @Test
    fun `a second save on the same day overwrites the row`() {
        val user = v3User("ww-upsert")
        ok(putWorkingWeight(bench().id, """{"load_kg":70,"reps":8}"""))
        ok(putWorkingWeight(bench().id, """{"load_kg":72.5,"reps":6}"""))
        val rows = stored(user.id)
        assertEquals(1, rows.size, "사용자·종목·날짜마다 한 줄")
        assertEquals(72.5, rows.single().loadKg)
        assertEquals(6, rows.single().reps)
    }

    @Test
    fun `the day workout uses the saved working weight`() {
        v3User("ww-day")
        val r = ok(putWorkingWeight(dumbbellBench().id, """{"load_kg":26,"reps":8}"""))
        val day = ok(dayApi(1))
        val db = exerciseIn(day, dumbbellBench().id)
        assertEquals(r.path("rx").path("suggested_weight").asDouble(), db.path("suggested_weight").asDouble(), "같은 근거 → 같은 무게")
        assertEquals("PER_HAND", db.path("load_unit").asText())
    }

    @Test
    fun `invalid working weights are rejected`() {
        val user = v3User("ww-invalid")
        assertEquals(404, putWorkingWeight(9_999_999, """{"load_kg":50,"reps":5}""").status, "없는 종목")
        assertValidationError(putWorkingWeight(plank().id, """{"load_kg":10,"reps":5}"""), "시간 종목은 무게가 없다")
        assertValidationError(putWorkingWeight(bench().id, """{"load_kg":0,"reps":5}"""), "0kg")
        assertValidationError(putWorkingWeight(bench().id, """{"load_kg":-5,"reps":5}"""), "음수")
        assertValidationError(putWorkingWeight(bench().id, """{"load_kg":900,"reps":5}"""), "너무 무거움")
        assertValidationError(putWorkingWeight(bench().id, """{"load_kg":50,"reps":0}"""), "0회")
        assertValidationError(putWorkingWeight(bench().id, """{"load_kg":50,"reps":80}"""), "너무 많은 횟수")
        assertValidationError(putWorkingWeight(bench().id, """{"reps":5}"""), "무게 없음")
        assertTrue(stored(user.id).isEmpty())
    }

    @Test
    fun `without a plan or history the reco APIs still answer`() {
        val user = athlete("ww-noplan")
        switch.override("v2", "${user.id}")
        val rx = ok(rxApi(bench().id))
        assertEquals("TOTAL", rx.path("load_unit").asText())
        assertTrue(rx.path("suggested_weight").asDouble() >= 20.0, "기록이 없어도 빈 봉 이상: $rx")
        assertTrue(rx.path("ask_first_set").asBoolean(), "근거가 없으면 첫 세트를 묻는다")
        assertEquals(0, ok(strengthApi()).path("items").size())

        ok(putWorkingWeight(bench().id, """{"load_kg":40,"reps":10}"""))
        assertEquals(1, stored(user.id).size)
        assertEquals("WORKING_WEIGHT", ok(strengthApi()).path("items")[0].path("source").asText())
        assertEquals(404, dayApi(1).status, "하루 운동은 플랜이 있어야 한다")
    }
}
