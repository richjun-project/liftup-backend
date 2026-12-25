package com.richjun.liftupai.domain.workout.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.PositiveOrZero

// V2 Request/Response DTOs

// 운동 시작 V2
data class StartWorkoutRequestV2(
    @JsonProperty("exercises")
    val plannedExercises: List<PlannedExercise> = emptyList(),

    @JsonProperty("workout_type")
    val workoutType: String = "empty", // empty, quick, ai, program

    @JsonProperty("program_id")
    val programId: String? = null,

    // Quick 추천 운동용
    @JsonProperty("recommendation_id")
    val recommendationId: String? = null,

    @JsonProperty("adjustments")
    val adjustments: com.richjun.liftupai.domain.workout.dto.WorkoutAdjustments? = null,

    // AI 추천 운동용
    @JsonProperty("ai_workout")
    val aiWorkout: com.richjun.liftupai.domain.workout.dto.WorkoutRecommendationDetail? = null
)

data class StartWorkoutResponseV2(
    @JsonProperty("session_id")
    val sessionId: Long,

    @JsonProperty("start_time")
    val startTime: String,

    val exercises: List<ExerciseDto> = emptyList(),

    @JsonProperty("rest_timer_settings")
    val restTimerSettings: RestTimerSettings,

    @JsonProperty("exercise_sets")
    val exerciseSets: List<ExerciseWithSets>? = null,  // Optional, for continue workout

    /** 추천 v3 사용자에게만(그 밖에는 키 없음) — 앱이 이 세션을 v3 처방으로 이어 가게 한다 */
    @JsonProperty("engine_version")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val engineVersion: String? = null
)

data class RestTimerSettings(
    @JsonProperty("default_rest_seconds")
    val defaultRestSeconds: Int = 90,

    @JsonProperty("auto_start_timer")
    val autoStartTimer: Boolean = true
)

// 운동 완료 V2
data class CompleteWorkoutRequestV2(
    @field:Valid
    val exercises: List<CompletedExerciseV2> = emptyList(),
    @field:Min(0) @field:Max(720)
    val duration: Int = 0,
    @JsonProperty("ended_at")
    val endedAt: String? = null,
    val notes: String? = null
)

data class CompletedExerciseV2(
    @JsonProperty("exercise_id")
    val exerciseId: Long,

    val sets: List<ExerciseSetV2> = emptyList(),

    /** 앱이 이 종목에 화면에서 보여 준 처방(추천 v3). 없거나 맞지 않으면 서버가 시간으로 추정한다 */
    @JsonProperty("prescription_id")
    val prescriptionId: Long? = null
)

data class ExerciseSetV2(
    @field:PositiveOrZero @field:Max(500)
    val weight: Double,
    // 시간 종목의 초도 이 필드에 들어온다. 일반 종목의 100회 제한은 저장 시 적용한다.
    @field:Min(0) @field:Max(7200)
    val reps: Int,
    val completed: Boolean = true,

    @JsonProperty("completed_at")
    val completedAt: String? = null,

    @JsonProperty("rest_taken")
    @field:Min(0) @field:Max(600)
    val restTaken: Int? = null,

    // Rate of Perceived Exertion (1-10)
    @field:Min(1) @field:Max(10)
    val rpe: Int? = null
)

data class CompleteWorkoutResponseV2(
    val success: Boolean,
    val summary: WorkoutSummaryV2,
    val achievements: AchievementsInfo,
    val stats: WorkoutStats,
    /** 레벨·XP 결과 — 구버전 앱은 모르는 필드라 무시한다. 계산 실패 시 null. */
    val xp: com.richjun.liftupai.domain.progress.dto.WorkoutXpResult? = null
)

data class WorkoutSummaryV2(
    val duration: Int,

    @JsonProperty("total_volume")
    val totalVolume: Double,

    @JsonProperty("total_sets")
    val totalSets: Int,

    @JsonProperty("exercise_count")
    val exerciseCount: Int,

    @JsonProperty("calories_burned")
    val caloriesBurned: Int
)

data class AchievementsInfo(
    @JsonProperty("new_personal_records")
    val newPersonalRecords: List<PersonalRecordInfo> = emptyList(),

    val milestones: List<String> = emptyList()
)

data class PersonalRecordInfo(
    @JsonProperty("exercise_name")
    val exerciseName: String,

    val weight: Double,
    val reps: Int,

    @JsonProperty("previous_best")
    val previousBest: Double
)

