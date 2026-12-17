package com.richjun.liftupai.domain.reco3.facade

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.richjun.liftupai.domain.workout.dto.response.ReadinessDto
import com.richjun.liftupai.domain.workout.dto.response.SubstituteExerciseDto
import com.richjun.liftupai.domain.workout.dto.response.VolumeStatusDto
import com.richjun.liftupai.domain.workout.dto.response.WarmupSetDto

// 추천 v3 응답. 전역 설정(NON_NULL)과 달리 null 키도 내보낸다 — 계약(.unlazy/reco3/contract)의 키가 늘 있어야 앱이 v3 로 읽는다.

@JsonInclude(JsonInclude.Include.ALWAYS)
data class Reco3ReasonDto(val code: String, val text: String)

/** 맨몸 단계 이동 권유. exerciseId 는 카탈로그에서 찾았을 때만. direction = EASIER / HARDER */
@JsonInclude(JsonInclude.Include.ALWAYS)
data class Reco3SwapDto(val exerciseId: Long?, val slug: String, val direction: String)

/** 첫 세트 확인의 두 갈래. 올릴/내릴 칸이 없으면 값이 null(객체는 늘 있다). */
@JsonInclude(JsonInclude.Include.ALWAYS)
data class Reco3AdjustDto(val easyKg: Double?, val hardKg: Double?)

/** GET /api/v2/plans/active/days/{n} — v3 사용자. 예전 키는 그대로(구버전 앱), 새 키를 더한다. */
@JsonInclude(JsonInclude.Include.ALWAYS)
data class Reco3DayWorkoutResponse(
    val dayNumber: Int,
    val dayName: String,
    val workoutType: String,
    val estimatedDuration: Int,
    val completionCount: Int,
    val engineVersion: String,
    val dayReason: Reco3ReasonDto,
    val exercises: List<Reco3DayExercise>,
    val weekNumber: Int,
    @get:JsonProperty("is_deload_week") @param:JsonProperty("is_deload_week")
    val isDeloadWeek: Boolean = false,
    val periodizationPhase: String = "LINEAR_PROGRESSION",
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val readinessScore: ReadinessDto? = null,
    val weeklyVolume: List<VolumeStatusDto> = emptyList(),
)

@JsonInclude(JsonInclude.Include.ALWAYS)
data class Reco3DayExercise(
    val exerciseId: Long,
    val exerciseName: String,
    val category: String?,
    val equipment: String?,
    val imageUrl: String?,
    val videoUrl: String?,
    val sets: Int,
    /** 구버전 앱용: min = max = target(딱 떨어지는 숫자) */
    val minReps: Int,
    val maxReps: Int,
    val targetReps: Int,
    val repLo: Int,
    val repHi: Int,
    val targetSeconds: Int?,
    val restSeconds: Int,
    @get:JsonProperty("is_compound") @param:JsonProperty("is_compound")
    val isCompound: Boolean,
    @get:JsonProperty("target_rpe") @param:JsonProperty("target_rpe")
    val targetRpe: Double,
    /** 처방 무게(덤벨은 한 손, 보조 머신은 보조 무게). 맨몸·시간 종목은 0 */
    val suggestedWeight: Double,
    val loadUnit: String,
    val loadSteps: List<Double>,
    val stepDownKg: Double?,
    val stepUpKg: Double?,
    val warmupSets: List<WarmupSetDto>,
    val reason: Reco3ReasonDto,
    val askFirstSet: Boolean,
    val adjust: Reco3AdjustDto,
    val confidence: Double,
    val prescriptionId: Long?,
    val catchUp: Boolean,
    val notes: String?,
    val substitutes: List<SubstituteExerciseDto>,
    @get:JsonProperty("target_muscles") @param:JsonProperty("target_muscles")
    val targetMuscles: List<String>,
    /** 계산값이 장비의 가장 가벼운 칸(빈 봉)에도 한참 못 미친다 — 바꿀 종목을 못 찾았을 때만 true 로 남는다. */
    val belowLadder: Boolean = false,
    /** 피드백 없이 두 번 올렸다 — 세션 끝에 "지난번 올린 무게 괜찮았나요?"를 한 번 묻는다. */
    val quietCheck: Boolean = false,
    /** 맨몸 템포 단계(내려갈 때 3초). */
    val tempo: Boolean = false,
    /** 맨몸 단계 이동 권유(더 쉬운/어려운 동작). */
    val swap: Reco3SwapDto? = null,
    /** 빈 봉도 무거워 이 종목으로 바꿨으면 원래 플랜 종목 id. */
    val swappedFromExerciseId: Long? = null,
    /** 이 종목이 부담을 주는 사용자의 부상 부위 코드(knee·lower_back …). 종목은 빼지 않고 앱이 '무릎 주의'로 표시만 한다. 없으면 []. */
    val injuryCaution: List<String> = emptyList(),
)

