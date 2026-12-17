package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.reco3.engine.ExerciseRx
import com.richjun.liftupai.domain.reco3.engine.LoadUnit
import com.richjun.liftupai.domain.reco3.engine.StrengthSource
import com.richjun.liftupai.domain.workout.dto.response.DayExerciseDetail
import com.richjun.liftupai.domain.workout.dto.response.DayWorkoutResponse
import com.richjun.liftupai.domain.workout.dto.response.PlanDashboardResponse
import com.richjun.liftupai.domain.workout.dto.response.SubstituteExerciseDto
import com.richjun.liftupai.domain.workout.dto.response.WarmupSetDto
import com.richjun.liftupai.domain.workout.entity.Exercise
import com.richjun.liftupai.domain.workout.util.WorkoutLocalization
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * 엔진 결과 → 응답 모양. v3 응답(새 키 포함)과, 서버 안의 다른 호출자(트레이너 메시지·알림·채팅)가 쓰는
 * 예전 모양(DayWorkoutResponse)을 같은 숫자로 만든다 — 어느 경로로 보든 같은 kg·횟수가 나온다.
 */
@Component
class Reco3DayAssembler {
    @Value("\${app.exercise-media.base-url:https://liftup-cdn.com}")
    private var mediaBaseUrl: String = "https://liftup-cdn.com"

    private fun thumbnailUrl(ex: Exercise) = "${mediaBaseUrl.trimEnd('/')}/exercises/${ex.slug}/thumb.jpg"
    private fun videoUrl(ex: Exercise) = "${mediaBaseUrl.trimEnd('/')}/exercises/${ex.slug}/video.mp4"

    fun dayResponse(r: Reco3SessionResult, substitutes: Map<Long, List<SubstituteExerciseDto>> = emptyMap()): Reco3DayWorkoutResponse {
        val l = r.loaded
        val dayNumber = requireNotNull(r.session.dayNumber) { "session without day" }
        val day = requireNotNull(l.day(dayNumber)) { "day $dayNumber not in plan" }
        return Reco3DayWorkoutResponse(
            dayNumber = dayNumber,
            dayName = day.name,
            workoutType = day.workoutType,
            estimatedDuration = r.session.estimatedMinutes,
            completionCount = day.totalCompletions,
            engineVersion = r.session.engineVersion,
            dayReason = Reco3ReasonDto(r.session.dayReason.code.name, r.session.dayReason.text),
            exercises = r.session.exercises.map { rx -> dayExercise(l, rx, dayNumber, r.prescriptionIds[rx.exerciseId], substitutes[rx.exerciseId].orEmpty()) },
            weekNumber = weekNumber(l),
        )
    }

    private fun dayExercise(l: Reco3Loaded, rx: ExerciseRx, dayNumber: Int, prescriptionId: Long?, subs: List<SubstituteExerciseDto>): Reco3DayExercise {
        val ex = l.exercises[rx.exerciseId]
        val row = l.planRow(rx.exerciseId, dayNumber)
        return Reco3DayExercise(
            exerciseId = rx.exerciseId,
            exerciseName = l.name(rx.exerciseId),
            category = ex?.category?.name,
            equipment = ex?.equipment?.name,
            imageUrl = ex?.let { thumbnailUrl(it) },
            videoUrl = ex?.let { videoUrl(it) },
            sets = rx.sets,
            minReps = rx.targetReps,
            maxReps = rx.targetReps,
            targetReps = rx.targetReps,
            repLo = rx.repLo,
            repHi = rx.repHi,
            targetSeconds = rx.targetSeconds,
            restSeconds = rx.restSeconds,
            isCompound = rx.isCompound,
            // 편집기에 저장한 강도가 이번 처방의 여유 횟수보다 높은 노력을 요구하지 않게 한다.
            targetRpe = (row?.targetRpe ?: DEFAULT_RPE).coerceAtMost(10.0 - (rx.rirTarget ?: 0.0)),
            suggestedWeight = suggestedWeight(rx),
            loadUnit = rx.loadUnit.name,
            loadSteps = rx.loadSteps,
            stepDownKg = rx.stepDownKg,
            stepUpKg = rx.stepUpKg,
            warmupSets = warmups(rx),
            reason = Reco3ReasonDto(rx.reason.code.name, rx.reason.text),
            askFirstSet = rx.askFirstSet,
            adjust = Reco3AdjustDto(rx.adjust?.easyKg, rx.adjust?.hardKg),
            confidence = round2(rx.confidence),
            prescriptionId = prescriptionId,
            catchUp = rx.catchUp,
            notes = row?.notes,
            substitutes = subs,
            targetMuscles = ex?.muscleGroups?.map { WorkoutLocalization.muscleGroupName(it, l.locale) }.orEmpty(),
            belowLadder = rx.belowLadder,
            quietCheck = rx.quietCheck,
            tempo = rx.tempo,
            swap = rx.swap?.let { Reco3SwapDto(it.exerciseId, it.slug, it.direction.name) },
            swappedFromExerciseId = rx.swappedFromExerciseId,
            injuryCaution = l.injuryCautions[rx.exerciseId].orEmpty(),
        )
    }

