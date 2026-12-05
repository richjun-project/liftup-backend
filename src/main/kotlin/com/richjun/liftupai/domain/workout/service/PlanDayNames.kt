package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.workout.entity.PlanSourceType
import com.richjun.liftupai.domain.workout.entity.UserWorkoutPlan
import com.richjun.liftupai.domain.workout.util.WorkoutLocalization

/**
 * 플랜 Day 이름의 사용자 언어 표기. 프리셋 템플릿에서 만든 플랜은 sourceId(템플릿 코드)로 번들 이름을 다시 찾고,
 * AI·직접 만든 플랜은 저장된 이름을 그대로 쓴다. 하루 상세·대시보드(v2)와 추천 v3 가 같은 이름을 쓰게 한 곳에 둔다.
 */
object PlanDayNames {
    fun of(plan: UserWorkoutPlan, dayNumber: Int, fallback: String, locale: String): String {
        if (plan.sourceType != PlanSourceType.TEMPLATE) return fallback
        return WorkoutLocalization.maybeMessage("template.${plan.sourceId}.day.$dayNumber.name", locale) ?: fallback
    }
}
