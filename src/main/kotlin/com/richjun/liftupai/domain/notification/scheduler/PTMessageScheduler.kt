package com.richjun.liftupai.domain.notification.scheduler

import com.richjun.liftupai.domain.notification.entity.NotificationType
import com.richjun.liftupai.domain.notification.util.PtMessagePolicy
import com.richjun.liftupai.domain.notification.repository.NotificationScheduleRepository
import com.richjun.liftupai.domain.notification.repository.NotificationSettingsRepository
import com.richjun.liftupai.domain.notification.service.PTScheduledMessageService
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import com.richjun.liftupai.global.time.AppTime

@Component
class PTMessageScheduler(
    private val notificationScheduleRepository: NotificationScheduleRepository,
    private val notificationSettingsRepository: NotificationSettingsRepository,
    private val ptScheduledMessageService: PTScheduledMessageService
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelay = 60000)
    fun processPTScheduledMessages() {
        val now = AppTime.utcNow()

        // 코치 메시지를 끈 사람(aiMessages=false)도 하루 한 번 운동 알림은 받는다 — 코치 체크인·식사 체크 없이 보통 알림으로.
        // set_coach_messages 도구가 "운동 알림은 그대로"라고 말하는데, 운동 알림도 AI_MESSAGE 라 함께 꺼지고 있었다(2026-12-26).
        val due = notificationScheduleRepository.findDueSchedules(now)
            .filter { it.notificationType == NotificationType.AI_MESSAGE }
            .filter { it.enabled }
            .mapNotNull { schedule ->
                val settings = notificationSettingsRepository.findByUser(schedule.user).orElse(null)
                when {
                    settings?.aiMessages ?: true -> schedule.id to false
                    schedule.scheduleName == PtMessagePolicy.WORKOUT_REMINDER && settings?.workoutReminder != false -> schedule.id to true
                    else -> {
                        logger.info("[PTScheduler] AI messages disabled for user ${schedule.user.id}, skipping schedule ${schedule.id}")
                        null
                    }
                }
            }

        if (due.isNotEmpty()) {
            logger.info("[PTScheduler] Processing ${due.size} PT scheduled messages at $now")
        }

        due.forEach { (scheduleId, plainReminder) ->
            try {
                ptScheduledMessageService.sendScheduledPTMessage(scheduleId, plainReminder)
                logger.debug("[PTScheduler] PT schedule $scheduleId processed")
            } catch (e: Exception) {
                logger.error("[PTScheduler] Failed to process PT schedule $scheduleId: ${e.message}", e)
            }
        }
    }
}
