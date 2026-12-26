package com.richjun.liftupai.domain.notification.service

import com.richjun.liftupai.domain.ai.proactive.ProactiveCoachService
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.chat.entity.ChatMessage
import com.richjun.liftupai.domain.chat.repository.ChatMessageRepository
import com.richjun.liftupai.domain.notification.entity.DayOfWeek
import com.richjun.liftupai.domain.notification.entity.NotificationSchedule
import com.richjun.liftupai.domain.notification.entity.NotificationSettings
import com.richjun.liftupai.domain.notification.entity.NotificationType
import com.richjun.liftupai.domain.notification.repository.NotificationScheduleRepository
import com.richjun.liftupai.domain.notification.repository.NotificationSettingsRepository
import com.richjun.liftupai.domain.notification.scheduler.PTMessageScheduler
import com.richjun.liftupai.domain.user.entity.UserSettings
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.domain.workout.repository.WorkoutSessionRepository
import com.richjun.liftupai.global.time.AppTime
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalTime
import java.util.Optional

/**
 * 코치 메시지를 꺼도(set_coach_messages false → aiMessages=false) 하루 한 번 운동 알림은 보통 문구로 간다.
 * 도구는 "운동 알림은 그대로"라고 말하는데, 운동 알림도 AI_MESSAGE 라 함께 꺼지고 있었다(2026-12-26).
 */
class PTCoachMessagesOffTest {
    private val user = User(id = 31L, email = "c@example.com", nickname = "코치끔").apply { lastLoginAt = AppTime.utcNow() }

    private fun schedule(name: String, id: Long = 1L) = NotificationSchedule(
        id = id, user = user, scheduleName = name, time = LocalTime.of(18, 30), message = "old", days = mutableSetOf(DayOfWeek.WED),
        notificationType = NotificationType.AI_MESSAGE, nextTriggerAt = AppTime.utcNow().minusMinutes(1),
    )

    // ── 스케줄러: 누구에게 무엇을 넘기나 ──

    private fun scheduled(aiMessages: Boolean?, workoutReminder: Boolean = true): Map<Long, Boolean> {
        val schedules = mockk<NotificationScheduleRepository>()
        val settings = mockk<NotificationSettingsRepository>()
        val sender = mockk<PTScheduledMessageService>(relaxed = true)
        every { schedules.findDueSchedules(any()) } returns listOf(schedule("workout_reminder", 1L), schedule("lunch_meal_check", 2L))
        every { settings.findByUser(user) } returns Optional.ofNullable(
            aiMessages?.let { NotificationSettings(user = user, aiMessages = it, workoutReminder = workoutReminder) }
        )
        val sent = mutableMapOf<Long, Boolean>()
        every { sender.sendScheduledPTMessage(any(), any()) } answers { sent[firstArg()] = secondArg(); Unit }
        PTMessageScheduler(schedules, settings, sender).processPTScheduledMessages()
        return sent
    }

    @Test
    fun `코치 메시지가 켜져 있으면 둘 다 평소대로 보낸다`() {
        assertThat(scheduled(aiMessages = true)).isEqualTo(mapOf(1L to false, 2L to false))
        assertThat(scheduled(aiMessages = null)).isEqualTo(mapOf(1L to false, 2L to false))
    }

    @Test
    fun `코치 메시지를 끄면 식사 체크는 빼고 운동 알림만 보통 알림으로 넘긴다`() {
        assertThat(scheduled(aiMessages = false)).isEqualTo(mapOf(1L to true))
    }

    @Test
    fun `운동 알림까지 꺼 두었으면 아무것도 보내지 않는다`() {
        assertThat(scheduled(aiMessages = false, workoutReminder = false)).isEmpty()
    }

    // ── 보내는 쪽: 보통 알림이면 코치 체크인(LLM)을 쓰지 않는다 ──

    private val schedules = mockk<NotificationScheduleRepository>(relaxed = true)
    private val userSettings = mockk<UserSettingsRepository>()
    private val profiles = mockk<com.richjun.liftupai.domain.user.repository.UserProfileRepository>()
    private val sessions = mockk<WorkoutSessionRepository>(relaxed = true)
    private val chats = mockk<ChatMessageRepository>()
    private val notifications = mockk<NotificationService>(relaxed = true)
    private val coach = mockk<ProactiveCoachService>()

    private val service = PTScheduledMessageService(
        userRepository = mockk(relaxed = true), userProfileRepository = profiles, userSettingsRepository = userSettings,
        notificationScheduleRepository = schedules, notificationHistoryRepository = mockk(relaxed = true), workoutSessionRepository = sessions,
        chatMessageRepository = chats, notificationService = notifications, ptMessageTemplates = PTMessageTemplates(),
        appEventRepository = mockk(relaxed = true), notificationDeviceRepository = mockk(relaxed = true), proactiveCoach = coach,
    )

    private fun send(name: String, plain: Boolean): ChatMessage? {
        val s = schedule(name)
        val saved = slot<ChatMessage>()
        every { schedules.findByIdForUpdate(1L) } returns s
        every { schedules.save(any<NotificationSchedule>()) } answers { firstArg() }
        every { userSettings.findByUser_Id(31L) } returns Optional.of(UserSettings(user = user, language = "ko"))
        every { profiles.findByUser(user) } returns Optional.empty()
        every { sessions.findByUserAndStartTimeAfter(user, any()) } returns emptyList()
        every { sessions.countByUserAndStatusAndDataQualityIsNull(user, SessionStatus.COMPLETED) } returns 2L
        every { chats.save(capture(saved)) } answers { firstArg() }
        every { chats.lastUserMessageAtSince(any(), any()) } returns null
        every { coach.enabledFor(user) } returns true
        every { coach.compose(user, any()) } returns ProactiveCoachService.Composed("코치 한마디", ProactiveCoachService.Kind.DAILY_CHECKIN, emptyList())
        service.sendScheduledPTMessage(1L, plain)
        return if (saved.isCaptured) saved.captured else null
    }

    @Test
    fun `보통 알림은 유료 사용자여도 코치 체크인 대신 운동 알림 문구와 시작 버튼`() {
        val msg = send("workout_reminder", plain = true)!!
        assertThat(msg.aiResponse).isNotEqualTo("코치 한마디").isNotBlank()
        assertThat(msg.actions).contains("START_TODAY_WORKOUT")
        verify(exactly = 0) { coach.compose(any(), any()) }
    }

    @Test
    fun `코치 메시지가 켜져 있으면 유료 사용자에게는 예전처럼 코치 체크인`() {
        assertThat(send("workout_reminder", plain = false)!!.aiResponse).isEqualTo("코치 한마디")
    }

    @Test
    fun `보통 알림 모드로 식사 체크가 넘어와도 보내지 않고 다음 시각으로 넘긴다`() {
        assertThat(send("lunch_meal_check", plain = true)).isNull()
        verify { notifications.recalculateNextTrigger(any()) }
    }
}
