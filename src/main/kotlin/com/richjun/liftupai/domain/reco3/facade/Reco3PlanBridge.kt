package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.workout.dto.response.DayWorkoutResponse
import com.richjun.liftupai.domain.workout.dto.response.PlanDashboardResponse
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * UserPlanService(v2 서비스) 안에서 v3 사용자에게만 엔진 숫자를 끼워 넣는 다리.
 * 트레이너 메시지·알림·채팅처럼 getDayWorkout / getPlanDashboard 를 부르는 서버 안 호출자가 앱 화면과 같은 숫자를 보게 한다.
 * - v2·shadow 사용자는 손대지 않는다(호출조차 하지 않음).
 * - 무엇이든 실패하면 null / 원래 값을 돌려준다(ERROR 로그) → 호출자는 v2 결과를 그대로 쓴다.
 * - 처방은 남기지 않는다(앱 화면·채팅 추천·종목 처방 API 가 남긴다).
 */
@Component
class Reco3PlanBridge(
    private val switch: Reco3Switch,
    private val facade: Reco3Facade,
    private val assembler: Reco3DayAssembler,
) {
    private val log = LoggerFactory.getLogger(Reco3PlanBridge::class.java)

    fun isV3(userId: Long): Boolean = switch.isV3(userId)

    /**
     * v3 사용자의 하루 운동(예전 모양). [dayNumber] 가 저장된 오늘 Day(plan.currentDay)면 "오늘"로 보고
     * v3 의 오늘 Day(회전 순서 또는 사용자가 고른 Day)로 바꾼다 — 서버 안 호출자는 모두 plan.currentDay 로 오늘을 묻는다.
     * 그 Day 가 플랜에 없거나 실패하면 null(호출자가 v2 로 처리).
     */
    fun legacyDay(userId: Long, dayNumber: Int, locale: String?): DayWorkoutResponse? = try {
        val loaded = facade.load(userId, locale)
        val day = if (loaded.plan != null && dayNumber == loaded.plan.currentDay) facade.effectiveDay(loaded) ?: dayNumber else dayNumber
        if (loaded.day(day) == null) null else assembler.legacy(facade.sessionOf(loaded, day))
    } catch (e: Exception) {
        log.error("[RECO3] legacy day failed → v2 user={} day={}", userId, dayNumber, e)
        null
    }

    /**
     * 화면에 [shownId] 로 나가고 있는 플랜 종목의 원래 id(빈 봉도 무거워 엔진이 바꿔 보여 준 경우). 그런 종목이 아니면 null.
     * 사용자가 화면에 보이는 종목을 바꾸려 할 때 플랜에는 원래 종목이 들어 있어 "플랜에 없는 종목"으로 거절되던 것을 막는다.
     * [todayOnly] 면 오늘 Day 화면만 본다 — 같은 종목이 다른 Day 에 원래 들어 있어도 오늘 바꾼 것이 먼저다.
     */
    fun planExerciseShownAs(userId: Long, shownId: Long, todayOnly: Boolean = false): Long? = try {
        if (!switch.isV3(userId)) null else facade.load(userId).let { loaded ->
            val days = if (todayOnly) listOfNotNull(facade.effectiveDay(loaded)) else loaded.days.map { it.dayNumber }
            days.firstNotNullOfOrNull { day ->
                facade.sessionOf(loaded, day).session.exercises.firstOrNull { it.exerciseId == shownId }?.swappedFromExerciseId
            }
        }
    } catch (e: Exception) {
        log.warn("[RECO3] shown exercise lookup failed user={} exercise={}: {}", userId, shownId, e.toString())
        null
    }

    /** 대시보드: 오늘 Day 와 Day 별 분·종목 수를 v3 값으로. 같은 플랜이 아니거나(같은 트랜잭션에서 막 바뀜) 실패하면 그대로. */
    fun dashboard(userId: Long, base: PlanDashboardResponse, locale: String?): PlanDashboardResponse = try {
        val loaded = facade.load(userId, locale)
        val current = facade.effectiveDay(loaded)
        if (loaded.plan?.id != base.planId || current == null) base
        else assembler.dashboard(base, current, loaded.days.associate { it.dayNumber to facade.sessionOf(loaded, it.dayNumber) })
    } catch (e: Exception) {
        log.error("[RECO3] dashboard failed → v2 user={}", userId, e)
        base
    }
}
