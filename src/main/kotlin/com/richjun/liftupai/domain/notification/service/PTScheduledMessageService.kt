package com.richjun.liftupai.domain.notification.service

import com.richjun.liftupai.domain.analytics.AppEventRepository
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.auth.repository.UserRepository
import com.richjun.liftupai.domain.chat.entity.ChatAction
import com.richjun.liftupai.domain.chat.entity.ChatMessage
import com.richjun.liftupai.domain.chat.entity.MessageStatus
import com.richjun.liftupai.domain.chat.entity.MessageType
import com.richjun.liftupai.domain.chat.repository.ChatMessageRepository
import com.richjun.liftupai.domain.notification.entity.*
import com.richjun.liftupai.domain.notification.util.NotificationLocalization
import com.richjun.liftupai.domain.notification.util.NotificationScheduleTimeCalculator
import com.richjun.liftupai.domain.notification.util.PtMessagePolicy
import com.richjun.liftupai.domain.notification.repository.NotificationDeviceRepository
import com.richjun.liftupai.domain.notification.repository.NotificationHistoryRepository
import com.richjun.liftupai.domain.notification.repository.NotificationScheduleRepository
import com.richjun.liftupai.domain.user.entity.PTStyle
import com.richjun.liftupai.domain.user.repository.UserProfileRepository
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.domain.workout.repository.WorkoutSessionRepository
import com.richjun.liftupai.domain.workout.service.FirstSessionRule
import com.richjun.liftupai.global.exception.ResourceNotFoundException
import com.richjun.liftupai.global.time.AppTime
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalTime

