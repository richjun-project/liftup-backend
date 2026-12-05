package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.workout.dto.response.DayWorkoutResponse
import com.richjun.liftupai.domain.workout.dto.response.SubstituteExerciseDto
import com.richjun.liftupai.domain.workout.service.PlanWorkoutEnricher
import com.richjun.liftupai.domain.workout.service.UserPlanService
import com.richjun.liftupai.global.exception.ResourceNotFoundException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * GET /api/v2/plans/active/days/{n} 의 갈림길.
 * - V2: 지금 그대로(UserPlanService.getDayWorkoutV2) — 응답이 바이트 단위로 같다.
 * - SHADOW: v2 를 내보내고, 같은 요청에서 v3 를 계산해 shadow 처방으로 남기고 비교 로그를 쓴다. v3 쪽 실패는 WARN 만.
 * - V3: 엔진 처방(처방 기록 + prescription_id). 엔진·DB 예외는 ERROR 로그 후 이 요청만 v2 로.
 *   플랜·Day 가 없으면 v2 와 같은 404.
 */
@Component
class Reco3DayRouter(
    private val switch: Reco3Switch,
    private val facade: Reco3Facade,
    private val assembler: Reco3DayAssembler,
    private val userPlanService: UserPlanService,
    private val planWorkoutEnricher: PlanWorkoutEnricher,
) {
    private val log = LoggerFactory.getLogger(Reco3DayRouter::class.java)

    /** [locale] 은 요청의 ?locale=(v2 는 없으면 예전처럼 ko), [acceptLanguage] 는 v3 만 본다(locale 이 없을 때). */
    fun dayWorkout(userId: Long, dayNumber: Int, readiness: Int?, locale: String?, acceptLanguage: String? = null): Any = when (switch.modeFor(userId)) {
        Reco3Mode.V2 -> v2(userId, dayNumber, readiness, locale)
        Reco3Mode.SHADOW -> v2(userId, dayNumber, readiness, locale).also { shadow(userId, dayNumber, v3Locale(locale, acceptLanguage), it) }
        Reco3Mode.V3 -> try {
            v3(userId, dayNumber, v3Locale(locale, acceptLanguage))
        } catch (e: ResourceNotFoundException) {
            throw e
        } catch (e: Exception) {
            log.error("[RECO3] day failed → v2 user={} day={}", userId, dayNumber, e)
            v2(userId, dayNumber, readiness, locale)
        }
    }

    /** 예전 컨트롤러의 `defaultValue = "ko"` 와 같게: 없거나 빈 값이면 ko */
    private fun v2(userId: Long, dayNumber: Int, readiness: Int?, locale: String?): DayWorkoutResponse =
        userPlanService.getDayWorkoutV2(userId, dayNumber, readiness, locale?.takeIf { it.isNotEmpty() } ?: DEFAULT_LOCALE)

    private fun v3Locale(locale: String?, acceptLanguage: String?): String? =
        locale?.takeIf { it.isNotBlank() } ?: acceptLanguage?.takeIf { it.isNotBlank() }

    fun v3(userId: Long, dayNumber: Int, locale: String?): Reco3DayWorkoutResponse {
        val loaded = facade.load(userId, locale)
        if (loaded.plan == null) throw ResourceNotFoundException("No active plan found")
        if (loaded.day(dayNumber) == null) throw ResourceNotFoundException("Day $dayNumber not found in plan")
        val result = facade.sessionOf(loaded, dayNumber, record = true)
        return assembler.dayResponse(result, substitutes(result))
    }

    /** 대체 후보: v2 하루 상세·대체 후보 API 와 같은 순위·같은 장비/부상/수준 규칙. 실패하면 빈 목록. */
    private fun substitutes(r: Reco3SessionResult): Map<Long, List<SubstituteExerciseDto>> = try {
        val ids = r.session.exercises.map { it.exerciseId }
        planWorkoutEnricher.substitutesFor(ids.mapNotNull { r.loaded.exercises[it] }, r.loaded.ctx, r.loaded.locale)
    } catch (e: Exception) {
        log.warn("[RECO3] substitutes failed user={}: {}", r.loaded.userId, e.toString())
        emptyMap()
    }

    private fun shadow(userId: Long, dayNumber: Int, locale: String?, v2: DayWorkoutResponse) {
        try {
            val loaded = facade.load(userId, locale)
            if (loaded.day(dayNumber) == null) return
            val r = facade.sessionOf(loaded, dayNumber, record = true, shadow = true)
            log.info("[RECO3-SHADOW] {}", compare(userId, dayNumber, v2, r))
        } catch (e: Exception) {
            log.warn("[RECO3-SHADOW] v3 failed user={} day={}: {}", userId, dayNumber, e.toString())
        }
    }

    companion object {
        const val DEFAULT_LOCALE = "ko"

        /** 한 줄 비교: 종목마다 v2 무게×횟수범위×세트 / v3 무게×목표×세트(이유). 사용자 식별은 id 만. */
        fun compare(userId: Long, dayNumber: Int, v2: DayWorkoutResponse, r: Reco3SessionResult): String {
            val v3 = r.session.exercises.associateBy { it.exerciseId }
            val ids = (v2.exercises.map { it.exerciseId } + r.session.exercises.map { it.exerciseId }).distinct()
            var diff = 0
            val parts = ids.map { id ->
                val a = v2.exercises.firstOrNull { it.exerciseId == id }
                val b = v3[id]
                val left = a?.let { "${it.suggestedWeight ?: 0.0}x${it.minReps}-${it.maxReps}x${it.sets}" } ?: "-"
                val right = b?.let { "${it.loadKg ?: 0.0}x${it.targetReps}x${it.sets}(${it.reason.code})" } ?: "-"
                if (a == null || b == null || kotlin.math.abs((a.suggestedWeight ?: 0.0) - (b.loadKg ?: 0.0)) > 0.01) diff++
                "$id:$left|$right"
            }
            return "user=$userId day=$dayNumber v3day=${r.session.dayNumber} reason=${r.session.dayReason.code} " +
                "n=${v2.exercises.size}/${r.session.exercises.size} loadDiff=$diff ${parts.joinToString(" ")}"
        }
    }
}