data class WorkoutStats(
    @JsonProperty("total_workout_days")
    val totalWorkoutDays: Int,

    @JsonProperty("current_week_count")
    val currentWeekCount: Int,

    @JsonProperty("weekly_goal")
    val weeklyGoal: Int,

    @JsonProperty("current_streak")
    val currentStreak: Int,

    @JsonProperty("longest_streak")
    val longestStreak: Int
)

// 실시간 세트 업데이트
data class UpdateSetRequest(
    @JsonProperty("exercise_id")
    val exerciseId: Long,

    @JsonProperty("set_number")
    val setNumber: Int,

    val weight: Double,
    val reps: Int,
    val completed: Boolean,

    @JsonProperty("completed_at")
    val completedAt: String,

    // Rate of Perceived Exertion (1-10)
    val rpe: Int? = null,

    @JsonProperty("prescription_id")
    val prescriptionId: Long? = null
)

data class UpdateSetResponse(
    val success: Boolean,

    @JsonProperty("set_id")
    val setId: Long,

    @JsonProperty("is_personal_record")
    val isPersonalRecord: Boolean,

    @JsonProperty("previous_best")
    val previousBest: PreviousBest? = null
)

data class PreviousBest(
    val weight: Double,
    val reps: Int,
    val date: String
)

// 운동 상세 정보 V2
data class ExerciseDetailV2(
    val id: Long,
    val name: String,
    val category: String,

    @JsonProperty("muscle_groups")
    val muscleGroups: List<String>,

    val equipment: String?,

    @JsonProperty("image_url")
    val imageUrl: String? = null,

    @JsonProperty("thumbnail_url")
    val thumbnailUrl: String? = null,

    @JsonProperty("video_url")
    val videoUrl: String? = null,

    val difficulty: String = "intermediate",
    val description: String? = null,
    val instructions: List<String> = emptyList(),
    val tips: List<String> = emptyList(),

    @JsonProperty("common_mistakes")
    val commonMistakes: List<String> = emptyList(),

    val breathing: String? = null,

    // 목록 정렬/필터에 쓰는 원본 코드 (표시용 문자열이 아닌 enum 이름)
    val tier: String = "STANDARD",

    @JsonProperty("equipment_code")
    val equipmentCode: String? = null,

    @JsonProperty("muscle_group_codes")
    val muscleGroupCodes: List<String> = emptyList(),

    val popularity: Int = 0,

    // 추천(GET /api/v2/exercises/suggestions)에서만 채우는 "왜 이 운동인가" 한 줄. 목록·상세 응답에는 나가지 않는다.
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val reason: String? = null,

    // 로그인 사용자에게 목록·즐겨찾기·최근 응답으로 내려줄 때만 채운다(비로그인은 필드 없음). JSON 키는 is_favorite.
    @JsonProperty("is_favorite")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val favorite: Boolean? = null
)

data class ExerciseDetailResponseV2(
    val exercise: ExerciseDetailV2,

    @JsonProperty("user_stats")
    val userStats: UserExerciseStats
)

data class UserExerciseStats(
    @JsonProperty("personal_record")
    val personalRecord: PersonalRecord? = null,

    @JsonProperty("last_performed")
    val lastPerformed: String? = null,

    @JsonProperty("total_sets")
    val totalSets: Int = 0,

    @JsonProperty("average_weight")
    val averageWeight: Double = 0.0,

    @JsonProperty("estimated_one_rep_max")
    val estimatedOneRepMax: Double = 0.0
)

// 운동 완료 통계
data class WorkoutCompletionStats(
    val session: SessionStats,
    val history: HistoryStats,
    val streaks: StreakStats,
    val achievements: List<Achievement>,
    val comparison: ComparisonStats
)

data class SessionStats(
    val duration: Int,

    @JsonProperty("total_volume")
    val totalVolume: Double,

    @JsonProperty("total_sets")
    val totalSets: Int,

    @JsonProperty("exercise_count")
    val exerciseCount: Int
)

data class HistoryStats(
    @JsonProperty("total_workout_days")
    val totalWorkoutDays: Int,

    @JsonProperty("total_workouts")
    val totalWorkouts: Int,

    @JsonProperty("member_since")
    val memberSince: String,

    @JsonProperty("average_workouts_per_week")
    val averageWorkoutsPerWeek: Double
)