/** GET /api/v2/reco/exercises/{id}/rx */
@JsonInclude(JsonInclude.Include.ALWAYS)
data class Reco3ExerciseRxResponse(
    val exerciseId: Long,
    val exerciseName: String,
    val sets: Int,
    val minReps: Int,
    val maxReps: Int,
    val targetReps: Int,
    val repLo: Int,
    val repHi: Int,
    val targetSeconds: Int?,
    val restSeconds: Int,
    val suggestedWeight: Double,
    val loadUnit: String,
    val loadSteps: List<Double>,
    val stepDownKg: Double?,
    val stepUpKg: Double?,
    val warmupSets: List<WarmupSetDto>,
    val reason: Reco3ReasonDto,
    val askFirstSet: Boolean,
    val adjust: Reco3AdjustDto,
    val confidence: Double,
    val prescriptionId: Long?,
    val catchUp: Boolean,
    /** 계산값이 장비의 가장 가벼운 칸(빈 봉)에도 한참 못 미친다 — 바꿀 종목을 못 찾았을 때만 true 로 남는다. */
    val belowLadder: Boolean = false,
    /** 피드백 없이 두 번 올렸다 — 세션 끝에 "지난번 올린 무게 괜찮았나요?"를 한 번 묻는다. */
    val quietCheck: Boolean = false,
    /** 맨몸 템포 단계(내려갈 때 3초). */
    val tempo: Boolean = false,
    /** 맨몸 단계 이동 권유(더 쉬운/어려운 동작). */
    val swap: Reco3SwapDto? = null,
    /** 빈 봉도 무거워 이 종목으로 바꿨으면 원래 플랜 종목 id. */
    val swappedFromExerciseId: Long? = null,
    /** 이 종목이 부담을 주는 사용자의 부상 부위 코드(knee·lower_back …). 종목은 빼지 않고 앱이 '무릎 주의'로 표시만 한다. 없으면 []. */
    val injuryCaution: List<String> = emptyList(),
)

/** GET /api/v2/reco/strength 의 한 줄 */
@JsonInclude(JsonInclude.Include.ALWAYS)
data class Reco3StrengthItemDto(
    val exerciseId: Long,
    val exerciseName: String,
    val loadKg: Double,
    val reps: Int,
    val loadUnit: String,
    /** HISTORY / WORKING_WEIGHT */
    val source: String,
    /** 마지막으로 실제로 한 날(사용자 시간대, yyyy-MM-dd). 직접 입력만 있으면 null */
    val lastPerformedAt: String?,
    @get:JsonProperty("is_outlier") @param:JsonProperty("is_outlier")
    val isOutlier: Boolean,
)

@JsonInclude(JsonInclude.Include.ALWAYS)
data class Reco3StrengthResponse(val items: List<Reco3StrengthItemDto>)

/** PUT /api/v2/reco/working-weights/{exerciseId} 본문 */
data class Reco3WorkingWeightRequest(val loadKg: Double? = null, val reps: Int? = null)

/** PUT 응답: 저장한 값과, 그 값으로 다시 계산한 처방 */
@JsonInclude(JsonInclude.Include.ALWAYS)
data class Reco3WorkingWeightResponse(
    val exerciseId: Long,
    val loadKg: Double,
    val reps: Int,
    val setDate: String,
    val rx: Reco3ExerciseRxResponse?,
)

/** POST /api/v2/reco/feedback 본문 */
data class Reco3FeedbackRequest(
    val sessionId: Long? = null,
    val exerciseId: Long? = null,
    val effort: String? = null,
    val stage: String? = null,
    val prescriptionId: Long? = null,
)

@JsonInclude(JsonInclude.Include.ALWAYS)
data class Reco3FeedbackResponse(
    val feedbackId: Long,
    /** 세션의 종목 행에 바로 반영했으면 true, 다음 세션 저장 때 반영할 예정이면 false */
    val applied: Boolean,
    val sessionId: Long?,
)

/** POST /api/v2/reco/catch-up/dismiss 본문 */
data class Reco3CatchUpDismissRequest(val exerciseId: Long? = null)

@JsonInclude(JsonInclude.Include.ALWAYS)
data class Reco3CatchUpDismissResponse(val exerciseId: Long, val dismissedDate: String)
