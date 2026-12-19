package com.richjun.liftupai.domain.workout.dto.response

data class TemplateSummaryResponse(
    val code: String,
    val name: String,
    val description: String?,
    val targetGoal: String,
    val targetExperience: String,
    val splitType: String,
    val totalDays: Int,
    val estimatedWeeks: Int,
    val iconName: String?,
    val isPremium: Boolean,
    val sourceType: String
)

data class TemplateDetailResponse(
    val code: String,
    val name: String,
    val description: String?,
    val targetGoal: String,
    val targetExperience: String,
    val splitType: String,
    val totalDays: Int,
    val estimatedWeeks: Int,
    val days: List<TemplateDayResponse>
)

data class TemplateDayResponse(
    val dayNumber: Int,
    val dayName: String,
    val workoutType: String,
    val estimatedDurationMinutes: Int,
    val exercises: List<TemplateDayExerciseResponse>
)

data class TemplateDayExerciseResponse(
    val exerciseId: Long,
    val exerciseName: String,
    val category: String? = null,
    val equipment: String? = null,
    val imageUrl: String?,
    val videoUrl: String? = null,
    val orderInDay: Int,
    val sets: Int,
    val minReps: Int,
    val maxReps: Int,
    val restSeconds: Int,
    val isCompound: Boolean,
    val notes: String?
)

data class PlanDashboardResponse(
    val planId: Long,
    val planName: String,
    val planDescription: String?,
    val splitType: String,
    val sourceType: String,
    val totalDays: Int,
    val currentDay: Int,
    val progressionModel: String,
    val deloadEveryNWeeks: Int,
    val days: List<PlanDayOverview>,
    val totalWorkoutsCompleted: Int,
    val aiCoachingNotes: String?,
    val createdAt: String
)

data class PlanDayOverview(
    val dayNumber: Int,
    val dayName: String,
    val workoutType: String,
    val estimatedDuration: Int,
    val exerciseCount: Int,
    val totalCompletions: Int,
    val lastCompletedAt: String?,
    val isCurrent: Boolean
)

data class DayWorkoutResponse(
    val dayNumber: Int,
    val dayName: String,
    val workoutType: String,
    val estimatedDuration: Int,
    val completionCount: Int,
    val exercises: List<DayExerciseDetail>,
    val weekNumber: Int = 1,
    val isDeloadWeek: Boolean = false,
    val periodizationPhase: String = "LINEAR_PROGRESSION",
    val readinessScore: ReadinessDto? = null,
    val weeklyVolume: List<VolumeStatusDto> = emptyList()
)

data class DayExerciseDetail(
    val exerciseId: Long,
    val exerciseName: String,
    val category: String? = null,
    val equipment: String? = null,
    val imageUrl: String?,
    val videoUrl: String? = null,
    val sets: Int,
    val minReps: Int,
    val maxReps: Int,
    val restSeconds: Int,
    val isCompound: Boolean,
    val targetRPE: Double,
    val suggestedWeight: Double?,
    val warmupSets: List<WarmupSetDto> = emptyList(),
    val notes: String?,
    val substitutes: List<SubstituteExerciseDto> = emptyList(),
    @com.fasterxml.jackson.annotation.JsonProperty("target_muscles")
    val targetMuscles: List<String> = emptyList()
)

data class WarmupSetDto(
    val weight: Double,
    val reps: Int
)

data class PlanOptionsResponse(
    val systemTemplates: List<TemplateSummaryResponse>,
    @com.fasterxml.jackson.annotation.JsonProperty("my_ai_plans")
    val myAIPlans: List<TemplateSummaryResponse>,
    @com.fasterxml.jackson.annotation.JsonProperty("can_use_ai_plan")
    val canUseAIPlan: Boolean,
    val currentPlan: PlanDashboardResponse?
)

data class ReadinessDto(
    val score: Double,
    val intensityMultiplier: Double,
    val factors: List<String>
)

data class VolumeStatusDto(
    val muscleGroup: String,
    val currentSets: Int,
    val mevSets: Int,
    val mavSets: Int,
    val status: String  // BELOW_MEV, ON_TARGET, ABOVE_MAV
)

data class SubstituteExerciseDto(
    val exerciseId: Long,
    val exerciseName: String,
    val imageUrl: String?,
    val reason: String  // EQUIPMENT, INJURY, PREFERENCE, EQUIVALENT
)

data class TemplateRecommendationResponse(
    val templateCode: String,
    /** 사용자 언어(ko/en/ja)로 쓴 추천 이유 */
    val reason: String,
    /** 차선 템플릿 코드(점수 순) */
    val alternatives: List<String>,
    /**
     * 추천 템플릿을 이 사람(장비·부상·나이·시간·집중 부위)에게 실제로 적용했을 때의 Day 목록 — 적용(apply)과 같은 규칙.
     * 앱 결과 화면(결제 화면 바로 앞)이 원본 템플릿(GET /templates/{code}) 대신 보여 준다(2.0.5~, 2026-12-19).
     * 원본을 보여 주면 부상·장비로 빠질 종목이 그대로 보였다 — 567(어깨 부상·집 장비 추정)은 생존율 0.10, 보인 종목의 90%가 실제 플랜에 없었다.
     */
    val previewDays: List<TemplateDayResponse> = emptyList(),
)
