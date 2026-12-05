package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.auth.entity.User
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * 건너뛴 Day 보충: 하체를 3주 안 했고 그 사이 상체를 3번 넘게 했으면, 상체 Day 에 스쿼트가 catch_up 으로 들어오고
 * 맨 뒤 고립 종목(사이드 레터럴)이 빠진다. 오늘 빼면 다시 안 나오고(하루 한 줄), v2 는 404, 잘못된 요청은 400.
 */
class Reco3CatchUpApiTest : Reco3TestSupport() {
    @Autowired private lateinit var dismissalRepository: RecoCatchUpDismissalRepository

    /** 하체 21일 전 1번, 상체는 그 뒤로 4번 */
    private fun skippedLegs(prefix: String, v3: Boolean = true): User {
        val user = athlete(prefix)
        if (v3) switch.override("v2", "${user.id}")
        upperLowerPlan(user)
        logSession(user, 21, Entry(squat(), 80.0, 6), Entry(deadlift(), 100.0, 5))
        for (d in listOf(15L, 11L, 7L, 3L)) {
            logSession(user, d, Entry(bench(), 60.0, 8), Entry(dumbbellBench(), 20.0, 10), Entry(lateralRaise(), 10.0, 12), Entry(plank(), 0.0, 45))
        }
        return user
    }

    private fun dismiss(body: String) = postJson("/api/v2/reco/catch-up/dismiss", body)

    @Test
    fun `a stale day type adds its main lift as catch-up and drops the last isolation`() {
        skippedLegs("cu-add")
        val day = ok(dayApi(1))
        val ids = day.path("exercises").map { it.path("exercise_id").asLong() }
        val squat = exerciseIn(day, squat().id)
        assertTrue(squat.path("catch_up").asBoolean(), "스쿼트가 보충 종목: $ids")
        assertTrue(squat.path("reason").path("text").asText().isNotBlank())
        assertFalse(lateralRaise().id in ids, "맨 뒤 고립 종목이 빠진다: $ids")
        assertTrue(plank().id in ids, "코어는 고립 종목이 있으면 남는다")
        assertTrue(day.path("exercises").filter { it.path("exercise_id").asLong() != squat().id }.none { it.path("catch_up").asBoolean() })
        val rx = prescriptionRepository.findById(squat.path("prescription_id").asLong()).orElseThrow()
        assertTrue(rx.catchUp, "처방에도 보충 표시")
    }

    @Test
    fun `dismissing removes the catch-up for today and is stored once`() {
        val user = skippedLegs("cu-dismiss")
        assertTrue(exerciseIn(ok(dayApi(1)), squat().id).path("catch_up").asBoolean())

        val r = ok(dismiss("""{"exercise_id":${squat().id}}"""))
        assertEquals(squat().id, r.path("exercise_id").asLong())
        assertTrue(r.path("dismissed_date").asText().matches(Regex("""\d{4}-\d{2}-\d{2}""")))
        ok(dismiss("""{"exercise_id":${squat().id}}"""))
        assertEquals(1, dismissalRepository.findAll().count { it.userId == user.id }, "같은 날 두 번 눌러도 한 줄")

        val ids = ok(dayApi(1)).path("exercises").map { it.path("exercise_id").asLong() }
        assertFalse(squat().id in ids, "오늘은 다시 넣지 않는다: $ids")
        assertTrue(lateralRaise().id in ids, "뺐던 고립 종목이 돌아온다: $ids")
    }

    @Test
    fun `v2 users get 404 and bad requests are 400`() {
        val v2 = skippedLegs("cu-v2", v3 = false)
        assertEquals(404, dismiss("""{"exercise_id":${squat().id}}""").status)
        assertTrue(dismissalRepository.findAll().none { it.userId == v2.id })
        val v2Day = ok(dayApi(1))
        assertFalse(v2Day.path("exercises")[0].has("catch_up"), "v2 응답은 그대로")

        skippedLegs("cu-bad")
        assertValidationError(dismiss("{}"), "exercise_id 없음")
        assertValidationError(dismiss("""{"exercise_id":9999999}"""), "없는 종목")
    }
}
