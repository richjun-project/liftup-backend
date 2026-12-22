package com.richjun.liftupai.domain.workout.dto

import com.fasterxml.jackson.annotation.JsonProperty

// 세션 업데이트 요청 DTO
data class UpdateSessionRequest(
    @JsonProperty("exercises")
    val exercises: List<UpdateExerciseData>,

    @JsonProperty("last_updated")
    val lastUpdated: String? = null,

    /** 이 목록이 화면의 전부다 — 목록에 없는 종목 행을 지운다(완료 세트가 있으면 남긴다). 옛 앱은 안 보낸다 */
    @JsonProperty("final_list")
    val finalList: Boolean? = null,

    /** 앱이 이미 받아 합친 coach_added_id. 코치가 넣은 행은 여기 있어야 지운다(아직 못 받은 종목은 남긴다) */
    @JsonProperty("seen_coach_added_ids")
    val seenCoachAddedIds: List<Long>? = null
)

data class UpdateExerciseData(
    @JsonProperty("exercise_id")
    val exerciseId: Long,

    @JsonProperty("order_index")
    val orderIndex: Int,

    @JsonProperty("sets")
    val sets: List<UpdateSetData> = emptyList(),

    @JsonProperty("prescription_id")
    val prescriptionId: Long? = null
)

data class UpdateSetData(
    @JsonProperty("set_number")
    val setNumber: Int,

    @JsonProperty("weight")
    val weight: Double,

    @JsonProperty("reps")
    val reps: Int,

    @JsonProperty("completed")
    val completed: Boolean,

    @JsonProperty("completed_at")
    val completedAt: String? = null,

    @JsonProperty("rpe")
    val rpe: Int? = null,

    @JsonProperty("rest_time")
    val restTime: Int? = null
)

// 업데이트 응답 DTO
data class UpdateSessionResponse(
    val success: Boolean,
    val message: String,

    @JsonProperty("session_id")
    val sessionId: Long? = null,

    @JsonProperty("updated_exercises")
    val updatedExercises: Int? = null,

    @JsonProperty("total_sets")
    val totalSets: Int? = null,

    @JsonProperty("completed_sets")
    val completedSets: Int? = null
)
