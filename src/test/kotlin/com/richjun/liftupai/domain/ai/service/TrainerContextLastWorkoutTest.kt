package com.richjun.liftupai.domain.ai.service

import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.user.entity.UserSettings
import com.richjun.liftupai.domain.user.repository.UserProfileRepository
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.domain.workout.entity.WorkoutSession
import com.richjun.liftupai.domain.workout.repository.WorkoutSessionRepository
import com.richjun.liftupai.domain.workout.service.UserPlanService
import com.richjun.liftupai.global.time.AppTime
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Optional

/**
 * 코치가 보는 '마지막 운동'은 사용자 현지 날짜로 센다.
 *
 * 2026-12-25 유일한 유료 사용자(524, 도쿄)는 전날 18:54 JST 에 44분 운동했고, 다음 날 17:32 JST 에 코치가
 * "今日はすでに44分のトレーニングを完遂している"를 두 번 말해 사용자가 세 번 바로잡았다("だからやってないって").
 * 이 줄이 24시간 단위 경과(22.6시간 → 0일)로 'today' 라고 했다.
 */
class TrainerContextLastWorkoutTest {
    private val tokyo = ZoneId.of("Asia/Tokyo")

    @Test
    fun `524 — 전날 저녁 운동은 다음 날 저녁에 '어제'이고 오늘은 아직이라고 말한다`() {
        val line = TrainerContextBuilder.lastWorkoutLine(
            startUtc = LocalDateTime.of(2026, 12, 24, 9, 54), nowUtc = LocalDateTime.of(2026, 12, 25, 8, 32),
            zone = tokyo, minutes = 44, totalVolume = 3486.5,
        )
        assertThat(line).startsWith("- Last workout: yesterday (Thu 2026-12-24")
        assertThat(line).contains("44 min").contains("3486.5 kg")
        assertThat(line).contains("Nothing finished today yet")
        assertThat(line).doesNotContain("Last workout: today")
    }

    @Test
    fun `같은 현지 날짜면 오늘, 자정을 넘기면 1시간 반 뒤라도 어제`() {
        val sameDay = TrainerContextBuilder.lastWorkoutLine(
            LocalDateTime.of(2026, 12, 25, 9, 0), LocalDateTime.of(2026, 12, 25, 11, 0), tokyo, 50, null,
        )
        assertThat(sameDay).startsWith("- Last workout: today (Fri 2026-12-25").doesNotContain("Nothing finished today")

        // 23:00 JST 에 시작 → 00:30 JST 에 대화
        val pastMidnight = TrainerContextBuilder.lastWorkoutLine(
            LocalDateTime.of(2026, 12, 24, 14, 0), LocalDateTime.of(2026, 12, 24, 15, 30), tokyo, 30, null,
        )
        assertThat(pastMidnight).startsWith("- Last workout: yesterday (Thu 2026-12-24")
    }

    @Test
    fun `며칠 전은 현지 날짜 차이로 센다`() {
        val line = TrainerContextBuilder.lastWorkoutLine(
            LocalDateTime.of(2026, 12, 21, 9, 0), LocalDateTime.of(2026, 12, 24, 1, 0), tokyo, null, null,
        )
        assertThat(line).startsWith("- Last workout: 3 days ago (Mon 2026-12-21")
    }

    @Test
    fun `빌더가 이 줄을 쓴다 — 22시간 반 전 운동이 현지 어제면 TRAINING CONTEXT 에 'today' 가 없다`() {
        // 테스트를 도는 시각과 무관하게 '현지 지금 = 17:32'(524 와 같음)인 고정 오프셋 시간대를 만든다
        val now = AppTime.utcNow()
        var offsetMin = (17 * 60 + 32) - (now.hour * 60 + now.minute)
        if (offsetMin > 14 * 60) offsetMin -= 24 * 60
        if (offsetMin < -12 * 60) offsetMin += 24 * 60
        val zone = ZoneOffset.ofTotalSeconds(offsetMin * 60)

        val user = User(id = 524L, email = "n@example.com", nickname = "ナブラ")
        val last = WorkoutSession(id = 181L, user = user, startTime = now.minusHours(22).minusMinutes(38)).apply {
            status = SessionStatus.COMPLETED; duration = 44; totalVolume = 3486.5
        }
        val plans = mockk<UserPlanService>()
        val sessions = mockk<WorkoutSessionRepository>()
        val profiles = mockk<UserProfileRepository>()
        val settings = mockk<UserSettingsRepository>()
        every { plans.getActivePlan(524L) } returns null
        every { settings.findByUser_Id(524L) } returns Optional.of(UserSettings(user = user, language = "ja").apply { timeZone = zone.id })
        every { sessions.findByUserAndStartTimeAfter(user, any()) } returns listOf(last)
        every { sessions.countByUserAndStatus(user, SessionStatus.COMPLETED) } returns 9L
        every { sessions.findTopByUserOrderByStartTimeDesc(user) } returns last
        every { sessions.countByUserAndStartTimeAfter(user, any()) } returns 5L

        val block = TrainerContextBuilder(plans, sessions, profiles, settings).build(user, "ja").block

        assertThat(block).contains("- Last workout: yesterday (")
        assertThat(block).contains("Nothing finished today yet")
        assertThat(block).doesNotContain("Last workout: today")
    }
}