    fun exerciseRx(r: Reco3ExerciseResult): Reco3ExerciseRxResponse {
        val rx = r.rx
        return Reco3ExerciseRxResponse(
            exerciseId = rx.exerciseId,
            exerciseName = r.loaded.name(rx.exerciseId),
            sets = rx.sets,
            minReps = rx.targetReps,
            maxReps = rx.targetReps,
            targetReps = rx.targetReps,
            repLo = rx.repLo,
            repHi = rx.repHi,
            targetSeconds = rx.targetSeconds,
            restSeconds = rx.restSeconds,
            suggestedWeight = suggestedWeight(rx),
            loadUnit = rx.loadUnit.name,
            loadSteps = rx.loadSteps,
            stepDownKg = rx.stepDownKg,
            stepUpKg = rx.stepUpKg,
            warmupSets = warmups(rx),
            reason = Reco3ReasonDto(rx.reason.code.name, rx.reason.text),
            askFirstSet = rx.askFirstSet,
            adjust = Reco3AdjustDto(rx.adjust?.easyKg, rx.adjust?.hardKg),
            confidence = round2(rx.confidence),
            prescriptionId = r.prescriptionId,
            catchUp = rx.catchUp,
            belowLadder = rx.belowLadder,
            quietCheck = rx.quietCheck,
            tempo = rx.tempo,
            swap = rx.swap?.let { Reco3SwapDto(it.exerciseId, it.slug, it.direction.name) },
            swappedFromExerciseId = rx.swappedFromExerciseId,
            injuryCaution = r.loaded.injuryCautions[rx.exerciseId].orEmpty(),
        )
    }

    fun strength(r: Reco3StrengthResult): Reco3StrengthResponse = Reco3StrengthResponse(
        r.items.map { v ->
            Reco3StrengthItemDto(
                exerciseId = v.exerciseId,
                exerciseName = r.loaded.name(v.exerciseId),
                loadKg = v.loadKg,
                reps = v.reps,
                loadUnit = v.loadUnit.name,
                source = if (v.source == StrengthSource.WORKING_WEIGHT) "WORKING_WEIGHT" else "HISTORY",
                lastPerformedAt = v.lastPerformedAt?.toString(),
                isOutlier = v.isOutlier,
            )
        }
    )

    /**
     * 서버 안의 다른 호출자용 예전 모양(트레이너 메시지·알림·채팅 도구). 숫자는 v3 응답과 같다:
     * min = max = target, suggested_weight = 처방 무게, 세트·휴식·웜업도 엔진 값. 대체 후보는 비운다(호출자가 쓰지 않는다).
     */
    fun legacy(r: Reco3SessionResult): DayWorkoutResponse {
        val v3 = dayResponse(r)
        return DayWorkoutResponse(
            dayNumber = v3.dayNumber,
            dayName = v3.dayName,
            workoutType = v3.workoutType,
            estimatedDuration = v3.estimatedDuration,
            completionCount = v3.completionCount,
            exercises = v3.exercises.map { e ->
                DayExerciseDetail(
                    exerciseId = e.exerciseId, exerciseName = e.exerciseName, category = e.category, equipment = e.equipment,
                    imageUrl = e.imageUrl, videoUrl = e.videoUrl, sets = e.sets, minReps = e.minReps, maxReps = e.maxReps,
                    restSeconds = e.restSeconds, isCompound = e.isCompound, targetRPE = e.targetRpe, suggestedWeight = e.suggestedWeight,
                    warmupSets = e.warmupSets, notes = e.notes, substitutes = emptyList(), targetMuscles = e.targetMuscles,
                )
            },
            weekNumber = v3.weekNumber,
        )
    }

    /** 대시보드: 형식은 그대로, 오늘 Day·Day 별 분·종목 수만 v3 값으로 */
    fun dashboard(base: PlanDashboardResponse, currentDay: Int, perDay: Map<Int, Reco3SessionResult>): PlanDashboardResponse =
        base.copy(
            currentDay = currentDay,
            days = base.days.map { d ->
                val s = perDay[d.dayNumber]?.session
                d.copy(
                    estimatedDuration = s?.takeIf { it.exercises.isNotEmpty() }?.estimatedMinutes ?: d.estimatedDuration,
                    exerciseCount = s?.exercises?.size ?: d.exerciseCount,
                    isCurrent = d.dayNumber == currentDay,
                )
            },
        )

    companion object {
        const val DEFAULT_RPE = 7.0

        fun suggestedWeight(rx: ExerciseRx): Double = rx.loadKg?.takeIf { rx.loadUnit != LoadUnit.NONE && rx.loadUnit != LoadUnit.TIME } ?: 0.0

        fun warmups(rx: ExerciseRx): List<WarmupSetDto> = rx.warmups.map { WarmupSetDto(weight = it.loadKg, reps = it.reps) }

        fun round2(v: Double): Double = Math.round(v * 100.0) / 100.0

        fun weekNumber(l: Reco3Loaded): Int {
            val total = l.days.sumOf { it.totalCompletions }
            return total / (l.plan?.totalDays ?: 1).coerceAtLeast(1) + 1
        }
    }
}
