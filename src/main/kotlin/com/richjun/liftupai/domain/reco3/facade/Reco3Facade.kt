package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.reco3.engine.Adjust
import com.richjun.liftupai.domain.reco3.engine.DayChoice
import com.richjun.liftupai.domain.reco3.engine.ExerciseRx
import com.richjun.liftupai.domain.reco3.engine.LadderKind
import com.richjun.liftupai.domain.reco3.engine.ReasonCode
import com.richjun.liftupai.domain.reco3.engine.ReasonText
import com.richjun.liftupai.domain.reco3.engine.Reco3
import com.richjun.liftupai.domain.reco3.engine.SessionRx
import com.richjun.liftupai.domain.reco3.engine.StrengthView
import com.richjun.liftupai.domain.workout.service.FirstSessionRule
import com.richjun.liftupai.domain.workout.service.PlanWorkoutEnricher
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
    /** 빈 봉도 무거운 종목의 대체 후보(장비·부상·수준 규칙은 대체 후보 API 와 같다). 없으면 바꾸지 않는다. */
    private val planWorkoutEnricher: PlanWorkoutEnricher? = null,
) {
    private val log = LoggerFactory.getLogger(Reco3Facade::class.java)

    fun load(userId: Long, locale: String? = null, extraExerciseIds: Collection<Long> = emptyList()): Reco3Loaded =
        loader.load(userId, locale, extraExerciseIds)

    /** 그 Day(없으면 회전 순서상 오늘 Day)의 처방. record=true 면 처방을 남기고 id 를 돌려준다. */
    fun session(userId: Long, dayNumber: Int?, locale: String? = null, record: Boolean = false, shadow: Boolean = false): Reco3SessionResult =
        sessionOf(load(userId, locale), dayNumber, record, shadow)

    fun sessionOf(loaded: Reco3Loaded, dayNumber: Int?, record: Boolean = false, shadow: Boolean = false): Reco3SessionResult {
        val (l, raw) = swapBelowLadder(loaded, Reco3.session(loaded.input, dayNumber))
        val (cut, trimmed) = applyFirstSession(l, raw)
        val session = cut.copy(exercises = cut.exercises.map { linked(l, it) })
        val ids = if (record && session.exercises.isNotEmpty()) safeRecord(l, session.dayNumber, session.exercises, shadow) else emptyMap()
        return Reco3SessionResult(l, session, ids, trimmed)
    }

    /**
     * 빈 봉도 무거운 종목(belowLadder, DESIGN 4.2-5)을 같은 계열의 덤벨·머신 종목으로 바꿔 처방한다.
     * 예전에는 표시만 하고 응답에도 싣지 않아, 51kg 입문 여성에게 바벨 스쿼트 20kg × 10회가 그대로 나갔다(리뷰 12-15).
     * 후보는 대체 후보 API 와 같은 순위·규칙(보유 장비·부상·수준)이고, 바꾼 종목도 빈 봉 문제가 없을 때만 고른다.
     * 바꿀 종목을 못 찾으면 그대로 두고 belowLadder 를 응답에 실어 앱이 알 수 있게 한다. 실패해도 처방은 막지 않는다.
     */
    private fun swapBelowLadder(loaded: Reco3Loaded, raw: SessionRx): Pair<Reco3Loaded, SessionRx> {
        val below = raw.exercises.filter { it.belowLadder && !it.catchUp && it.swappedFromExerciseId == null }
        if (below.isEmpty() || planWorkoutEnricher == null) return loaded to raw
        return try {
            val subs = planWorkoutEnricher.substitutesFor(below.mapNotNull { loaded.exercises[it.exerciseId] }, loaded.ctx, loaded.locale, SWAP_CANDIDATES)
            val today = raw.exercises.map { it.exerciseId }.toSet()
            val candidates = subs.values.flatten().map { it.exerciseId }.distinct().filter { it !in today }
            if (candidates.isEmpty()) return loaded to raw
            val l2 = loader.load(loaded.userId, loaded.locale, candidates)
            val used = HashSet(today)
            val swaps = LinkedHashMap<Long, Long>()
            for (b in below) {
                val pick = subs[b.exerciseId].orEmpty().map { it.exerciseId }.firstOrNull { id ->
                    val ref = l2.input.exercises[id] ?: return@firstOrNull false
                    val p = l2.input.catalog.resolve(ref)
                    id !in used && p.weighted && p.family == b.family && p.ladder != LadderKind.BARBELL && !Reco3.exercise(l2.input, id).belowLadder
                } ?: continue
                swaps[b.exerciseId] = pick
                used += pick
            }
            if (swaps.isEmpty()) loaded to raw
            else {
                log.info("[RECO3] below-ladder swap user={} {}", loaded.userId, swaps)
                l2 to Reco3.session(l2.input, raw.dayNumber, swaps)
            }
        } catch (e: Exception) {
            log.warn("[RECO3] below-ladder swap failed user={}: {}", loaded.userId, e.toString())
            loaded to raw
        }
    }

    /** 종목 하나의 처방(교체·추가·채팅 질문). 카탈로그에 없는 종목이면 null. */
    fun exercise(userId: Long, exerciseId: Long, locale: String? = null, record: Boolean = false): Reco3ExerciseResult? {
        val loaded = load(userId, locale, listOf(exerciseId))
        if (exerciseId !in loaded.input.exercises) return null
        // 오늘 화면에 있는 종목은 같은 처방으로 답한다. 보충 세트·웜업·빈 봉 교체뿐 아니라
        // Day 번호도 보존해야 /rx를 뒤에 열어도 세션 연결에서 Day 처방이 밀려나지 않는다.
        effectiveDay(loaded)?.let { day ->
            val today = sessionOf(loaded, day)
            today.session.exercises.firstOrNull { it.exerciseId == exerciseId }?.let { rx ->
                val id = if (record) safeRecord(
                    today.loaded, day, listOf(rx), shadow = false, daySets = today.session.exercises.sumOf { it.sets },
                )[exerciseId] else null
                return Reco3ExerciseResult(today.loaded, rx, id)
            }
        }
        return exerciseOf(loaded, exerciseId, record)
    }

    fun exerciseOf(loaded: Reco3Loaded, exerciseId: Long, record: Boolean = false): Reco3ExerciseResult? {
        if (exerciseId !in loaded.input.exercises) return null
        val rx = linked(loaded, Reco3.exercise(loaded.input, exerciseId))
        val id = if (record) safeRecord(loaded, null, listOf(rx), shadow = false)[exerciseId] else null
        return Reco3ExerciseResult(loaded, rx, id)
    }

    /**
     * 진행 중 세션에 이미 연결된 처방이 있으면 그 값을 답한다. 운동 중 Day 를 다시 읽으면 새 계산값이 화면의 처방을 덮었다
     * (운영 12-16: 12kg 로 하고 있는데 첫 처방 4kg 이 새로 나감).
     */
    private fun linked(loaded: Reco3Loaded, rx: ExerciseRx): ExerciseRx {
        val p = loaded.runningRx[rx.exerciseId]?.takeIf { it.loadUnit == rx.loadUnit.name } ?: return rx
        val code = ReasonCode.values().firstOrNull { it.name == p.reasonCode } ?: return rx
        val load = p.loadKg
        val steps = if (load == null) rx.loadSteps else (rx.loadSteps + load).distinct().sorted()
        return rx.copy(
            sets = p.sets, targetReps = p.targetReps, repLo = p.repLo, repHi = p.repHi, targetSeconds = p.targetSeconds,
            loadKg = load, loadSteps = steps,
            stepDownKg = load?.let { l -> steps.lastOrNull { it < l - 0.005 } },
            stepUpKg = load?.let { l -> steps.firstOrNull { it > l + 0.005 } },
            restSeconds = p.restSeconds, warmups = rx.warmups.filter { load == null || it.loadKg < load - 0.005 },
            reason = ReasonText.build(code, Reco3PrescriptionLog.paramsOf(p), loaded.locale),
            adjust = Adjust(p.adjustEasyKg, p.adjustHardKg), askFirstSet = p.askFirstSet,
            confidence = p.confidence ?: rx.confidence, catchUp = p.catchUp, baseLoadKg = p.baseLoadKg,
            estE1rm = p.estE1rm, rirTarget = p.rirTarget, tempo = p.tempo,
        )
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
    fun record(
        loaded: Reco3Loaded, dayNumber: Int?, list: List<ExerciseRx>, shadow: Boolean,
        daySets: Int? = dayNumber?.let { list.sumOf { rx -> rx.sets } },
    ): Map<Long, Long> = safeRecord(loaded, dayNumber, list, shadow, daySets)

    private fun safeRecord(
        loaded: Reco3Loaded, dayNumber: Int?, list: List<ExerciseRx>, shadow: Boolean,
        daySets: Int? = dayNumber?.let { list.sumOf { rx -> rx.sets } },
    ): Map<Long, Long> = try {
        // 진행 중 세션에 연결된 처방은 그 id 그대로 — 새 줄을 쓰지 않는다.
        val held = list.mapNotNull { rx -> loaded.runningRx[rx.exerciseId]?.let { rx.exerciseId to it.id } }.toMap()
        held + prescriptionLog.record(
            loaded.userId, loaded.plan?.id, dayNumber, loaded.input.today, list.filter { it.exerciseId !in held }, shadow, daySets,
        )
    } catch (e: Exception) {
        log.warn("[RECO3] prescription record failed user={} shadow={}: {}", loaded.userId, shadow, e.toString())
        emptyMap()
    }

    /**
     * 첫 세션 규칙(FirstSessionRule): 완료한 운동이 0회이고 기록도 없으며 상급·전문가가 아니면 앞 종목 몇 개만.
     * v2 의 하루 상세·대시보드·트레이너 첫 인사와 같은 수(4)를 쓴다.
     */
    private fun applyFirstSession(loaded: Reco3Loaded, s: SessionRx): Pair<SessionRx, Boolean> {
        val first = loaded.completedSessionCount == 0L && loaded.input.history.none { it.completed } && FirstSessionRule.appliesTo(loaded.ctx.level) &&
            FirstSessionRule.appliesToPlan(loaded.plan?.sourceType)
        if (!first || s.exercises.size <= FirstSessionRule.MAX_EXERCISES) return s to false
        val kept = s.exercises.take(FirstSessionRule.MAX_EXERCISES)
        return s.copy(exercises = kept, estimatedMinutes = estimateMinutes(kept)) to true
    }

    companion object {
        /** 빈 봉 대체 후보를 몇 개까지 볼지 */
        const val SWAP_CANDIDATES = 8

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
