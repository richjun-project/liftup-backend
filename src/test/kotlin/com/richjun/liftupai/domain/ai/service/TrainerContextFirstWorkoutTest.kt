package com.richjun.liftupai.domain.ai.service

import com.richjun.liftupai.domain.user.entity.ExperienceLevel
import com.richjun.liftupai.domain.workout.entity.PlanSourceType
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 완료 0회 사용자에게 채팅 트레이너가 하는 말 — 첫 세션 규칙 대상만 '가볍게 시작'(2026-11-12) */
class TrainerContextFirstWorkoutTest {

    @Test
    fun `beginner to intermediate and unknown get the light start`() {
        listOf(ExperienceLevel.BEGINNER, ExperienceLevel.NOVICE, ExperienceLevel.INTERMEDIATE, null).forEach {
            val line = TrainerContextBuilder.firstWorkoutLine(it)
            assertTrue(line.contains("light start"), "$it: $line")
            assertTrue(line.contains("[[START_TODAY_WORKOUT]]"))
        }
    }

    @Test
    fun `advanced and expert keep their full plan and are not told to cut it short`() {
        listOf(ExperienceLevel.ADVANCED, ExperienceLevel.EXPERT).forEach {
            val line = TrainerContextBuilder.firstWorkoutLine(it)
            assertFalse(line.contains("light start"), "$it: $line")
            assertTrue(line.contains("full plan") && line.contains(it.name))
            assertTrue(line.contains("[[START_TODAY_WORKOUT]]"))
        }
    }

    @Test
    fun `a plan they built themselves is never cut short, whatever their level`() {
        // 2026-12-06 운영: 378 이 직접 만든 5종목 플랜이 첫 세션 규칙으로 4종목만 보였다
        listOf(ExperienceLevel.BEGINNER, ExperienceLevel.INTERMEDIATE, null).forEach {
            val line = TrainerContextBuilder.firstWorkoutLine(it, PlanSourceType.CUSTOM)
            assertFalse(line.contains("light start"), "$it: $line")
            assertTrue(line.contains("built today's plan themselves"), "$it: $line")
            assertTrue(line.contains("[[START_TODAY_WORKOUT]]"))
        }
        // 템플릿·AI 플랜은 예전 규칙 그대로
        assertTrue(TrainerContextBuilder.firstWorkoutLine(ExperienceLevel.BEGINNER, PlanSourceType.TEMPLATE).contains("light start"))
        assertTrue(TrainerContextBuilder.firstWorkoutLine(ExperienceLevel.BEGINNER, PlanSourceType.AI_GENERATED).contains("light start"))
    }
}
