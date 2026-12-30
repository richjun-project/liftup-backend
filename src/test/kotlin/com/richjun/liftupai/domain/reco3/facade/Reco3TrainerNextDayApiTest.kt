package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.chat.entity.MessageType
import com.richjun.liftupai.domain.chat.repository.ChatMessageRepository
import com.richjun.liftupai.domain.workout.entity.WorkoutType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * 운동 완료 메시지의 '다음 Day' = 앱 홈이 보여 줄 오늘 Day(v3 회전).
 * 2026-12-29 524: 새 AI 플랜(저장된 current_day 1)에서 홈이 고른 Day 5(다리)를 끝냈는데 메시지는 "次は Day 2 下半身"(current_day + 1),
 * 홈과 코치는 Day 1(상체). 12-24 에도 같은 어긋남("次は Day 4" / 홈 Day 5)이 있었다.
 */
class Reco3TrainerNextDayApiTest : Reco3TestSupport() {
    @Autowired private lateinit var facade: Reco3Facade
    @Autowired private lateinit var chatMessageRepository: ChatMessageRepository

    @Test
    fun `완료 메시지의 다음 Day 는 저장된 current_day 의 다음이 아니라 방금 한 Day 의 다음 — 홈과 같다`() {
        val user = athlete("nextday-v3")
        switch.override("v3")
        plan(
            user,
            Triple("상체 A", WorkoutType.UPPER, listOf(bench(), dumbbellBench(), lateralRaise())),
            Triple("하체 A", WorkoutType.LOWER, listOf(squat(), deadlift())),
            Triple("등·팔 C", WorkoutType.PULL, listOf(row(), curl())),
        )
        // 어제 하체(Day 2)를 했다 → 홈의 오늘은 Day 3. 저장된 current_day 는 1 그대로(앱이 Day 완료를 안 알린 새 플랜 — 524 와 같은 모양)
        logSession(user, 1, Entry(squat(), 80.0, 6), Entry(deadlift(), 100.0, 5))
        assertEquals(1, planRepository.findAll().first { it.user.id == user.id }.currentDay)
        assertEquals(3, facade.effectiveDay(facade.load(user.id, "ko")), "홈의 오늘 = Day 3")

        val session = startSession(user, row(), curl(), minutesAgo = 40)
        val r = putJson("/api/v2/workouts/${session.id}/complete", """{"exercises":[
            {"exercise_id":${row().id},"sets":[{"weight":50,"reps":10,"completed":true},{"weight":50,"reps":10,"completed":true},{"weight":50,"reps":9,"completed":true}]},
            {"exercise_id":${curl().id},"sets":[{"weight":12,"reps":12,"completed":true},{"weight":12,"reps":11,"completed":true},{"weight":12,"reps":10,"completed":true}]}],"duration":40}""")
        assertEquals(200, r.status, r.contentAsString.take(300))

        val home = facade.effectiveDay(facade.load(user.id, "ko"))
        assertEquals(1, home, "Day 3 다음 = Day 1(상체는 48시간 안에 안 했다)")
        val reaction = chatMessageRepository.findAll().last { it.user.id == user.id && it.messageType == MessageType.SYSTEM }.aiResponse.orEmpty()
        assertTrue(reaction.contains("Day 1") && reaction.contains("상체 A"), "완료 메시지가 홈과 같은 Day 를 말해야 한다: $reaction")
        assertFalse(reaction.contains("Day 2"), "저장된 current_day(1) + 1 이 아니다: $reaction")
    }
}