@Service
@Transactional
class PTScheduledMessageService(
    private val userRepository: UserRepository,
    private val userProfileRepository: UserProfileRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val notificationScheduleRepository: NotificationScheduleRepository,
    private val notificationHistoryRepository: NotificationHistoryRepository,
    private val workoutSessionRepository: WorkoutSessionRepository,
    private val chatMessageRepository: ChatMessageRepository,
    private val notificationService: NotificationService,
    private val ptMessageTemplates: PTMessageTemplates,
    private val appEventRepository: AppEventRepository,
    private val notificationDeviceRepository: NotificationDeviceRepository,
    /** 첫 운동 전 사용자의 운동 알림을 그 사람의 오늘 플랜으로(2026-11-14). 없으면 예전 문구 — 단위 테스트 */
    private val firstWorkoutReminder: FirstWorkoutReminderComposer? = null,
    private val appEventService: com.richjun.liftupai.domain.analytics.AppEventService? = null,
    /** 유료 구독자는 운동 알림 대신 코치가 실제 데이터로 먼저 거는 한마디(2026-11-21) — 없으면 예전 문구 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private val proactiveCoach: com.richjun.liftupai.domain.ai.proactive.ProactiveCoachService? = null,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    /**
     * 호출자 트랜잭션과 분리해서 재생성한다. 여기서 실패해도 호출자의 커밋(예: 언어 설정 저장)이
     * rollback-only 로 오염되지 않는다.
     */
    @org.springframework.transaction.annotation.Transactional(
        propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW
    )
    fun recreatePTSchedulesInNewTransaction(userId: Long) = createPTSchedulesForUser(userId)

    /**
     * 사용자의 PT 스타일에 맞는 스케줄 메시지 생성
     */
    fun createPTSchedulesForUser(userId: Long) {
        val locale = resolveLocale(userId)
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException(NotificationLocalization.message("error.user_not_found", locale)) }

        val profile = userProfileRepository.findByUser(user)
            .orElseThrow { ResourceNotFoundException(NotificationLocalization.message("error.profile_not_found", locale)) }

        val settings = userSettingsRepository.findByUser(user).orElse(null)

        val preferredWorkoutTime = parseWorkoutTime(
            settings?.preferredWorkoutTime ?: profile.preferredWorkoutTime ?: "evening"
        )

        logger.info("Creating PT schedules for user ${user.id}")

        // 기존 스케줄 삭제
        deleteExistingPTSchedules(user)

        // 1. 아침 식사 체크 (07:30)
        createSchedule(
            user = user,
            scheduleName = "morning_meal_check",
            time = LocalTime.of(7, 30),
            message = ptMessageTemplates.getMorningMealMessage(locale),
            days = getAllDays()
        )

        // 2. 점심 식사 체크 (12:30)
        createSchedule(
            user = user,
            scheduleName = "lunch_meal_check",
            time = LocalTime.of(12, 30),
            message = ptMessageTemplates.getLunchMealMessage(locale),
            days = getAllDays()
        )

        // 3. 운동 30분 전 알림
        val workoutReminderTime = preferredWorkoutTime.minusMinutes(30)
        createSchedule(
            user = user,
            scheduleName = "workout_reminder",
            time = workoutReminderTime,
            message = ptMessageTemplates.getWorkoutReminderMessage(locale),
            days = getAllDays()
        )

        // 4. 저녁 식사 관리 (19:00)
        createSchedule(
            user = user,
            scheduleName = "dinner_meal_check",
            time = LocalTime.of(19, 0),
            message = ptMessageTemplates.getDinnerMealMessage(locale),
            days = getAllDays()
        )

        // 5. 수면 준비 메시지 (22:00)
        createSchedule(
            user = user,
            scheduleName = "sleep_prep",
            time = LocalTime.of(22, 0),
            message = ptMessageTemplates.getSleepPrepMessage(locale),
            days = getAllDays()
        )

        logger.info("Successfully created 5 PT schedules for user ${user.id}")
    }

    /**
     * PT 스타일 변경 시 스케줄 재생성
     */
    fun updatePTSchedulesForStyleChange(userId: Long, newStyle: PTStyle) {
        logger.info("Updating PT schedules for user $userId with new style $newStyle")
        val locale = resolveLocale(userId)

        // 사용자 프로필 조회
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException(NotificationLocalization.message("error.user_not_found", locale)) }

        val profile = userProfileRepository.findByUser(user)
            .orElseThrow { ResourceNotFoundException(NotificationLocalization.message("error.profile_not_found", locale)) }

        // PT 스타일 업데이트
        profile.ptStyle = newStyle
        profile.updatedAt = AppTime.utcNow()
        userProfileRepository.save(profile)

        logger.info("PT style updated to $newStyle for user $userId")

        // 스케줄 재생성
        createPTSchedulesForUser(userId)
    }

    /**
     * 스케줄 ID로 조회하여 메시지 저장 + FCM 전송
     * 비관적 잠금으로 중복 발송 방지
     * [plainReminder] = 코치 메시지를 끈 사용자. 운동 알림만 코치 체크인(LLM) 없이 보통 문구로 보낸다.
     */
    fun sendScheduledPTMessage(scheduleId: Long, plainReminder: Boolean = false) {
        // 비관적 잠금으로 조회 — 다른 스케줄러 스레드와 동시 처리 방지
        val schedule = notificationScheduleRepository.findByIdForUpdate(scheduleId)
        if (schedule == null) {
            logger.warn("[PTMessage] Schedule $scheduleId not found, skipping")
            return
        }

        // 이미 처리된 스케줄인지 확인 (nextTriggerAt이 미래이면 이미 처리됨)
        val now = AppTime.utcNow()
        if (schedule.nextTriggerAt != null && schedule.nextTriggerAt!!.isAfter(now)) {
            logger.info("[PTMessage] Schedule $scheduleId already processed (nextTriggerAt=${schedule.nextTriggerAt}), skipping")
            return
        }

        if (plainReminder && schedule.scheduleName != PtMessagePolicy.WORKOUT_REMINDER) {
            skip(schedule, "coach messages off")
            return
        }

        val daysInactive = daysSinceLastActivity(schedule.user, now)
        // 식사 체크일 때만 센다(운동 알림은 문구를 고를 때 resolveTemplateMessage 가 따로 센다)
        val firstWorkoutPending = PtMessagePolicy.isMealCheck(schedule.scheduleName) &&
            workoutSessionRepository.countByUserAndStatusAndDataQualityIsNull(schedule.user, SessionStatus.COMPLETED) == 0L
        if (!PtMessagePolicy.shouldSend(schedule.scheduleName, daysInactive, firstWorkoutPending)) {
            schedule.nextTriggerAt = notificationService.recalculateNextTrigger(schedule)
            notificationScheduleRepository.save(schedule)
            logger.debug("[PTMessage] Skipped schedule $scheduleId (${schedule.scheduleName}) for user ${schedule.user.id}, inactive ${daysInactive}d")
            return
        }

        // 2026-12-15·16 첫 유료 사용자(524)는 이틀 다 운동 중(10분째·33분째)에 "지금 바로 시작할까?" 알림을 받았다
        val today = if (schedule.scheduleName == PtMessagePolicy.WORKOUT_REMINDER) workoutToday(schedule.user, now) else WorkoutToday.NOT_YET
        // 오늘 끝낸 유료 사용자는 코치 체크인이 오늘 기록으로 칭찬·회복을 말한다(ProactiveCoachService) — 그 밖엔 할 말이 없다
        val coachCanPraise = !plainReminder && today == WorkoutToday.DONE && runCatching { proactiveCoach?.enabledFor(schedule.user) }.getOrNull() == true
        if (today == WorkoutToday.TRAINING_NOW || (today == WorkoutToday.DONE && !coachCanPraise)) {
            skip(schedule, "workout today: $today")
            return
        }

        // 방금까지 코치와 얘기하던 사람에게 예약된 한마디를 끼워 넣지 않는다. 2026-12-25 18:30 JST 유일한 유료 사용자(524)가
        // "今日はクリスマスなのでいっぱい食べます"라고 쓴 12초 뒤 체크인 "今日やり切るしかない、今すぐ始めるか？"가 갔다 — 방금 한 말을
        // 못 들은 것처럼 읽힌다. 대화 중이면 코치는 채팅에서 바로 답하고 있으니 이번 회차는 넘긴다(다음 날 같은 시각엔 다시 간다).
        val talkedAt = runCatching { chatMessageRepository.lastUserMessageAtSince(schedule.user, now.minusMinutes(LIVE_CHAT_MINUTES)) }
            .onFailure { logger.warn("[PTMessage] live-chat check failed user={}: {}", schedule.user.id, it.message) }.getOrNull()
        if (talkedAt != null) {
            skip(schedule, "talking with the coach (last message ${java.time.Duration.between(talkedAt, now).seconds}s ago)")
            return
        }

        // 푸시가 닿을 곳이 없으면 만들지 않는다. 2026-11 로그: 48시간 코칭 13통 중 4통이 Google 테스트 기기,
        // 3통이 활성 기기 없는 휴면 사용자 — 채팅 메시지와 알림 기록만 쌓여 '보낸 푸시' 지표를 부풀렸다.
        val unreachable = when {
            appEventRepository.existsByUserIdAndTestDeviceTrue(schedule.user.id) -> "test device"
            PtMessagePolicy.reachesOnlyByPush(daysInactive) &&
                notificationDeviceRepository.findActiveDevicesByUser(schedule.user).isEmpty() -> "no active device"
            else -> null
        }
        if (unreachable != null) {
            skip(schedule, unreachable)
            return
        }

        try {
            // 발송 시점에 템플릿을 다시 읽는다.
            // schedule.message는 스케줄 생성 시점의 스냅샷이라, 템플릿 문구를 고쳐도
            // 이미 생성된 행은 옛 문구를 그대로 보낸다(2026-04 생성 행이 9월까지 옛 문구 발송).
            val resolved = when {
                coachCanPraise -> proactiveCheckin(schedule.user)
                plainReminder -> Resolved(resolveTemplateMessage(schedule))
                else -> resolveMessage(schedule)
            }
            val body = resolved?.text
            if (body == null) {
                // 오늘 운동을 끝낸 사람에게 예전 문구("오늘은 Day N 차례")로 돌아가면 안 된다
                skip(schedule, "workout today: $today, no check-in text")
                return
            }

            // 1. ChatMessage에 저장 (채팅 히스토리에 표시)
            // 사용자가 오늘 못 한다고 말해 둔 날이면 운동 시작 버튼을 붙이지 않는다(코치 한마디도 쉬라고 한다)
            val actions = if (coachCanPraise || resolved.restDay) emptyList() else actionsFor(schedule.scheduleName)
            val chatMessage = ChatMessage(
                user = schedule.user,
                userMessage = "",
                aiResponse = body,
                messageType = MessageType.SYSTEM,
                status = MessageStatus.COMPLETED,
                actions = ChatAction.join(actions)
            )
            chatMessageRepository.save(chatMessage)
            logger.info("[PTMessage] ChatMessage saved for user ${schedule.user.id}, schedule $scheduleId")

            // 2. 저장된 스냅샷이 낡았으면 갱신해 두 번 다시 옛 문구가 나가지 않게 한다
            if (schedule.message != body) {
                logger.info("[PTMessage] Stale snapshot replaced for schedule $scheduleId")
                schedule.message = body
            }

            // 3. FCM 전송 및 NotificationHistory 저장 (nextTriggerAt 선갱신 포함)
            notificationService.sendScheduledNotificationWithFcm(
                schedule, body,
                extraData = actions.firstOrNull()?.let { mapOf("action" to it.name) } ?: emptyMap()
            )

            logger.info("[PTMessage] PT message sent and saved to chat for user ${schedule.user.id}")
        } catch (e: Exception) {
            logger.error("[PTMessage] Failed to send PT message for schedule ${schedule.id}: ${e.message}", e)
        }
    }

    /** 보낼 문구. [restDay] = 코치 한마디가 '오늘은 못 한다고 했지'로 쓰인 날 */
    private data class Resolved(val text: String, val restDay: Boolean = false)

    private enum class WorkoutToday { NOT_YET, TRAINING_NOW, DONE }

    /**
     * 사용자 현지 오늘, 운동을 이미 끝냈는가 / 지금 하고 있는가.
     * 세트를 하나도 안 누른 세션은 '하는 중'이 아니고(열어 보고 나간 사람 — 알림이 필요하다), 몇 초 만에 넘긴 완료(dataQuality)도 '끝냈다'가 아니다.
     * 조회가 실패하면 예전처럼 보낸다.
     */
    private fun workoutToday(user: User, now: java.time.LocalDateTime): WorkoutToday = runCatching {
        val zone = AppTime.resolveZoneId(userSettingsRepository.findByUser_Id(user.id).orElse(null)?.timeZone)
        val sessions = workoutSessionRepository.findByUserAndStartTimeAfter(user, now.minusHours(38))
        when {
            // 방금 시작한 세션은 세트 전이어도 운동 중이다(2026-12-22 524 — 시작 47초 뒤 "지금 시작할까?"). 세트 없이 15분이 지나면 나간 것으로 본다
            sessions.any {
                it.status == SessionStatus.IN_PROGRESS && it.startTime.isAfter(now.minusHours(TRAINING_NOW_HOURS)) &&
                    (it.startTime.isAfter(now.minusMinutes(JUST_STARTED_MINUTES)) || workoutSessionRepository.hasCompletedSet(it.id))
            } -> WorkoutToday.TRAINING_NOW
            com.richjun.liftupai.domain.ai.service.TrainedToday.finishedToday(sessions, zone).any { it.dataQuality == null } -> WorkoutToday.DONE
            else -> WorkoutToday.NOT_YET
        }
    }.onFailure { logger.warn("[PTMessage] workout-today check failed user={}: {}", user.id, it.message) }.getOrDefault(WorkoutToday.NOT_YET)

    /** 이번 회차는 보내지 않고 다음 시각으로 넘긴다 */
    private fun skip(schedule: NotificationSchedule, reason: String) {
        schedule.nextTriggerAt = notificationService.recalculateNextTrigger(schedule)
        notificationScheduleRepository.save(schedule)
        logger.info("[PTMessage] Skipped schedule ${schedule.id} (${schedule.scheduleName}) for user ${schedule.user.id}: $reason")
    }

    /**
     * 마지막 활동(로그인·토큰 갱신) 이후 지난 일수. 로그인 기록이 없으면 가입일 기준.
     * 액세스 토큰이 1시간짜리라 앱을 열 때마다 리프레시가 일어나고, 리프레시가 lastLoginAt 을 갱신한다.
     */
    private fun daysSinceLastActivity(user: User, now: java.time.LocalDateTime): Long {
        val lastActivity = user.lastLoginAt ?: user.joinDate
        return java.time.Duration.between(lastActivity, now).toDays().coerceAtLeast(0)
    }

    /**
     * scheduleName으로 현재 템플릿 문구를 다시 해석한다.
     * 알려진 PT 스케줄이 아니면(사용자 정의 스케줄 등) 저장된 message를 그대로 쓴다.
     */
    private fun resolveMessage(schedule: NotificationSchedule): Resolved =
        if (schedule.scheduleName == "workout_reminder") proactiveCheckin(schedule.user) ?: Resolved(resolveTemplateMessage(schedule))
        else Resolved(resolveTemplateMessage(schedule))

    private fun resolveTemplateMessage(schedule: NotificationSchedule): String {
        val locale = resolveLocale(schedule.user.id)
        // 사용자가 고른 트레이너 말투로 보낸다(예전엔 모두 기본 문구였다).
        val profile = userProfileRepository.findByUser(schedule.user).orElse(null)
        val style = profile?.ptStyle?.name
        return when (schedule.scheduleName) {
            "morning_meal_check" -> ptMessageTemplates.getMorningMealMessage(locale, style)
            "lunch_meal_check" -> ptMessageTemplates.getLunchMealMessage(locale, style)
            "workout_reminder" -> run {
                // 2026-09 실측: 최근 30일 실가입 23명 중 세트를 하나라도 완료한 사람이 0명이었다.
                // 첫 운동 전인 사용자에게는 "한 세트만" 으로 문턱을 낮춘 문구를 보낸다.
                // 문구가 "30분 안쪽으로 짜 놨어요"라 첫 세션 규칙 밖(상급·전문가 — 저장된 시간 그대로)이면 보통 알림.
                // 2026-11-14: 첫 운동 전이면 수준과 무관하게 오늘 첫 종목·실제 예상 시간·장소(기구 없음)를 넣은 문구 —
                // 실제 분을 쓰니 상급·전문가(304)에게도 참이다. 플랜이 없거나 실패하면 예전 규칙 그대로.
                // 2026-11-18: 첫 운동을 끝낸 사람도 일반 문구 대신 오늘 Day·첫 종목·시간(FirstWorkoutReminderComposer.composeNext).
                val firstPending = workoutSessionRepository.countByUserAndStatusAndDataQualityIsNull(schedule.user, SessionStatus.COMPLETED) == 0L
                (if (firstPending) personalizedFirstWorkout(schedule.user, locale) else personalizedNextWorkout(schedule.user, locale))
                    ?: if (firstPending && FirstSessionRule.appliesTo(profile?.experienceLevel)) {
                        ptMessageTemplates.getFirstWorkoutMessage(locale, style)
                    } else {
                        ptMessageTemplates.getWorkoutReminderMessage(locale, style)
                    }
            }
            "dinner_meal_check" -> ptMessageTemplates.getDinnerMealMessage(locale, style)
            "sleep_prep" -> ptMessageTemplates.getSleepPrepMessage(locale, style)
            else -> schedule.message
        }
    }

    /** 유료 구독자의 매일 체크인(LLM). 못 쓰면 null → 예전 개인화·템플릿 문구 */
    private fun proactiveCheckin(user: User): Resolved? {
        val coach = proactiveCoach?.takeIf { it.enabledFor(user) } ?: return null
        val composed = runCatching { coach.compose(user, com.richjun.liftupai.domain.ai.proactive.ProactiveCoachService.Kind.DAILY_CHECKIN) }
            .onFailure { logger.warn("[PTMessage] proactive check-in failed user={}: {}", user.id, it.message) }.getOrNull()
        runCatching { appEventService?.recordServer(user.id, "coach_proactive", mapOf("kind" to "daily", "result" to if (composed != null) "sent" else "fallback")) }
        return composed?.let { Resolved(it.text, it.restDay) }
    }

    private fun personalizedFirstWorkout(user: User, locale: String): String? {
        val composer = firstWorkoutReminder ?: return null
        val composed = runCatching { composer.compose(user, locale) }
            .onFailure { logger.warn("[PTMessage] personalized first-workout reminder failed user={}: {}", user.id, it.message) }
            .getOrNull() ?: return null
        runCatching { appEventService?.recordServer(user.id, "coach_reminder_personalized", mapOf("variant" to composed.variant, "minutes" to composed.minutes)) }
        return composed.text
    }

    private fun personalizedNextWorkout(user: User, locale: String): String? {
        val composer = firstWorkoutReminder ?: return null
        val composed = runCatching { composer.composeNext(user, locale) }
            .onFailure { logger.warn("[PTMessage] personalized next-workout reminder failed user={}: {}", user.id, it.message) }
            .getOrNull() ?: return null
        runCatching { appEventService?.recordServer(user.id, "coach_reminder_personalized", mapOf("variant" to composed.variant, "minutes" to composed.minutes)) }
        return composed.text
    }

    /** 알림·채팅 메시지 아래 버튼: 운동 알림은 오늘 운동, 식사 체크는 식단 기록으로 바로 간다. */
    private fun actionsFor(scheduleName: String): List<ChatAction> = when (scheduleName) {
        "workout_reminder" -> listOf(ChatAction.START_TODAY_WORKOUT)
        "morning_meal_check", "lunch_meal_check", "dinner_meal_check" -> listOf(ChatAction.OPEN_MEAL_LOG)
        else -> emptyList()
    }

    /**
     * 컨텍스트 기반 메시지 생성 (운동 이력 참고)
     */
    fun generateContextualMessage(user: User, baseMessage: String): String {
        val locale = resolveLocale(user.id)
        val recentSessions = workoutSessionRepository.findTop7ByUserOrderByStartTimeDesc(user)

        if (recentSessions.isEmpty()) {
            return NotificationLocalization.message("pt.context.no_history", locale, baseMessage)
        }

        val daysSinceLastWorkout = if (recentSessions.isNotEmpty()) {
            java.time.Duration.between(recentSessions.first().startTime, AppTime.utcNow()).toDays()
        } else {
            999
        }

        return when {
            daysSinceLastWorkout == 0L -> NotificationLocalization.message("pt.context.today_done", locale, baseMessage)
            daysSinceLastWorkout == 1L -> NotificationLocalization.message("pt.context.yesterday_done", locale, baseMessage)
            daysSinceLastWorkout >= 3L -> NotificationLocalization.message("pt.context.days_resting", locale, baseMessage, daysSinceLastWorkout)
            else -> baseMessage
        }
    }

    private fun createSchedule(
        user: User,
        scheduleName: String,
        time: LocalTime,
        message: String,
        days: Set<DayOfWeek>
    ) {
        val schedule = NotificationSchedule(
            user = user,
            scheduleName = scheduleName,
            time = time,
            message = message,
            days = days.toMutableSet(),
            enabled = true,
            notificationType = NotificationType.AI_MESSAGE,
            nextTriggerAt = NotificationScheduleTimeCalculator.calculateNextTrigger(days, time, resolveTimeZone(user.id))
        )
        notificationScheduleRepository.save(schedule)
    }

    private fun deleteExistingPTSchedules(user: User) {
        val existingSchedules = notificationScheduleRepository.findByUser(user)
            .filter { it.notificationType == NotificationType.AI_MESSAGE }

        if (existingSchedules.isNotEmpty()) {
            // Clear foreign key references in notification_history before deleting schedules
            val scheduleIds = existingSchedules.map { it.id }
            notificationHistoryRepository.clearScheduleReferences(scheduleIds)

            // Now safe to delete the schedules
            notificationScheduleRepository.deleteAll(existingSchedules)
            // 삭제는 flush 때 나가는데 새 일정 INSERT(IDENTITY)는 즉시 나간다. 호출자가 곧바로
            // 영속성 컨텍스트를 비우면(프로필 저장의 entityManager.clear) 삭제만 사라져 옛 일정이 남았다(2026-10).
            notificationScheduleRepository.flush()
        }
    }

    private fun parseWorkoutTime(preferredTime: String): LocalTime {
        // "HH:mm" 형식 (예: "19:30") 우선 시도
        if (HH_MM_REGEX.matches(preferredTime)) {
            try {
                return LocalTime.parse(preferredTime)
            } catch (_: Exception) {
                // fallthrough to category mapping
            }
        }
        return when (preferredTime.lowercase()) {
            "morning" -> LocalTime.of(7, 0)
            "afternoon" -> LocalTime.of(14, 0)
            "evening" -> LocalTime.of(18, 0)
            else -> LocalTime.of(18, 0)
        }
    }

    companion object {
        private val HH_MM_REGEX = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

        /** 사용자가 이 안에 코치에게 말했으면 예약 메시지를 이번 회차는 건너뛴다(대화 중) */
        internal const val LIVE_CHAT_MINUTES = 30L
        /** 시작한 지 이만큼 안 된 진행 중 세션만 '지금 운동 중'으로 본다(끝내기를 잊은 세션은 서버가 3시간 무활동 뒤 닫는다) */
        private const val TRAINING_NOW_HOURS = 4L
        /** 세트 전이어도 '운동 중'으로 보는 시작 뒤 시간(몸 풀기·첫 종목 준비) */
        private const val JUST_STARTED_MINUTES = 15L
    }

    private fun getAllDays(): Set<DayOfWeek> {
        return setOf(
            DayOfWeek.MON,
            DayOfWeek.TUE,
            DayOfWeek.WED,
            DayOfWeek.THU,
            DayOfWeek.FRI,
            DayOfWeek.SAT,
            DayOfWeek.SUN
        )
    }

    private fun resolveLocale(userId: Long): String {
        return userSettingsRepository.findByUser_Id(userId).orElse(null)?.language ?: "en"
    }

    private fun resolveTimeZone(userId: Long): String {
        return userSettingsRepository.findByUser_Id(userId).orElse(null)?.timeZone ?: AppTime.DEFAULT_TIME_ZONE
    }
}
