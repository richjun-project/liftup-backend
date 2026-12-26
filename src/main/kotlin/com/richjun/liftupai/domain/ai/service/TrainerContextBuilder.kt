package com.richjun.liftupai.domain.ai.service

import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.user.entity.ExperienceLevel
import com.richjun.liftupai.domain.user.repository.UserProfileRepository
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.workout.entity.PlanSourceType
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.domain.workout.repository.WorkoutSessionRepository
import com.richjun.liftupai.domain.workout.service.FirstSessionRule
import com.richjun.liftupai.domain.workout.service.UserPlanService
import com.richjun.liftupai.global.time.AppTime
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * 채팅 트레이너가 "이 사용자의 실제 운동 상황" 을 알고 말하게 하는 프롬프트 블록.
 *
 * 2026-10 이전에는 오늘 플랜·최근 운동이 프롬프트에 없어서, 트레이너가 사용자의 루틴을 모른 채
 * 일반론만 말했고 "오늘 운동 피드백" 칩도 무엇을 했는지 볼 수 없었다.
 */
@Component
class TrainerContextBuilder(
    private val userPlanService: UserPlanService,
    private val workoutSessionRepository: WorkoutSessionRepository,
    private val userProfileRepository: UserProfileRepository,
    private val userSettingsRepository: UserSettingsRepository? = null,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    data class Snapshot(
        val hasActivePlan: Boolean,
        val completedWorkouts: Long,
        val block: String,
    )

    fun build(user: User, locale: String): Snapshot {
        val lines = mutableListOf<String>()
        val plan = userPlanService.getActivePlan(user.id)
        // 오늘(현지) 이미 끝냈으면 플랜의 현재 Day 는 '다음 운동'이다(TrainedToday — 12-14 524 "DAY2は明日でしょ")
        val zone = try {
            AppTime.resolveZoneId(userSettingsRepository?.findByUser_Id(user.id)?.orElse(null)?.timeZone)
        } catch (e: Exception) { AppTime.resolveZoneId(null) }
        val trainedToday = try {
            TrainedToday.latest(workoutSessionRepository, user, zone)
        } catch (e: Exception) { null }
        if (plan == null) {
            lines += "- No active workout plan yet. If they want to train, attach [[OPEN_PLAN]] so they can pick one."
        } else {
            try {
                val day = userPlanService.getDayWorkout(user.id, plan.currentDay, locale = locale)
                lines += if (trainedToday != null) {
                    "- Active plan: \"${plan.planName}\". They ALREADY FINISHED a workout today. Their NEXT session (for their next training day — " +
                        "not today, unless they ask to train again) = Day ${day.dayNumber} \"${day.dayName}\", about ${day.estimatedDuration} min:"
                } else {
                    "- Active plan: \"${plan.planName}\". Today's session = Day ${day.dayNumber} \"${day.dayName}\", about ${day.estimatedDuration} min:"
                }
                day.exercises.take(8).forEachIndexed { i, e ->
                    val reps = if (e.minReps == e.maxReps) "${e.minReps}" else "${e.minReps}-${e.maxReps}"
                    val weight = e.suggestedWeight?.takeIf { it > 0 }?.let { " @ ${formatKg(it)} kg" } ?: ""
                    lines += "  ${i + 1}. ${e.exerciseName} — ${e.sets} sets × $reps reps$weight"
                }
            } catch (e: Exception) {
                log.warn("[AI-CHAT] today's plan day unavailable for user {}: {}", user.id, e.message)
                lines += "- Active plan: \"${plan.planName}\" (Day ${plan.currentDay})."
            }
        }

        val completed = workoutSessionRepository.countByUserAndStatus(user, SessionStatus.COMPLETED)
        if (completed == 0L) {
            val level = try { userProfileRepository.findByUser_Id(user.id).orElse(null)?.experienceLevel } catch (e: Exception) { null }
            lines += firstWorkoutLine(level, plan?.sourceType)
        } else {
            lines += "- Completed workouts so far: $completed."
            workoutSessionRepository.findTopByUserOrderByStartTimeDesc(user)
                ?.takeIf { it.status == SessionStatus.COMPLETED }
                ?.let { last -> lines += lastWorkoutLine(last.startTime, AppTime.utcNow(), zone, last.duration, last.totalVolume) }
        }
        val weekAgo = AppTime.utcNow().minusDays(7)
        lines += "- Workouts started in the last 7 days: ${workoutSessionRepository.countByUserAndStartTimeAfter(user, weekAgo)}."

        val block = (listOf("## TRAINING CONTEXT (real data from the app — use it; never invent sessions, weights or dates)") + lines)
            .joinToString("\n")
        return Snapshot(hasActivePlan = plan != null, completedWorkouts = completed, block = block)
    }

    companion object {
        /**
         * 마지막으로 끝낸 운동이 사용자 **현지 날짜**로 언제였나 — 오늘·어제·n일 전 + 요일·날짜.
         *
         * 2026-12-25 유일한 유료 사용자(524, 일본)가 전날 18:54 JST 에 44분 운동하고 다음 날 17:32 JST 에 코치와 얘기하자,
         * 코치가 "今日はすでに44分のトレーニングを完遂している"를 두 번 말했고 사용자가 "日付変わってるよ"·"だからやってないって"로
         * 세 번 바로잡았다. 이 줄이 24시간 단위 경과(Duration.toDays — 22.6시간 = 0)로 'today' 라고 했기 때문이다.
         * 저녁에 운동하는 사람에겐 다음 날 저녁까지 거의 매일 어제 운동이 '오늘'로 보였다.
         */
        internal fun formatKg(v: Double): String = if (v % 1.0 == 0.0) v.toLong().toString() else "%.1f".format(v)

        internal fun lastWorkoutLine(startUtc: LocalDateTime, nowUtc: LocalDateTime, zone: ZoneId, minutes: Int?, totalVolume: Double?): String {
            val day = AppTime.toUserLocalDate(startUtc, zone)
            val today = AppTime.toUserLocalDate(nowUtc, zone)
            val daysAgo = ChronoUnit.DAYS.between(day, today).coerceAtLeast(0)
            val label = when (daysAgo) {
                0L -> "today"
                1L -> "yesterday"
                else -> "$daysAgo days ago"
            }
            val date = "${day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} $day"
            val mins = minutes?.takeIf { it in 1..600 }?.let { ", $it min" } ?: ""
            val volume = totalVolume?.takeIf { it > 0 }?.let { ", total volume ${formatKg(it)} kg" } ?: ""
            // 어제 이전이면 '오늘은 아직'을 분명히 — 모델이 숫자(분·볼륨)를 오늘 일로 옮겨 말하지 않게
            val notToday = if (daysAgo >= 1) " Nothing finished today yet (their local date) — never say they already trained today." else ""
            return "- Last workout: $label ($date, their local date)$mins$volume.$notToday"
        }

        /**
         * 완료 0회 사용자 안내 줄. 첫 세션 규칙 대상이면 '가볍게 시작', 상급·전문가(규칙 밖, 2026-11-12)는 오늘 플랜 그대로.
         * 11-11 상급·90분 실가입자에게 트레이너가 "30分だけでも"·"初日は3種目だけ"라고 해 본인이 종목을 손으로 더했다.
         */
        internal fun firstWorkoutLine(level: ExperienceLevel?, source: PlanSourceType? = null): String =
            if (!FirstSessionRule.appliesToPlan(source)) {
                // 2026-12-06: 직접 만든 플랜은 첫 세션 규칙 밖 — 화면도 고른 종목 그대로다
                "- Completed workouts so far: 0 in this app. They built today's plan themselves — every exercise above is " +
                    "their own pick. Do not tell them to cut it short or do only a few exercises; help them start it as they " +
                    "planned and attach [[START_TODAY_WORKOUT]] when it fits."
            } else if (FirstSessionRule.appliesTo(level)) {
                "- Completed workouts so far: 0 — they have NEVER finished a workout. Your top job is getting them " +
                    "through the first one: encourage starting today's session now (the app offers a light start — the first " +
                    "3 exercises, 2 sets each) and attach [[START_TODAY_WORKOUT]] when it fits."
            } else {
                "- Completed workouts so far: 0 in this app, but they reported ${level?.name} training experience — today's " +
                    "session above is their full plan at their chosen length. Treat them as an experienced lifter: do not tell " +
                    "them to cut it short, do only a few exercises or keep it to 30 minutes. Encourage logging today's session " +
                    "and attach [[START_TODAY_WORKOUT]] when it fits."
            }
    }
}
