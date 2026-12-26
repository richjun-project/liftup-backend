package com.richjun.liftupai.domain.notification.service

import com.richjun.liftupai.domain.ai.proactive.ProactiveCoachService
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.chat.entity.ChatMessage
import com.richjun.liftupai.domain.chat.repository.ChatMessageRepository
import com.richjun.liftupai.domain.notification.entity.DayOfWeek
import com.richjun.liftupai.domain.notification.entity.NotificationSchedule
import com.richjun.liftupai.domain.notification.entity.NotificationType
import com.richjun.liftupai.domain.notification.repository.NotificationScheduleRepository
import com.richjun.liftupai.domain.user.entity.UserSettings
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.domain.workout.entity.WorkoutSession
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
 * 운동 알림은 지금 운동 중이거나 오늘 이미 끝낸 사람에게 "시작할까?"를 보내지 않는다.
 * 2026-12-15·16: 첫 유료 사용자(524)가 이틀 다 운동 중(시작 10분·33분 뒤)에 "今すぐ始めるか？" 알림을 받았다.
 */
class PTWorkoutTodaySkipTest {
    private val schedules = mockk<NotificationScheduleRepository>(relaxed = true)
    private val settings = mockk<UserSettingsRepository>()
    private val profiles = mockk<com.richjun.liftupai.domain.user.repository.UserProfileRepository>()
    private val sessions = mockk<WorkoutSessionRepository>(relaxed = true)
    private val chats = mockk<ChatMessageRepository>()
    private val notifications = mockk<NotificationService>(relaxed = true)
    private val coach = mockk<ProactiveCoachService>()
    private val user = User(id = 24L, email = "p@example.com", nickname = "ナブラ").apply { lastLoginAt = AppTime.utcNow() }

    private val service = PTScheduledMessageService(
        userRepository = mockk(relaxed = true), userProfileRepository = profiles, userSettingsRepository = settings,
        notificationScheduleRepository = schedules, notificationHistoryRepository = mockk(relaxed = true), workoutSessionRepository = sessions,
        chatMessageRepository = chats, notificationService = notifications, ptMessageTemplates = PTMessageTemplates(),
        appEventRepository = mockk(relaxed = true), notificationDeviceRepository = mockk(relaxed = true), proactiveCoach = coach,
    )

    private fun session(status: SessionStatus, startedMinutesAgo: Long, quality: String? = null) =
        WorkoutSession(id = 166L, user = user, startTime = AppTime.utcNow().minusMinutes(startedMinutesAgo)).apply { this.status = status; dataQuality = quality }

    /** 보낸 채팅 메시지. 건너뛰었으면 null — 그때도 다음 시각으로 넘겼는지 본다 */
    private fun send(today: List<WorkoutSession>, hasSet: Boolean = true, pro: Boolean = false, coachText: String? = "今日の19セット、合計3,101kgは見事だ。", name: String = "workout_reminder", talkedSecondsAgo: Long? = null): ChatMessage? {
        val schedule = NotificationSchedule(
            user = user, scheduleName = name, time = LocalTime.of(18, 30), message = "old", days = mutableSetOf(DayOfWeek.WED),
            notificationType = NotificationType.AI_MESSAGE, nextTriggerAt = AppTime.utcNow().minusMinutes(1),
        )
        val saved = slot<ChatMessage>()
        every { schedules.findByIdForUpdate(1L) } returns schedule
        every { schedules.save(any<NotificationSchedule>()) } answers { firstArg() }
        // 현지 날짜 경계에 걸려 테스트가 흔들리지 않게 '지금이 낮 12시'인 시간대를 쓴다
        val hour = AppTime.utcNow().hour
        val zone = java.time.ZoneOffset.ofHours(if (12 - hour < -11) 12 - hour + 24 else 12 - hour).id
        every { settings.findByUser_Id(24L) } returns Optional.of(UserSettings(user = user, language = "ja").apply { timeZone = zone })
        every { profiles.findByUser(user) } returns Optional.empty()
        every { sessions.findByUserAndStartTimeAfter(user, any()) } returns today
        every { sessions.hasCompletedSet(166L) } returns hasSet
        every { sessions.countByUserAndStatusAndDataQualityIsNull(user, SessionStatus.COMPLETED) } returns 2L
        every { chats.save(capture(saved)) } answers { firstArg() }
        every { chats.lastUserMessageAtSince(user, any()) } returns talkedSecondsAgo?.let { AppTime.utcNow().minusSeconds(it) }
        every { coach.enabledFor(user) } returns pro
        every { coach.compose(user, any()) } returns coachText?.let { ProactiveCoachService.Composed(it, ProactiveCoachService.Kind.DAILY_CHECKIN, emptyList()) }
        service.sendScheduledPTMessage(1L)
        if (!saved.isCaptured) {
            verify { notifications.recalculateNextTrigger(schedule) }
            verify { schedules.save(schedule) }
        }
        return if (saved.isCaptured) saved.captured else null
    }

