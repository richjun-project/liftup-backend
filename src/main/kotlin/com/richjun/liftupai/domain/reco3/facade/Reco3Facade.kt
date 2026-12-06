package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.reco3.engine.DayChoice
import com.richjun.liftupai.domain.reco3.engine.ExerciseRx
import com.richjun.liftupai.domain.reco3.engine.Reco3
import com.richjun.liftupai.domain.reco3.engine.SessionRx
import com.richjun.liftupai.domain.reco3.engine.StrengthView
import com.richjun.liftupai.domain.workout.service.FirstSessionRule
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import kotlin.math.ceil

/** 하루 처방 결과. prescriptionIds 는 기록했을 때만 채워진다(종목 id → reco_prescriptions.id). */
class Reco3SessionResult(
    val loaded: Reco3Loaded,
    val session: SessionRx,
    val prescriptionIds: Map<Long, Long>,
    /** 첫 세션 규칙으로 뒤 종목을 잘랐는지 */
    val firstSessionTrimmed: Boolean,
)

class Reco3ExerciseResult(val loaded: Reco3Loaded, val rx: ExerciseRx, val prescriptionId: Long?)

class Reco3StrengthResult(val loaded: Reco3Loaded, val items: List<StrengthView>)

/**
 * 추천 v3 엔진 파사드: DB → 엔진 입력 → 엔진 → (필요하면) 처방 기록.
 * - 트랜잭션을 열지 않는다. 읽기는 로더(바깥 트랜잭션 참여, noRollbackFor), 쓰기는 처방 기록의 REQUIRES_NEW —
 *   어느 쪽이 실패해도 부른 쪽(채팅 등)의 트랜잭션을 rollback-only 로 만들지 않는다.
 * - 엔진·DB 예외는 그대로 던진다. 스위치를 보는 호출자(라우터·브리지·도구)가 잡아 v2 로 되돌린다.
 * - 처방 기록이 실패하면 처방은 그대로 내보내고 prescription_id 만 비운다(WARN). 운동을 막지 않는다.
 */
@Service
class Reco3Facade(
    private val loader: Reco3InputLoader,
    private val prescriptionLog: Reco3PrescriptionLog,
) {
    private val log = LoggerFactory.getLogger(Reco3Facade::class.java)

    fun load(userId: Long, locale: String? = null, extraExerciseIds: Collection<Long> = emptyList()): Reco3Loaded =
        loader.load(userId, locale, extraExerciseIds)

    /** 그 Day(없으면 회전 순서상 오늘 Day)의 처방. record=true 면 처방을 남기고 id 를 돌려준다. */
    fun session(userId: Long, dayNumber: Int?, locale: String? = null, record: Boolean = false, shadow: Boolean = false): Reco3SessionResult =
        sessionOf(load(userId, locale), dayNumber, record, shadow)

    fun sessionOf(loaded: Reco3Loaded, dayNumber: Int?, record: Boolean = false, shadow: Boolean = false): Reco3SessionResult {
        val raw = Reco3.session(loaded.input, dayNumber)
        val (session, trimmed) = applyFirstSession(loaded, raw)
        val ids = if (record && session.exercises.isNotEmpty()) safeRecord(loaded, session.dayNumber, session.exercises, shadow) else emptyMap()
        return Reco3SessionResult(loaded, session, ids, trimmed)
    }

    /** 종목 하나의 처방(교체·추가·채팅 질문). 카탈로그에 없는 종목이면 null. */
    fun exercise(userId: Long, exerciseId: Long, locale: String? = null, record: Boolean = false): Reco3ExerciseResult? {
        val loaded = load(userId, locale, listOf(exerciseId))
        return exerciseOf(loaded, exerciseId, record)
    }

    fun exerciseOf(loaded: Reco3Loaded, exerciseId: Long, record: Boolean = false): Reco3ExerciseResult? {
        if (exerciseId !in loaded.input.exercises) return null
        val rx = Reco3.exercise(loaded.input, exerciseId)
        val id = if (record) safeRecord(loaded, null, listOf(rx), shadow = false)[exerciseId] else null
        return Reco3ExerciseResult(loaded, rx, id)
    }

    fun strength(userId: Long, locale: String? = null): Reco3StrengthResult {
        val loaded = load(userId, locale)
        return Reco3StrengthResult(loaded, Reco3.strength(loaded.input))
    }

    fun nextDay(loaded: Reco3Loaded): DayChoice = Reco3.nextDay(loaded.input)

    /**
     * 오늘 할 Day. 사용자가 홈에서 Day 를 직접 골랐고(current_day_set_at) 그 뒤로 운동한 세션이 없으면 그 Day,
     * 아니면 엔진의 회전 순서(마지막으로 '한' Day 의 다음). 플랜이 없으면 null.
     */
    fun effectiveDay(loaded: Reco3Loaded): Int? {
        val plan = loaded.plan ?: return null
        if (loaded.days.isEmpty()) return null
        val setAt = plan.currentDaySetAt
        val last = loaded.lastSessionStart
        if (setAt != null && loaded.day(plan.currentDay) != null && (last == null || setAt.isAfter(last))) return plan.currentDay
        return nextDay(loaded).dayNumber?.takeIf { loaded.day(it) != null } ?: loaded.day(plan.currentDay)?.dayNumber ?: loaded.days.first().dayNumber
    }

    /** 처방을 남긴다(같은 날 같은 값이면 재사용). 실패해도 처방은 그대로 내보낸다. */
    fun record(loaded: Reco3Loaded, dayNumber: Int?, list: List<ExerciseRx>, shadow: Boolean): Map<Long, Long> =
        safeRecord(loaded, dayNumber, list, shadow)

    private fun safeRecord(loaded: Reco3Loaded, dayNumber: Int?, list: List<ExerciseRx>, shadow: Boolean): Map<Long, Long> = try {
        prescriptionLog.record(loaded.userId, loaded.plan?.id, dayNumber, loaded.input.today, list, shadow)
    } catch (e: Exception) {
        log.warn("[RECO3] prescription record failed user={} shadow={}: {}", loaded.userId, shadow, e.toString())
        emptyMap()
    }

    /**
     * 첫 세션 규칙(FirstSessionRule): 완료한 운동이 0회이고 기록도 없으며 상급·전문가가 아니면 앞 종목 몇 개만.
     * v2 의 하루 상세·대시보드·트레이너 첫 인사와 같은 수(4)를 쓴다.
     */
    private fun applyFirstSession(loaded: Reco3Loaded, s: SessionRx): Pair<SessionRx, Boolean> {
        val first = loaded.completedSessionCount == 0L && loaded.input.history.isEmpty() && FirstSessionRule.appliesTo(loaded.ctx.level) &&
            FirstSessionRule.appliesToPlan(loaded.plan?.sourceType)
        if (!first || s.exercises.size <= FirstSessionRule.MAX_EXERCISES) return s to false
        val kept = s.exercises.take(FirstSessionRule.MAX_EXERCISES)
        return s.copy(exercises = kept, estimatedMinutes = estimateMinutes(kept)) to true
    }

    companion object {
        /** 엔진(Reco3.estimateMinutes)과 같은 식 — 종목을 잘랐을 때 다시 계산한다. */
        fun estimateMinutes(list: List<ExerciseRx>): Int {
            var sec = 180.0
            for (x in list) {
                val work = x.targetSeconds ?: 40
                sec += x.sets * (work + x.restSeconds) + x.warmups.size * 60 + 30
            }
            return ceil(sec / 60.0).toInt()
        }
    }
}
