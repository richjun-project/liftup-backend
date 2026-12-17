package com.richjun.liftupai.domain.ai.service

import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.domain.workout.entity.WorkoutSession
import com.richjun.liftupai.domain.workout.repository.WorkoutSessionRepository
import com.richjun.liftupai.global.time.AppTime
import java.time.ZoneId

/**
 * 사용자 현지 날짜로 '오늘 이미 끝낸 운동'.
 *
 * 2026-12-14 첫 유료 사용자(524, 일본어)가 Day 1 을 40분·17세트 끝낸 직후 코치가 "まずは今日のDay 2 … をやり切れ"라고 했다
 * ("DAY2は明日でしょ"). 운동을 끝내면 플랜의 현재 Day 가 다음 날로 넘어가는데, 코치가 보는 '오늘 운동'(get_today_workout ·
 * TRAINING CONTEXT)은 그 다음 Day 를 '오늘'이라고만 불렀다.
 */
object TrainedToday {
    /** 오늘(현지) 끝낸 세션 중 가장 최근 것. 없으면 null */
    fun latest(repo: WorkoutSessionRepository, user: User, zone: ZoneId): WorkoutSession? {
        val today = AppTime.currentUserDate(zone)
        // 현지 '오늘'은 UTC 로 최대 하루 반 전까지 걸친다(UTC+14 ~ UTC-12)
        return finishedToday(repo.findByUserAndStartTimeAfter(user, AppTime.utcNow().minusHours(38)), zone, today).maxByOrNull { it.startTime }
    }

    /** [sessions] 중 사용자 현지 오늘 끝낸 것 */
    fun finishedToday(sessions: List<WorkoutSession>, zone: ZoneId, today: java.time.LocalDate = AppTime.currentUserDate(zone)): List<WorkoutSession> =
        sessions.filter { it.status == SessionStatus.COMPLETED && AppTime.toUserLocalDate(it.startTime, zone) == today }
}