data class StreakStats(
    val current: Int,
    val longest: Int,

    @JsonProperty("weekly_count")
    val weeklyCount: Int,

    @JsonProperty("weekly_goal")
    val weeklyGoal: Int,

    @JsonProperty("monthly_count")
    val monthlyCount: Int,

    @JsonProperty("monthly_goal")
    val monthlyGoal: Int
)

data class Achievement(
    val id: String,
    val code: String? = null,
    val name: String,
    val description: String,

    @JsonProperty("unlocked_at")
    val unlockedAt: String,

    val icon: String
)

data class ComparisonStats(
    @JsonProperty("volume_change")
    val volumeChange: String,

    @JsonProperty("duration_change")
    val durationChange: String,

    @JsonProperty("compared_to")
    val comparedTo: String
)

// 캘린더
data class WorkoutCalendarResponse(
    val calendar: List<CalendarDay>,
    val summary: CalendarSummary
)

data class CalendarDay(
    val date: String,

    @JsonProperty("has_workout")
    val hasWorkout: Boolean,

    @JsonProperty("workout_count")
    val workoutCount: Int,

    @JsonProperty("total_volume")
    val totalVolume: Double? = null,

    @JsonProperty("primary_muscles")
    val primaryMuscles: List<String> = emptyList()
)

data class CalendarSummary(
    @JsonProperty("total_days")
    val totalDays: Int,

    @JsonProperty("rest_days")
    val restDays: Int,

    @JsonProperty("average_volume")
    val averageVolume: Double,

    @JsonProperty("most_frequent_day")
    val mostFrequentDay: String
)

// 운동 조정
data class AdjustNextSetRequest(
    @JsonProperty("session_id")
    val sessionId: Long,

    @JsonProperty("exercise_id")
    val exerciseId: Long,

    @JsonProperty("previous_set")
    val previousSet: PreviousSetInfo,

    val fatigue: String // low, medium, high
)

data class PreviousSetInfo(
    val weight: Double,
    val reps: Int,
    val rpe: Int
)

data class AdjustNextSetResponse(
    val recommendation: SetRecommendation,
    val alternatives: List<AlternativeSet>
)

data class SetRecommendation(
    val weight: Double,
    val reps: Int,

    @JsonProperty("rest_seconds")
    val restSeconds: Int,

    val reason: String
)

data class AlternativeSet(
    val type: String, // drop_set, rest_pause, etc
    val weight: Double,
    val reps: Int,
    val description: String
)

// 휴식 타이머
data class RestTimerResponse(
    @JsonProperty("recommended_rest")
    val recommendedRest: Int,

    @JsonProperty("min_rest")
    val minRest: Int,

    @JsonProperty("max_rest")
    val maxRest: Int,

    val factors: RestFactors
)

data class RestFactors(
    @JsonProperty("exercise_type")
    val exerciseType: String,

    val intensity: String,

    @JsonProperty("set_number")
    val setNumber: String
)

// 운동과 세트 정보를 함께 담는 DTO
data class ExerciseWithSets(
    @JsonProperty("exercise_id")
    val exerciseId: Long,

    @JsonProperty("exercise_name")
    val exerciseName: String,

    @JsonProperty("order_index")
    val orderIndex: Int,

    val sets: List<SetInfo> = emptyList(),

    /**
     * 트레이너가 채팅에서 이 운동에 넣은 종목이면 그 행 번호(아니면 키 없음). 앱은 로컬 목록으로 이어가므로
     * 이 값이 있는 종목만 골라 한 번씩 더한다 — 번호를 기억해 두면 사용자가 지운 종목을 되살리지 않는다.
     */
    @JsonProperty("coach_added_id")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val coachAddedId: Long? = null,

    /** 트레이너가 채팅에서 종목을 바꿨으면 그 자리에 있던 종목 id 들. 앱(2.0.4+)은 목록에서 이 중 하나를 찾아 그 자리에 바꿔 넣는다. */
    @JsonProperty("coach_replaced_ids")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val coachReplacedIds: List<Long>? = null
)

data class SetInfo(
    @JsonProperty("set_id")
    val setId: Long? = null,

    @JsonProperty("set_number")
    val setNumber: Int,

    val weight: Double? = null,
    val reps: Int? = null,
    val completed: Boolean = false,

    @JsonProperty("completed_at")
    val completedAt: String? = null,

    // Rate of Perceived Exertion (1-10)
    val rpe: Int? = null
)
