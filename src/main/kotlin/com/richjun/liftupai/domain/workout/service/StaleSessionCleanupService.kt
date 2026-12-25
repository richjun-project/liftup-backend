package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.domain.workout.repository.WorkoutExerciseRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutSessionRepository
import com.richjun.liftupai.domain.workout.util.IdleSessionPolicy
import com.richjun.liftupai.global.time.AppTime
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDateTime

/**
 * 진행 중으로 남은 운동 세션 정리. 30분마다 두 단계:
 *
 * 1. **끝내기를 안 누른 운동은 완료로**(2026-12-07, [IdleSessionPolicy]): 마지막 세트 뒤 3시간 무활동이고 처방 세트의 절반 이상(또는 6세트)을
 *    정상 속도로 했으면 [WorkoutSessionService.autoCloseIfIdle] 이 앱의 '완료'와 같은 기록을 남기고 닫는다(close_reason AUTO_IDLE).
 *    세션마다 따로 트랜잭션 — 하나가 실패해도 나머지는 닫힌다.
 * 2. **시작만 하고 방치된 세션은 ABANDONED**: 2026-09-13~14 실사용 신규 사용자 3명이 운동 시작 후 1분 안에 나갔고 세션이 IN_PROGRESS 로 남아
 *    홈에 "이어하기" 카드가 영원히 떠 있었다. 세트를 하나라도 완료한 세션은 사용자가 돌아올 수 있으니 더 길게(24h) 둔다.
 */
@Service
class StaleSessionCleanupService(
    private val workoutSessionRepository: WorkoutSessionRepository,
    private val workoutExerciseRepository: WorkoutExerciseRepository,
    private val workoutSessionService: WorkoutSessionService,
    private val transactionTemplate: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelay = 30 * 60 * 1000L, initialDelay = 5 * 60 * 1000L)
    fun cleanup() {
        val now = AppTime.utcNow()
        closeIdleSessions(now)
        abandonStaleSessionsInTx(now)
    }

    fun abandonStaleSessionsInTx(now: LocalDateTime) {
        transactionTemplate.executeWithoutResult { abandonStaleSessions(now) }
    }

    /** 1단계. 닫은 세션 수 */
    fun closeIdleSessions(now: LocalDateTime): Int {
        val candidates = workoutSessionRepository.findAllByStatusAndStartTimeBefore(SessionStatus.IN_PROGRESS, now.minusHours(IdleSessionPolicy.IDLE_HOURS))
            .map { it.id }
        var closed = 0
        for (id in candidates) {
            try {
                if (workoutSessionService.autoCloseIfIdle(id, now)) closed++
            } catch (e: Exception) {
                log.warn("[AutoClose] session {} failed: {}", id, e.toString())
            }
        }
        return closed
    }

    /** 2단계(트랜잭션 안에서 부른다) */
    fun abandonStaleSessions(now: LocalDateTime) {
        val untouchedCutoff = now.minusHours(UNTOUCHED_HOURS)
        val anyCutoff = now.minusHours(MAX_HOURS)
        val stale = workoutSessionRepository.findAllByStatusAndStartTimeBefore(SessionStatus.IN_PROGRESS, untouchedCutoff)
        var closed = 0
        for (s in stale) {
            val anySetDone = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(s.id)
                .any { ex -> ex.sets.any { set -> set.completed } }
            if (anySetDone && s.startTime.isAfter(anyCutoff)) continue
            // 한 번 완료로 센 뒤 앱이 다시 연 세션은 버리지 않는다 — 1단계가 마지막 세트 3시간 뒤 다시 완료로 닫는다
            if (anySetDone && s.closeReason == "REOPENED") continue
            s.status = SessionStatus.ABANDONED
            s.endTime = now
            closed++
        }
        if (closed > 0) log.info("[StaleSession] abandoned {} stale IN_PROGRESS session(s)", closed)
    }

    companion object {
        /** 세트를 하나도 완료하지 않은 세션은 이 시간이 지나면 닫는다 */
        const val UNTOUCHED_HOURS = 6L
        /** 세트를 완료한 세션도 이 시간이 지나면 닫는다(완료로 닫을 만큼 하지 않은 세션) */
        const val MAX_HOURS = 24L
    }
}
