package com.richjun.liftupai.domain.ai.agent

import com.fasterxml.jackson.databind.ObjectMapper
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.reco3.facade.Reco3Facade
import com.richjun.liftupai.domain.reco3.facade.Reco3Loaded
import com.richjun.liftupai.domain.reco3.facade.Reco3Switch
import com.richjun.liftupai.domain.workout.dto.request.SetCurrentDayRequest
import com.richjun.liftupai.domain.workout.dto.response.DayWorkoutResponse
import com.richjun.liftupai.domain.workout.entity.UserWorkoutPlan
import com.richjun.liftupai.domain.workout.service.UserPlanService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId

/**
 * 2026-12-23 524(추천 v3): 홈은 회전 순서로 Day 5, 저장된 current_day 는 이미 4. "DAY4にしましょう" 에 도구가
 * 저장값과만 비교해 '이미 오늘'이라며 아무것도 안 바꿨고(changed=false), 코치는 홈에서 직접 Day 4 를 누르라고 떠넘겼다.
 * 도구는 사용자가 앱에서 보는 오늘 Day 와 비교하고, 보이는 Day 가 다르면 앱의 Day 고르기와 똑같이 저장해야 한다.
 */
class SetTodayWorkoutDayToolTest {
    private val user = mockk<User>(relaxed = true).also { every { it.id } returns 524L }
    private val ctx = CoachToolContext(user, "ja", ZoneId.of("Asia/Tokyo"), mockk(relaxed = true))
    private val args = ObjectMapper().readTree("""{"day":4}""")

    private fun plans(stored: Int): UserPlanService {
        val plan = mockk<UserWorkoutPlan>(relaxed = true)
        every { plan.currentDay } returns stored
        every { plan.totalDays } returns 5
        val service = mockk<UserPlanService>(relaxed = true)
        every { service.getActivePlan(524L) } returns plan
        every { service.getDayWorkout(524L, 4, any(), locale = any()) } returns
            DayWorkoutResponse(4, "プル", "PULL", 52, 1, emptyList())
        return service
    }

    private fun facade(shown: Int?): Reco3Facade {
        val loaded = mockk<Reco3Loaded>(relaxed = true)
        val f = mockk<Reco3Facade>()
        every { f.load(524L, "ja") } returns loaded
        every { f.effectiveDay(loaded) } returns shown
        return f
    }

    @Test
    fun `v3 홈이 Day 5 를 보이면 저장값이 4 여도 Day 4 를 오늘로 저장하고 바뀌었다고 답한다`() {
        val service = plans(stored = 4)
        val tool = SetTodayWorkoutDayTool(service, Reco3Switch("v3", ""), facade(shown = 5))
        val out = tool.run(ctx, args)
        verify(exactly = 1) { service.setCurrentDay(524L, SetCurrentDayRequest(4)) }
        assertEquals(true, out["changed"], out.toString())
        assertEquals(5, out["previous_day"])
        assertEquals(4, out["day"])
    }

    @Test
    fun `보이는 Day 와 저장값이 모두 같으면 아무것도 안 바꾼다`() {
        val service = plans(stored = 4)
        val out = SetTodayWorkoutDayTool(service, Reco3Switch("v3", ""), facade(shown = 4)).run(ctx, args)
        verify(exactly = 0) { service.setCurrentDay(any(), any()) }
        assertEquals(false, out["changed"])
        assertTrue((out["note"] as String).contains("already"))
    }

    @Test
    fun `보이는 Day 는 4 인데 저장값이 다르면 저장은 맞추되 사용자에겐 바뀐 것이 아니다`() {
        val service = plans(stored = 3)
        val out = SetTodayWorkoutDayTool(service, Reco3Switch("v3", ""), facade(shown = 4)).run(ctx, args)
        verify(exactly = 1) { service.setCurrentDay(524L, SetCurrentDayRequest(4)) }
        assertEquals(false, out["changed"])
    }

    @Test
    fun `v2 사용자·엔진 실패는 예전처럼 저장값과 비교한다`() {
        val v2 = plans(stored = 4)
        val f = mockk<Reco3Facade>()
        val out = SetTodayWorkoutDayTool(v2, Reco3Switch("v2", ""), f).run(ctx, args)
        verify(exactly = 0) { v2.setCurrentDay(any(), any()) }
        verify(exactly = 0) { f.load(any(), any()) }
        assertFalse(out["changed"] as Boolean)

        val failing = mockk<Reco3Facade>()
        every { failing.load(any(), any()) } throws IllegalStateException("boom")
        val v3 = plans(stored = 2)
        val out2 = SetTodayWorkoutDayTool(v3, Reco3Switch("v3", ""), failing).run(ctx, args)
        verify(exactly = 1) { v3.setCurrentDay(524L, SetCurrentDayRequest(4)) }
        assertEquals(2, out2["previous_day"])
        assertTrue(out2["changed"] as Boolean)
    }
}
