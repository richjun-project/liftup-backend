package com.richjun.liftupai.domain.reco3.facade

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.fasterxml.jackson.databind.ObjectMapper
import com.richjun.liftupai.domain.workout.dto.response.DayWorkoutResponse
import com.richjun.liftupai.domain.workout.service.PlanWorkoutEnricher
import com.richjun.liftupai.domain.workout.service.UserPlanService
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired

/**
 * v2 / shadow / v3 스위치: 기본 v2, 허용 목록, 모르는 값, shadow 기록·비교 로그, v3 엔진, 엔진 예외 → 그 요청만 v2, 되돌리기.
 */
class Reco3SwitchTest : Reco3TestSupport() {
    @Autowired private lateinit var userPlanService: UserPlanService
    @Autowired private lateinit var assembler: Reco3DayAssembler
    @Autowired private lateinit var enricher: PlanWorkoutEnricher
    @Autowired private lateinit var springMapper: ObjectMapper

    private fun rows(userId: Long) = prescriptionRepository.findAll().filter { it.userId == userId }

    /** 응답과 같은 직렬화(스프링 ObjectMapper)를 거친 JSON — 숫자 노드 종류(Int/Long)까지 HTTP 응답과 같게 문자열로 한 번 거친다 */
    private fun asJson(value: Any) = json.readTree(springMapper.writeValueAsString(value))

    /** v2 서비스가 직접 만든 응답(예전 컨트롤러가 내보내던 그대로) */
    private fun v2Json(userId: Long, day: Int) = asJson(userPlanService.getDayWorkoutV2(userId, day, null, "ko"))

    private fun <T> captureLogs(type: Class<*>, block: () -> T): Pair<T, List<ILoggingEvent>> {
        val logger = LoggerFactory.getLogger(type) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val oldLevel = logger.level
        logger.level = Level.INFO
        logger.addAppender(appender)
        try {
            return block() to appender.list.toList()
        } finally {
            logger.detachAppender(appender)
            logger.level = oldLevel
        }
    }

    @Test
    fun `configured default is v2 and the day response is the v2 service output with nothing recorded`() {
        assertEquals(Reco3Mode.V2, switch.globalMode())
        val user = athlete("sw-default")
        upperLowerPlan(user)
        benchHistory(user)
        assertEquals(Reco3Mode.V2, switch.modeFor(user.id))

        val day = ok(dayApi(1))
        assertFalse(day.has("engine_version"), "v2 응답에 v3 키가 섞이면 안 된다")
        assertFalse(day.path("exercises")[0].has("load_steps"))
        assertEquals(v2Json(user.id, 1), day)
        assertTrue(rows(user.id).isEmpty(), "v2 는 처방을 남기지 않는다")
    }

    @Test
    fun `allowlist parsing, unknown engine value and per-user modes`() {
        val listed = Reco3Switch("v2", " 7, 9;11 ")
        assertEquals(Reco3Mode.V3, listed.modeFor(7))
        assertEquals(Reco3Mode.V3, listed.modeFor(9))
        assertEquals(Reco3Mode.V3, listed.modeFor(11))
        assertEquals(Reco3Mode.V2, listed.modeFor(8))
        assertEquals(Reco3Mode.V2, listed.modeFor(null))

        val shadow = Reco3Switch(" SHADOW ", "7")
        assertEquals(Reco3Mode.V3, shadow.modeFor(7))
        assertEquals(Reco3Mode.SHADOW, shadow.modeFor(8))

        assertEquals(Reco3Mode.V2, Reco3Switch("v4", "").globalMode(), "모르는 값은 v2")
        assertEquals(Reco3Mode.V2, Reco3Switch("", "abc").modeFor(1), "숫자가 아닌 사용자 목록은 무시")
        assertTrue(Reco3Switch("v3", "").isV3(12345))
    }