    @Test
    fun `지금 운동 중이면 유료 사용자에게도 보내지 않는다`() {
        assertThat(send(listOf(session(SessionStatus.IN_PROGRESS, 33)), pro = true)).isNull()
        assertThat(send(listOf(session(SessionStatus.IN_PROGRESS, 33)))).isNull()
    }

    /**
     * 2026-12-22 18:29:31 JST 524 가 운동을 시작하고 첫 세트(18:33) 전인 47초 뒤 "ホーム画面から再開して今すぐ取り掛かれるか？"
     * — 세트가 하나라도 있어야 '운동 중'으로 봐서, 시작하고 몸 푸는 몇 분은 막지 못했다.
     */
    @Test
    fun `방금 시작해 첫 세트 전이면 보내지 않는다`() {
        assertThat(send(listOf(session(SessionStatus.IN_PROGRESS, 1)), hasSet = false, pro = true)).isNull()
        assertThat(send(listOf(session(SessionStatus.IN_PROGRESS, 10)), hasSet = false)).isNull()
    }

    @Test
    fun `세트를 하나도 안 누르고 나간 세션·오래된 진행 중 세션은 알림을 막지 않는다`() {
        assertThat(send(listOf(session(SessionStatus.IN_PROGRESS, 22)), hasSet = false)).isNotNull()
        assertThat(send(listOf(session(SessionStatus.IN_PROGRESS, 300)))).isNotNull()
    }

    @Test
    fun `오늘 끝냈으면 무료는 보내지 않고, 유료는 오늘 기록으로 한마디 — 시작 버튼 없이`() {
        val done = listOf(session(SessionStatus.COMPLETED, 60))
        assertThat(send(done)).isNull()
        val praise = send(done, pro = true)!!
        assertThat(praise.aiResponse).contains("3,101kg")
        assertThat(praise.actions).isNullOrEmpty()
        assertThat(send(done, pro = true, coachText = null)).`as`("한마디를 못 만들면 '오늘은 Day N' 문구로 돌아가지 않는다").isNull()
    }

    @Test
    fun `오늘 안 했거나 몇 초 만에 넘긴 완료면 예전처럼 보낸다`() {
        assertThat(send(emptyList())).isNotNull()
        assertThat(send(listOf(session(SessionStatus.COMPLETED, 60, quality = "IMPLAUSIBLE")))).isNotNull()
        assertThat(send(listOf(session(SessionStatus.COMPLETED, 60 * 25)))).`as`("어제 운동").isNotNull()
    }

    @Test
    fun `점심 식단 체크는 운동 여부와 상관없다`() {
        assertThat(send(listOf(session(SessionStatus.COMPLETED, 60)), name = "lunch_meal_check")).isNotNull()
    }

    @Test
    fun `방금 코치와 얘기하던 유료 사용자에게는 예약 체크인을 끼워 넣지 않는다`() {
        // 2026-12-25 18:30 JST 524: "今日はクリスマスなのでいっぱい食べます" 12초 뒤 "今日やり切るしかない、今すぐ始めるか？"
        assertThat(send(emptyList(), pro = true, coachText = "今日はDay5、最初はスクワット45kgだ。今すぐ始めるか？", talkedSecondsAgo = 12)).isNull()
        verify(exactly = 0) { coach.compose(user, any()) }
    }

    @Test
    fun `방금 코치와 얘기했으면 무료 사용자의 운동 알림도 식사 체크도 이번 회차는 건너뛴다`() {
        assertThat(send(emptyList(), talkedSecondsAgo = 60 * 20)).isNull()
        assertThat(send(emptyList(), name = "dinner_meal_check", talkedSecondsAgo = 60)).isNull()
    }

    @Test
    fun `코치와 마지막으로 얘기한 지 30분이 넘었거나 얘기한 적이 없으면 예전처럼 보낸다`() {
        assertThat(send(emptyList(), pro = true, talkedSecondsAgo = null)).isNotNull
        // 조회 범위(30분) 밖의 대화는 저장소가 null 을 준다 — 조회 시작 시각이 30분 전인지 본다
        val since = slot<java.time.LocalDateTime>()
        verify { chats.lastUserMessageAtSince(user, capture(since)) }
        assertThat(java.time.Duration.between(since.captured, AppTime.utcNow()).toMinutes()).isBetween(29L, 30L)
    }
}