    @Test
    fun `allowlisted user gets v3 while everyone else stays on v2`() {
        val a = athlete("sw-list-a")
        upperLowerPlan(a)
        benchHistory(a)
        val b = athlete("sw-list-b")
        upperLowerPlan(b)
        benchHistory(b)
        switch.override("v2", "${a.id}")

        loginAs(a)
        val dayA = ok(dayApi(1))
        assertEquals("3.0.0", dayA.path("engine_version").asText())
        assertTrue(rows(a.id).isNotEmpty())

        loginAs(b)
        val dayB = ok(dayApi(1))
        assertFalse(dayB.has("engine_version"))
        assertEquals(v2Json(b.id, 1), dayB)
        assertTrue(rows(b.id).isEmpty())
    }

    @Test
    fun `shadow outputs v2, records shadow prescriptions and writes a compare log`() {
        val user = athlete("sw-shadow")
        upperLowerPlan(user)
        benchHistory(user)
        switch.override("shadow")

        val (response, logs) = captureLogs(Reco3DayRouter::class.java) { dayApi(1) }
        val day = ok(response)
        assertFalse(day.has("engine_version"), "shadow 는 앱에 v2 를 보낸다")
        assertEquals(v2Json(user.id, 1), day)

        val saved = rows(user.id)
        assertTrue(saved.isNotEmpty(), "shadow 처방이 남아야 한다")
        assertTrue(saved.all { it.shadow }, "shadow 모드의 처방은 모두 shadow=true")
        val line = logs.map { it.formattedMessage }.firstOrNull { it.startsWith("[RECO3-SHADOW]") }
        assertTrue(line != null, "비교 로그가 있어야 한다: ${logs.map { it.formattedMessage }}")
        assertTrue(line!!.contains("user=${user.id}") && line.contains("day=1") && line.contains("loadDiff="), line)
        assertFalse(line.contains(user.email!!), "로그에는 사용자 id 만")
    }

    @Test
    fun `v3 globally serves the engine and records real prescriptions`() {
        val user = athlete("sw-v3")
        upperLowerPlan(user)
        benchHistory(user)
        switch.override("v3")

        val day = ok(dayApi(1))
        assertEquals("3.0.0", day.path("engine_version").asText())
        assertTrue(day.path("day_reason").path("code").asText().isNotBlank())
        val saved = rows(user.id)
        assertEquals(day.path("exercises").size(), saved.size)
        assertTrue(saved.none { it.shadow })
    }

    @Test
    fun `engine failure falls back to v2 for that request only`() {
        val user = athlete("sw-fallback")
        upperLowerPlan(user)
        benchHistory(user)
        switch.override("v3")
        allowedErrorLoggers += Reco3DayRouter::class.java.name

        val failing = mockk<Reco3Facade>()
        every { failing.load(any(), any(), any()) } throws IllegalStateException("engine exploded")
        val router = Reco3DayRouter(switch, failing, assembler, userPlanService, enricher)

        val (result, logs) = captureLogs(Reco3DayRouter::class.java) { router.dayWorkout(user.id, 1, null, "ko") }
        assertTrue(result is DayWorkoutResponse, "실패하면 v2 응답 모양: ${result.javaClass}")
        assertEquals(v2Json(user.id, 1), asJson(result))
        assertTrue(logs.any { it.level == Level.ERROR && it.formattedMessage.contains("[RECO3] day failed") })

        // 다음 요청(진짜 엔진)은 다시 v3
        val day = ok(dayApi(1))
        assertEquals("3.0.0", day.path("engine_version").asText())
    }

    @Test
    fun `rolling back to v2 needs no data change`() {
        val user = athlete("sw-rollback")
        upperLowerPlan(user)
        benchHistory(user)
        switch.override("v3")
        ok(dayApi(1))
        assertTrue(rows(user.id).isNotEmpty())

        switch.override("v2")
        val day = ok(dayApi(1))
        assertFalse(day.has("engine_version"))
        assertEquals(v2Json(user.id, 1), day, "v3 가 남긴 행이 있어도 v2 응답은 그대로")
        assertEquals(404, rxApi(bench().id).status, "v3 API 는 다시 닫힌다")
    }
}
