package com.richjun.liftupai.domain.reco3.engine

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.max

internal fun daysBetween(from: LocalDate, to: LocalDate): Long = ChronoUnit.DAYS.between(from, to)

/**
 * 근거에서 뺀 이유. SPIKE·PEER 는 너무 무거운 기록(확인 질문 대상), LOW 는 너무 가벼운 기록(다른 종목에서 복사된 숫자),
 * COPY 는 종목을 교체할 때 이전 종목의 숫자가 그대로 남은 것으로 보이는 기록.
 */
internal enum class Discard { SPIKE, PEER, LOW, COPY }

/** 한 세션에서 한 종목을 한 기록(믿을 수 있는 완료 세트만 모은 것). "내 무게" 입력도 같은 모양으로 들어온다. */
internal class SessionEv(
    val exerciseId: Long,
    val sessionId: Long,
    val date: LocalDate,
    /** 가장 많이 쓴 무게 — 실제로 드는 무게 기준 / 표기 단위 그대로. 무게 없는 종목은 0. */
    val load: Double,
    val loadKg: Double,
    /** 그 무게로 한 세트들의 최소 횟수(시간 종목은 초). */
    val reps: Int,
    val setCount: Int,
    val rx: IssuedRx?,
    val effort: Effort?,
    val firstSetEffort: Effort?,
    /** 한꺼번에 체크했거나 채팅으로 적어 넣은 약한 근거. */
    val weak: Boolean,
    val workingWeight: Boolean,
    /** 처방과 다른 무게로 했다 / 무게나 횟수를 처방과 다르게 했다. */
    val loadEdited: Boolean,
    val edited: Boolean,
    /** 이 세션의 최고 e1RM(실제로 드는 무게 기준). */
    val e1rm: Double,
    /** 엔진이 낮춰 준 처방이었다면 원래 무게(실제로 드는 무게 기준). */
    val rxBase: Double?,
    val rxLoad: Double?,
    /** 그 무게로 한 첫 세트의 횟수 — 지치기 전의 실력. '너무 무거움'은 이 값으로 본다(13장 5-1). */
    val firstReps: Int = reps,
    /** 첫 세트 확인의 답(쉬움 → 더 무겁게, 힘듦 → 더 가볍게)을 따라 무게를 옮긴 세션. 사용자가 따로 고른 무게가 아니다. */
    val adjusted: Boolean = false,
    /** 모든 세트가 같은 무게·같은 횟수. */
    val uniform: Boolean = false,
    /** 같은 세션에서 더 가벼운 무게로 목표 횟수를 채운 세트가 있으면 그중 가장 무거운 무게(실제로 드는 무게 기준). */
    val provenBelow: Double? = null,
    /** 같은 세션에서 더 무거운 무게로 목표 횟수를 못 채운 세트가 있으면 그중 가장 가벼운 무게(실제로 드는 무게 기준). */
    val failedAbove: Double? = null,
    /** 첫 세트를 실제로 한 무게(실제로 드는 무게 기준). 첫 세트 답은 이 무게에 대한 말이다. */
    val firstLoad: Double = load,
    /** 같은 날 기록끼리의 순서(초). 실제 세션은 시작 시각, "내 무게"는 저장 시각. 모르면 실제 세션 0, "내 무게" 맨 뒤. */
    val timeKey: Long = 0,
    /** 그 무게로 잡힌 세트(미완료 행 포함) 중 목표를 채워 끝낸 것이 절반이 안 된다 — 올리지 않는다. */
    val underDone: Boolean = false,
    /** 맨몸 종목에 더 얹은 무게(kg). 0 이면 맨몸. */
    val addedKg: Double = 0.0,
    /** 그 세션에서 가장 무거운 세트(실제로 드는 무게). 터무니없는 기록 판정용. */
    val top: Double = 0.0,
) {
    var discard: Discard? = null
    val discarded: Boolean get() = discard != null

    /** 처방·피드백·직접 입력 중 하나라도 있어 뜻이 분명한 기록. 없으면 옛 기록이거나 교체·추가한 종목. */
    val anchored: Boolean get() = rx != null || workingWeight || effort != null || firstSetEffort != null

    val strong: Boolean get() = workingWeight || edited || effort != null || firstSetEffort != null

    /** 복귀 첫 세트를 처방대로 채우고 '쉬움'을 따라 올린 중간 무게까지 성공한 경우만 원래 무게를 기억한다. */
    private val resumedAfterEasy: Boolean get() = rx?.reasonCode == ReasonCode.RETURN_AFTER_BREAK &&
        adjusted && firstSetEffort == Effort.EASY && rxLoad != null && same(firstLoad, rxLoad) &&
        provenBelow != null && same(provenBelow, rxLoad) && hitTarget && failedAbove == null &&
        (effort == Effort.OK || effort == Effort.EASY)

    /** 엔진의 감량 처방을 따른 세션. 임의로 고른 무게는 새 기준으로 존중한다. */
    val reduced: Boolean get() = rxBase != null && rxLoad != null && rxBase > rxLoad + 0.005 && load < rxBase - 0.005 &&
        (!loadEdited || (!adjusted && load >= rxLoad * 0.93 && load <= rxLoad * 1.07) || resumedAfterEasy)

    /** 처방과 다른 무게를 스스로 골랐다(첫 세트 확인을 따라 옮긴 것은 제외). */
    val choseOwn: Boolean get() = loadEdited && !adjusted

    /** 목표 횟수를 모든 세트에서 채웠다(처방 없는 기록은 한 것이 곧 목표). */
    val hitTarget: Boolean get() = rx == null || reps >= rx.targetReps

    /** 종목 끝 피드백. 없으면 첫 세트 답 — 단 그 답으로 무게를 옮겼으면 옮긴 뒤의 무게에 대한 말이 아니므로 쓰지 않는다. */
    val verdict: Effort? get() = effort ?: firstSetEffort?.takeIf { !loadEdited }

    /** "쉬웠다"만 있고 못 채운 세트가 없는 세션: 얼마나 쉬웠는지는 모른다 → "이만큼은 가능했다"는 하한으로만 쓴다. */
    val easyOnly: Boolean get() = verdict == Effort.EASY && hitTarget && !workingWeight

    /** 낮춘 무게를 피드백 없이 마침, 또는 쉬웠다고만 함 → 추정치를 내리지 못하는 하한 근거. */
    val floor: Boolean get() = (reduced && !strong) || easyOnly

    /** 근거의 세기(DESIGN 2.2). */
    val weight: Double get() = when { weak -> 0.25; strong -> 1.0; else -> 0.5 }
}

/** 세션 한 번의 요약(Day 회전용). planDayNumber 는 지금 플랜의 세션일 때만(다른 플랜이면 null). */
internal class SessionInfo(val sessionId: Long, val date: LocalDate, val planDayNumber: Int?, val setsByExercise: Map<Long, Int>) {
    val totalSets: Int get() = setsByExercise.values.sum()
}

/**
 * 기록을 "믿을 수 있는 근거"로 바꾼다(DESIGN 2.2, 2.4, 13.2).
 * - 완료된 세트만. 세션이 끝났는지는 보지 않는다.
 * - 누르기만 한 세트(가짜 탭)는 버리고, 끝에 한꺼번에 체크한 세션은 약한 근거로 둔다.
 * - 처방 없이 적힌 무게가 그 종목의 처방 있는 기록·같은 계열·표 기본값과 크게 어긋나면(양쪽 방향) 버린다.
 */
internal class Evidence(val input: EngineInput) {
    val today: LocalDate = input.today
    private val profileCache = HashMap<Long, LoadProfile?>()

    fun profileOf(exerciseId: Long): LoadProfile? =
        profileCache.getOrPut(exerciseId) { input.exercises[exerciseId]?.let { input.catalog.resolve(it) } }

    /**
     * 체중. 프로필에 없는데 보조 머신 기록의 보조 무게가 기본 체중 이상이면, 그보다 무거운 사람으로 본다 —
     * 기본값(여 55kg)으로 두면 보조 60kg 기록이 전부 "드는 무게 0 이하"로 버려져 영영 첫 처방이었다.
     */
    val bodyWeight: Double = run {
        val base = Rules.bodyWeight(input.profile)
        if (input.profile.weightKg?.let { it in 25.0..300.0 } == true) return@run base
        fun assisted(id: Long) = profileOf(id)?.loadUnit == LoadUnit.ASSIST
        val top = (input.history.asSequence().filter { it.completed && assisted(it.exerciseId) }.map { it.loadKg } +
            input.workingWeights.asSequence().filter { assisted(it.exerciseId) }.map { it.loadKg })
            .filter { it.isFinite() && it <= MAX_ASSIST_KG }.maxOrNull()
        if (top != null && top >= base) top + ASSIST_HEADROOM_KG else base
    }

    fun space(profile: LoadProfile) = LoadSpace(profile.loadUnit, bodyWeight)

    private class TSet(val set: PerformedSet, val weak: Boolean)

    /** 누르기만 한 것으로 보고 뺀 세트(종목별). 이유 문장용 — 근거로는 쓰지 않는다. */
    private val tapped = HashMap<Long, MutableList<PerformedSet>>()

    /** 무게 종목에 0kg 으로 적은 완료 세트 — 무게 근거는 아니지만 그날 그 Day 를 한 것은 맞다(회전용). */
    private val zeroLoad = ArrayList<PerformedSet>()

    private val trusted: List<TSet> = trustedSets()

    /** 종목별 기록(날짜순). 버려진 기록도 들어 있다(discarded 로 구분). */
    val sessions: Map<Long, List<SessionEv>> = buildSessions()

    val sessionInfos: List<SessionInfo> = trusted.groupBy { it.set.sessionId }.map { (sid, sets) ->
        SessionInfo(sid, sets.minOf { it.set.date }, sets.firstNotNullOfOrNull { currentPlanDay(it.set) },
            sets.groupBy { it.set.exerciseId }.mapValues { it.value.size })
    }.sortedWith(compareBy({ it.date }, { it.sessionId }))

    /** Day 회전용: [sessionInfos] 에 무게를 0 으로 적은 세트까지 센 것. */
    val rotationInfos: List<SessionInfo> by lazy {
        if (zeroLoad.isEmpty()) sessionInfos
        else (trusted.map { it.set } + zeroLoad).groupBy { it.sessionId }.map { (sid, sets) ->
            SessionInfo(sid, sets.minOf { it.date }, sets.firstNotNullOfOrNull { currentPlanDay(it) },
                sets.groupBy { it.exerciseId }.mapValues { it.value.size })
        }.sortedWith(compareBy({ it.date }, { it.sessionId }))
    }

    /** 그 세트의 Day 번호 — 지금 플랜의 세션일 때만. 플랜 id 를 모르는 옛 기록은 그대로 믿는다. */
    fun currentPlanDay(s: PerformedSet): Int? {
        val planId = input.plan?.planId
        return s.planDayNumber?.takeIf { s.planId == null || planId == null || s.planId == planId }
    }

    /** 믿을 수 있는 세션 수(첫 2주 판정용). */
    val trustedSessionCount: Int get() = sessionInfos.size

    /**
     * 한 세트만 하고 끝낸 둘러보기 세션(그 Day 를 '했다'고 칠 수도 없는). 그 종목의 기록으로는 남지만
     * 계열의 근력 근거·환산·"그날 그 부위를 했다"로는 치지 않는다.
     */
    private val tourSessions: Set<Long> = trusted.groupBy { it.set.sessionId }.filter { (sid, sets) ->
        if (sets.size != 1) return@filter false
        val day = currentPlanDay(sets[0].set)?.let { n -> input.plan?.days?.firstOrNull { it.dayNumber == n } } ?: return@filter true
        val planned = input.prescribedDaySets[sid]?.takeIf { it > 0 } ?: day.exercises.sumOf { it.sets ?: 3 }
        planned > 2
    }.keys

    fun isTour(sessionId: Long): Boolean = sessionId in tourSessions

    private val lastTrainedByFamily: Map<Family, LocalDate> = run {
        val out = HashMap<Family, LocalDate>()
        for (t in trusted) {
            if (isTour(t.set.sessionId)) continue
            val f = profileOf(t.set.exerciseId)?.family ?: continue
            val cur = out[f]
            if (cur == null || t.set.date.isAfter(cur)) out[f] = t.set.date
        }
        out
    }

    /** 그 계열을 마지막으로 믿을 수 있게 한 날(어떤 종목이든). */
    fun familyLastTrained(f: Family): LocalDate? = lastTrainedByFamily[f]

    private val lastEvidenceByFamily: Map<Family, LocalDate> by lazy { familyEvidence(weightedOnly = false) }
    /** 무게 종목의 쉰 기간은 무게 기록만 메운다 — 맨몸 스쿼트가 300일 쉰 바벨 스쿼트의 감량을 지우던 것. */
    private val lastWeightedByFamily: Map<Family, LocalDate> by lazy { familyEvidence(weightedOnly = true) }

    private fun familyEvidence(weightedOnly: Boolean): Map<Family, LocalDate> {
        val dropped = HashSet<Pair<Long, Long>>()
        for ((id, ss) in sessions) for (x in ss) if (x.discard == Discard.COPY) dropped += id to x.sessionId
        val out = HashMap<Family, LocalDate>()
        // 맨몸 종목은 제대로 한 세션만 센다(두 세트 이상, 세트마다 5회·10초 이상): 무릎 푸시업 1회 한 세트로
        // 두 달 쉰 벤치프레스의 쉰 기간 감량이 지워지고 오히려 무게가 오르던 것(리뷰 12-15). 푸시업을 꾸준히 했으면 벤치도 쉰 것이 아니다(4.4).
        val realBw: Set<Pair<Long, Long>> = trusted.filter { profileOf(it.set.exerciseId)?.weighted == false }
            .groupBy { it.set.exerciseId to it.set.sessionId }
            .filterValues { ts -> ts.count { t -> (t.set.seconds ?: t.set.reps) >= MIN_BW_EVIDENCE_REPS } >= MIN_BW_EVIDENCE_SETS }.keys
        for (t in trusted) {
            if ((t.set.exerciseId to t.set.sessionId) in dropped || isTour(t.set.sessionId)) continue
            val p = profileOf(t.set.exerciseId) ?: continue
            if (weightedOnly && !p.weighted) continue
            if (!p.weighted && (t.set.exerciseId to t.set.sessionId) !in realBw) continue
            val f = p.family
            val cur = out[f]
            if (cur == null || t.set.date.isAfter(cur)) out[f] = t.set.date
        }
        // 완료 표시는 안 했지만 "힘들었어요" 같은 피드백을 남긴 종목: 무게 근거는 아니어도 그날 그 계열을 한 것은 맞다.
        // 이것을 안 세면 쉰 적 없는 사람의 무게를 "오랜만"이라며 또 낮추게 된다(13장 6-6).
        for (s in input.history) {
            if (s.completed || (s.effort == null && s.firstSetEffort == null)) continue
            if (s.date.isAfter(today) || s.date.isBefore(today.minusDays(HISTORY_DAYS)) || s.sessionId == input.activeSessionId) continue
            val p = profileOf(s.exerciseId) ?: continue
            if (weightedOnly && !p.weighted) continue
            val cur = out[p.family]
            if (cur == null || s.date.isAfter(cur)) out[p.family] = s.date
        }
        return out
    }

    /**
     * 그 계열을 마지막으로 한 날 — 복사로 의심해 뺀 기록은 세지 않는다(한 번 튄 값은 그날 그 종목을 한 것은 맞으므로 센다).
     * 무게 계산용이다: 출처를 못 믿는 기록이 "최근에 했다"는 근거로만 살아남아 쉰 기간 감량을 지우면 안 된다(13장 5-6).
     */
    fun familyLastEvidence(f: Family, weightedOnly: Boolean = false): LocalDate? =
        if (weightedOnly) lastWeightedByFamily[f] else lastEvidenceByFamily[f]

    /**
     * [after] 뒤에 처방을 받고 해 봤지만 하나도 못 든 가장 최근 세션: "힘들었어요" 답이 있거나 0회로 완료한 세트가 있다.
     * 아무 표시 없이 열어만 둔 세션은 해 본 것인지 알 수 없어 치지 않는다.
     */
    fun failedAttempt(exerciseId: Long, after: LocalDate): PerformedSet? = input.history.filter {
        it.exerciseId == exerciseId && it.sessionId != input.activeSessionId && it.date.isAfter(after) && !it.date.isAfter(today) && it.rx?.loadKg != null
    }.groupBy { it.sessionId }.values.filter { rows ->
        rows.none { it.completed && it.reps > 0 } &&
            rows.any { it.effort == Effort.HARD || it.firstSetEffort == Effort.HARD || (it.completed && it.reps == 0) }
    }.map { it.first() }.maxWithOrNull(compareBy({ it.date }, { it.sessionId }))

    fun accepted(exerciseId: Long): List<SessionEv> = sessions[exerciseId].orEmpty().filter { !it.discarded }

    /** 그 종목의 가장 최근 기록이 근거에서 빠졌으면 그 기록(이유 문장용). */
    fun discardedLatest(exerciseId: Long): SessionEv? = sessions[exerciseId].orEmpty().lastOrNull { !it.workingWeight }?.takeIf { it.discarded }

    /**
     * 그 종목의 가장 최근 기록이 누르기만 한 것으로 빠졌으면 그 무게(실제로 드는 무게 기준). 받아들인 기록이 더 최근이면 null.
     * 사용자 화면에는 그 기록이 남아 있으므로, 처방이 그보다 가벼우면 까닭을 말해 준다.
     */
    fun tappedLatest(exerciseId: Long): Double? {
        val p = profileOf(exerciseId)?.takeIf { it.weighted } ?: return null
        val t = tapped[exerciseId]?.maxWithOrNull(compareBy<PerformedSet>({ it.date }, { it.sessionId }, { it.loadKg })) ?: return null
        val last = sessions[exerciseId].orEmpty().lastOrNull { !it.workingWeight }
        if (last != null && (last.date.isAfter(t.date) || (last.date == t.date && last.sessionId >= t.sessionId))) return null
        return space(p).toEff(t.loadKg).takeIf { it > 0 }
    }

    /** 장비 종류별로 사용자가 실제로 쓴 무게(표기 단위 kg). 근거에서 뺀 기록의 무게는 칸으로 배우지 않는다. */
    val learned: Map<LadderKind, Set<Double>>

    /** 장비 종류별로, 기본 칸 중 그 사람 헬스장에는 없는 것으로 보이는 칸(표기 단위 kg). */
    private val missing: Map<LadderKind, Set<Double>>

    fun ladder(profile: LoadProfile): Ladder {
        val kind = profile.ladder ?: return Ladder(emptyList())
        return Load.ladder(kind, learned[kind].orEmpty(), space(profile), missing[kind].orEmpty())
    }

    /** 한 손 기준인지 물어볼 기록(버리지 않음). */
    val unitSuspects: MutableSet<SessionEv> = HashSet()

    init {
        markOutliers()
        learned = buildLearned()
        missing = buildMissing()
    }

    // ── 믿을 수 있는 세트 ────────────────────────────────────────────

    private fun trustedSets(): List<TSet> {
        val from = today.minusDays(HISTORY_DAYS)
        val clean = input.history.filter { s ->
            s.completed && s.sessionId != input.activeSessionId && !s.date.isAfter(today) && !s.date.isBefore(from) && (sane(s) || isZeroLoad(s))
        }
        val out = ArrayList<TSet>()
        for ((_, sets) in clean.groupBy { it.sessionId }.toSortedMap()) {
            val timed = sets.filter { it.completedAtEpochSec != null }.sortedBy { it.completedAtEpochSec }
            val times = timed.map { it.completedAtEpochSec!! }
            // 10초 안에 이어 누른 세트들을 한 묶음으로 본다. 3세트 이상인 묶음은 누르기만 한 것이다(2.2).
            // 예외 — 끝에 한꺼번에 체크하는 옛 방식: 세션을 연 지 10분 넘은 어느 묶음부터 세션 끝까지가 그 세션 세트의 절반 이상이고,
            // 그 구간 세트의 80% 이상이 이어 누른 것이면(건너뛴 종목 때문에 묶음이 갈라져도) 약한 근거로 받는다.
            // 운동하다가 한 종목만 연타한 것은 뒤에 제대로 한 세트가 이어지므로 받아 주지 않는다.
            val start = sets.firstNotNullOfOrNull { it.sessionStartEpochSec }
            val rapid = HashSet<PerformedSet>()
            val batch = HashSet<PerformedSet>()
            fun close(k: Int) = (k > 0 && times[k] - times[k - 1] <= FAKE_TAP_WINDOW_SEC) || (k < times.size - 1 && times[k + 1] - times[k] <= FAKE_TAP_WINDOW_SEC)
            var i = 0
            while (i < timed.size) {
                var j = i
                while (j + 1 < timed.size && times[j + 1] - times[j] <= FAKE_TAP_WINDOW_SEC) j++
                if (j - i + 1 >= 3) {
                    val tail = timed.size - i
                    val isBatch = start != null && times[i] - start >= BATCH_CHECK_MIN_SEC && tail * 2 >= timed.size &&
                        (i until timed.size).count { close(it) } * 5 >= tail * 4
                    if (isBatch) { batch += timed.subList(i, timed.size); break }
                    rapid += timed.subList(i, j + 1)
                }
                i = j + 1
            }
            for (s in sets.sortedWith(SET_ORDER)) {
                if (s in rapid) { if (!isZeroLoad(s)) tapped.getOrPut(s.exerciseId) { ArrayList() } += s; continue }
                if (isZeroLoad(s)) { zeroLoad += s; continue }
                out += TSet(s, weak = s in batch || s.source == SetSource.CHAT_LOG)
            }
        }
        return out
    }

    private fun isZeroLoad(s: PerformedSet): Boolean {
        val p = profileOf(s.exerciseId) ?: return false
        return p.weighted && p.loadUnit != LoadUnit.ASSIST && s.loadKg == 0.0 && s.reps in 1..MAX_REPS
    }

    private fun sane(s: PerformedSet): Boolean {
        if (!s.loadKg.isFinite() || s.loadKg < 0 || s.loadKg > MAX_LOAD_KG) return false
        val p = profileOf(s.exerciseId)
        return when {
            p == null -> s.reps >= 1
            p.loadUnit == LoadUnit.TIME -> (s.seconds ?: s.reps) in 1..MAX_SECONDS
            p.loadUnit == LoadUnit.NONE -> s.reps in 1..MAX_BW_REPS
            p.loadUnit == LoadUnit.ASSIST -> s.reps in 1..MAX_REPS && space(p).toEff(s.loadKg) > 0
            else -> s.reps in 1..MAX_REPS && s.loadKg > 0
        }
    }

    // ── 종목별 세션 ──────────────────────────────────────────────────

    private class Working(val loadKg: Double, val atLoad: List<PerformedSet>, val work: List<PerformedSet>)

    /**
     * 그 세션의 기준 무게. 기본은 가장 많이 쓴 무게(같으면 나중 세트)이고, 워밍업·피라미드·백오프일 때만 **위로** 바꾼다
     * (아래로 바꾸는 규칙은 시뮬레이터에서 "저절로 내림"(G5)을 만들었다).
     * - 워밍업: 고른 무게가 85% 이하로 가볍고, 그 세트들 뒤에 범위 시작까지 한 더 무거운 세트가 있다.
     * - 피라미드·백오프: 더 무거운 무게를 먼저 하고 내려왔다. 그 무게의 세트가 적지 않고 목표를 채웠다("힘들었어요" 제외).
     */
    private fun workingSets(
        sets: List<PerformedSet>, rx: IssuedRx?, firstEffort: Effort?, space: LoadSpace, count: (PerformedSet) -> Int,
    ): Working {
        fun eff(s: PerformedSet) = space.toEff(s.loadKg)
        class G(val kg: Double, val members: List<PerformedSet>) {
            val eff = space.toEff(kg)
            val from = members.minOf { it.setNumber }
            val last = members.maxOf { it.setNumber }
        }
        val groups = sets.groupBy { r2(it.loadKg) }.map { (kg, v) -> G(kg, v.sortedWith(SET_ORDER)) }
        var pick = groups.sortedWith(compareByDescending<G> { it.members.size }.thenByDescending { it.last }.thenByDescending { it.kg }).first()
        val bottom = rx?.repLo ?: MIN_WORK_REPS
        val target = rx?.targetReps ?: MIN_WORK_REPS
        val heavier = groups.filter { it.eff > pick.eff + 0.005 }.sortedByDescending { it.eff }
        val better = heavier.firstOrNull { h ->
            val rampUp = pick.eff <= h.eff * WARMUP_RATIO + EPS && pick.last < h.from && h.members.any { count(it) >= bottom }
            val cameDown = h.from < pick.from && h.members.size >= pick.members.size && firstEffort != Effort.HARD &&
                h.members.any { count(it) >= target }
            rampUp || cameDown
        }
        if (better != null) pick = better
        // 본 무게(처방이 더 가벼우면 처방)보다 훨씬 가볍게, 본 무게에 앞서 한 세트는 워밍업이다 — 실패로도 첫 세트로도 치지 않는다.
        val ref = minOf(pick.eff, rx?.loadKg?.let { space.toEff(it) } ?: pick.eff)
        val work = sets.filterNot { eff(it) <= ref * WARMUP_RATIO + EPS && ref - eff(it) >= WARMUP_MIN_GAP_KG && it.setNumber < pick.from }
        return Working(pick.kg, pick.members, work.ifEmpty { sets })
    }

    private fun buildSessions(): Map<Long, List<SessionEv>> {
        val out = HashMap<Long, MutableList<SessionEv>>()
        // 완료하지 못한 세트는 근거가 아니지만, "그 무게를 해 보다가 그만뒀다"는 사실은 남는다(13장 6-2).
        val unfinished = input.history.filter { !it.completed && it.loadKg.isFinite() && it.loadKg > 0 && it.loadKg <= MAX_LOAD_KG }
            .groupBy { it.sessionId to it.exerciseId }
        for ((exId, bySession) in trusted.groupBy { it.set.exerciseId }) {
            val profile = profileOf(exId) ?: continue
            val space = space(profile)
            for ((sid, tsets) in bySession.groupBy { it.set.sessionId }) {
                // 입력 순서와 상관없이 같은 결과가 나오게 세트를 한 가지 순서로 세운다(같은 종목이 한 세션에 두 번 들어와도).
                val sets = tsets.map { it.set }.sortedWith(SET_ORDER)
                val rx = sets.firstNotNullOfOrNull { it.rx }
                val effort = sets.firstNotNullOfOrNull { it.effort }
                val firstEffort = sets.firstNotNullOfOrNull { it.firstSetEffort }
                val time = profile.loadUnit == LoadUnit.TIME
                fun count(s: PerformedSet) = if (time) (s.seconds ?: s.reps) else s.reps
                // 기준 무게와 그 무게의 세트(고른 묶음 그대로 쓴다 — 반올림한 값으로 다시 찾으면 10.125kg 같은 무게는
                // 10.13 과 0.005 넘게 차이 나 한 세트도 안 남고 minOf 가 예외를 던졌다(사용자 전체 추천이 멈춤)).
                val pick = if (profile.weighted) workingSets(sets, rx, firstEffort, space, ::count) else null
                val loadKg = pick?.loadKg ?: 0.0
                val atLoad = pick?.atLoad ?: sets
                // 워밍업을 뺀 세트. 첫 세트가 워밍업이었으면 그 뒤의 '첫 세트 답'은 본 무게에 대한 말이 아니다.
                val work = pick?.work ?: sets
                val firstEffortOfWork = firstEffort?.takeIf { work.first() === sets.first() }
                val reps = atLoad.minOf { count(it) }
                val target = rx?.targetReps ?: 1
                val underDone = profile.weighted && atLoad.count { count(it) >= target } * 2 <
                    atLoad.size + unfinished[sid to exId].orEmpty().count { r2(it.loadKg) == loadKg }
                val rxLoadKg = rx?.loadKg
                val loadEdited = profile.weighted && rxLoadKg != null && !same(rxLoadKg, loadKg)
                val repsEdited = rx != null && work.any { count(it) != (if (time) rx.targetSeconds ?: rx.targetReps else rx.targetReps) }
                val e1rm = if (profile.weighted) sets.maxOf { s ->
                    val rir = if (rx != null && s.reps < rx.targetReps) 0.0 else Rules.rirOf(effort)
                    e1rmOf(space.toEff(s.loadKg), s.reps, rir)
                } else 0.0
                val load = if (profile.weighted) space.toEff(loadKg) else 0.0
                val rxLoad = if (profile.weighted) rxLoadKg?.let { space.toEff(it) } else null
                val adjusted = loadEdited && rxLoad != null &&
                    ((firstEffortOfWork == Effort.EASY && load > rxLoad) || (firstEffortOfWork == Effort.HARD && load < rxLoad))
                out.getOrPut(exId) { ArrayList() } += SessionEv(
                    exerciseId = exId, sessionId = sid, date = sets.minOf { it.date },
                    load = load, loadKg = loadKg, reps = reps, setCount = sets.size,
                    rx = rx, effort = effort, firstSetEffort = firstEffortOfWork,
                    underDone = underDone,
                    addedKg = if (profile.weighted) 0.0 else sets.maxOf { it.loadKg },
                    top = if (profile.weighted) sets.maxOf { space.toEff(it.loadKg) } else 0.0,
                    weak = tsets.all { it.weak }, workingWeight = false,
                    loadEdited = loadEdited, edited = loadEdited || repsEdited, e1rm = e1rm,
                    rxBase = if (profile.weighted) rx?.baseLoadKg?.let { space.toEff(it) } else null,
                    rxLoad = rxLoad, firstReps = count(atLoad.first()), adjusted = adjusted,
                    uniform = work.all { same(it.loadKg, work.first().loadKg) && count(it) == count(work.first()) },
                    provenBelow = if (profile.weighted) sets.filter { space.toEff(it.loadKg) < load - 0.005 && count(it) >= (rx?.targetReps ?: reps) }
                        .maxOfOrNull { space.toEff(it.loadKg) } else null,
                    firstLoad = if (profile.weighted) space.toEff(work.first().loadKg) else 0.0,
                    timeKey = sets.mapNotNull { it.sessionStartEpochSec }.minOrNull() ?: 0L,
                    // 더 무거운 무게로 목표를 못 채운 세트. 첫 세트가 쉬워 올렸다가 끝내지 못한(완료 표시가 없는) 세트도 여기에 넣는다.
                    failedAbove = if (profile.weighted && rx != null) (
                        work.filter { count(it) < rx.targetReps } +
                            (if (firstEffortOfWork == Effort.EASY) unfinished[sid to exId].orEmpty().filter { it.reps < rx.targetReps } else emptyList())
                        ).map { space.toEff(it.loadKg) }.filter { it > load + 0.005 }.minOrNull() else null,
                )
            }
        }
        // "내 무게" 입력은 가장 센 근거의 가짜 세션으로 넣는다(같은 날이면 실제 세션 뒤).
        input.workingWeights.withIndex()
            .filter { (_, w) -> !w.date.isAfter(today) && !w.date.isBefore(today.minusDays(HISTORY_DAYS)) && w.reps in 1..MAX_REPS && w.loadKg.isFinite() && w.loadKg <= MAX_LOAD_KG }
            .forEach { (i, w) ->
                val profile = profileOf(w.exerciseId)?.takeIf { it.weighted } ?: return@forEach
                val eff = space(profile).toEff(w.loadKg)
                if (eff <= 0 || w.loadKg < 0) return@forEach
                out.getOrPut(w.exerciseId) { ArrayList() } += SessionEv(
                    exerciseId = w.exerciseId, sessionId = Long.MAX_VALUE - input.workingWeights.size + i, date = w.date,
                    load = eff, loadKg = r2(w.loadKg), reps = w.reps, setCount = 1, rx = null, effort = null, firstSetEffort = null,
                    weak = false, workingWeight = true, loadEdited = false, edited = false,
                    e1rm = e1rmOf(eff, w.reps, Rules.RIR_DEFAULT), rxBase = null, rxLoad = null,
                    // 같은 날 실제 운동과는 시각으로 순서를 정한다 — 아침에 적은 "내 무게"가 저녁의 실제 실패 기록을 덮던 것(리뷰 12-15).
                    timeKey = w.savedAtEpochSec ?: Long.MAX_VALUE,
                )
            }
        return out.mapValues { (_, v) -> v.sortedWith(compareBy({ it.date }, { it.timeKey }, { it.sessionId })) }
    }

    // ── 무게 칸 ──────────────────────────────────────────────────────

    /**
     * 사용자가 적은 무게는 그 헬스장에 실제로 있는 무게다(4.2). 단,
     * - 근거에서 뺀 기록(복사된 숫자)의 무게는 칸이 아니다.
     * - 장비의 가장 가벼운 칸보다 가벼운 무게(바벨 10kg, 핀 3kg)는 처방을 보고 직접 고쳐 적었거나 "내 무게"로 알려 준 경우에만 믿는다.
     */
    private fun buildLearned(): Map<LadderKind, Set<Double>> {
        val out = HashMap<LadderKind, MutableSet<Double>>()
        val dropped = HashSet<Pair<Long, Long>>()
        val anchoredSessions = HashSet<Pair<Long, Long>>()
        for ((id, ss) in sessions) for (s in ss) {
            if (s.discarded) dropped += id to s.sessionId
            if (s.rx != null) anchoredSessions += id to s.sessionId
        }
        for (t in trusted) {
            val kind = profileOf(t.set.exerciseId)?.takeIf { it.weighted }?.ladder ?: continue
            val key = t.set.exerciseId to t.set.sessionId
            if (key in dropped) continue
            val kg = r2(t.set.loadKg)
            if (kind != LadderKind.ASSIST && kg < Load.minStep(kind) - 0.005 && key !in anchoredSessions) continue
            out.getOrPut(kind) { HashSet() } += kg
        }
        for (w in input.workingWeights) {
            val kind = profileOf(w.exerciseId)?.takeIf { it.weighted }?.ladder ?: continue
            if (w.loadKg.isFinite() && w.loadKg >= 0 && w.loadKg <= MAX_LOAD_KG) out.getOrPut(kind) { HashSet() } += r2(w.loadKg)
        }
        return out
    }

    /**
     * 기본 칸 중 그 사람 헬스장에 없는 칸(13장 5-9). 없는 칸을 계속 처방하면 사람은 늘 가장 가까운 무게로 바꿔 들고 진행이 멈춘다.
     * - 기본 칸에 없는 무게를 실제로 썼으면(파운드 원판 27kg, 2.5kg 간격 덤벨 12.5kg) 바로 옆의 기본 칸(27.5kg, 12kg)은 그 무게로 갈음한다.
     * - 처방한 칸을 한 번도 쓴 적 없이 바로 옆 무게로 바꿔 했으면(7kg 처방 → 6kg) 그 칸은 없는 것으로 본다. 나중에 쓰면 다시 생긴다.
     * 칸을 빼기만 하고 새로 지어내지 않는다 — 처방은 언제나 기본 칸이거나 그 사람이 실제로 쓴 무게다.
     */
    private fun buildMissing(): Map<LadderKind, Set<Double>> {
        val out = HashMap<LadderKind, MutableSet<Double>>()
        for (kind in LadderKind.entries) {
            if (kind == LadderKind.ASSIST) continue
            val base = Load.baseSteps(kind)
            val used = learned[kind].orEmpty()
            fun localStep(i: Int): Double = minOf(if (i > 0) base[i] - base[i - 1] else Double.MAX_VALUE, if (i < base.size - 1) base[i + 1] - base[i] else Double.MAX_VALUE)
            val drop = HashSet<Double>()
            for ((i, b) in base.withIndex()) {
                if (used.any { same(it, b) }) continue
                if (used.any { abs(it - b) < NEAR_RUNG * localStep(i) - 0.005 && base.none { x -> same(x, it) } }) drop += b
            }
            // 처방한 칸을 쓰지 않고 바로 옆 무게로 바꿨으면 그 칸은 없다(13장 5-9). 한 번으로 충분하다 — 머신 첫 처방 5kg 을 10kg 으로 고친 것도
            // 그 사람에게 5kg 칸은 쓸모가 없다는 뜻이고(운영 378), 다시 쓰면 칸이 돌아온다. 두 번을 기다리게 바꿔 보았으나(리뷰 12-15)
            // 시뮬레이터에서 추적 오차가 0.109 → 0.118(시드 20261206)로 늘어 되돌렸다. 머신은 첫 처방이 조금 무거워도 된다(대표 결정 12-08).
            for ((id, ss) in sessions) {
                if (profileOf(id)?.takeIf { it.weighted }?.ladder != kind) continue
                for (s in ss) {
                    val rxKg = s.rx?.loadKg?.let { r2(it) } ?: continue
                    if (s.discarded || !s.choseOwn) continue
                    val i = base.indexOfFirst { same(it, rxKg) }
                    if (i < 0 || used.any { same(it, rxKg) }) continue
                    if (abs(s.loadKg - rxKg) <= localStep(i) + 0.005) drop += rxKg
                }
            }
            // 가진 것 중 가장 무거운 무게보다 위를 처방받고 두 번 그 무게로 되돌아왔으면(25kg 까지뿐인 홈짐 덤벨) 그 위 칸은 없는 것이다.
            val top = used.maxOrNull()
            if (top != null) {
                var bounced = 0
                for ((id, ss) in sessions) {
                    if (profileOf(id)?.takeIf { it.weighted }?.ladder != kind) continue
                    // 쉬웠다고 하면서도 더 무거운 처방을 따르지 않았으면 한 번으로 충분하다 — 더 무거운 것이 없다는 뜻이다.
                    for (s in ss) {
                        if (s.discarded || !s.choseOwn || !same(s.loadKg, top) || (s.rx?.loadKg ?: 0.0) <= top + 0.005) continue
                        // 어느 장비든 두 번 있어야 위 칸을 지운다. 덤벨은 "쉬웠다" 한 번으로 지웠는데(13장 6-5),
                        // 그 덤벨이 잠깐 사용 중이었던 한 번에 모든 덤벨 종목이 그 무게에 갇혔다(16장).
                        bounced++
                    }
                }
                if (bounced >= 2) drop += base.filter { it > top + 0.005 }
            }
            if (drop.isNotEmpty()) out[kind] = drop
        }
        return out
    }

    // ── 이상값 ───────────────────────────────────────────────────────

    private fun markOutliers() {
        val byFamily: Map<Family, List<Long>> = sessions.keys.sorted()
            .filter { id -> profileOf(id)?.let { it.weighted && it.ratio != null } == true }
            .groupBy { profileOf(it)!!.family }
        fun ratio(id: Long) = profileOf(id)!!.ratio!!

        /** 다른 종목들의 (기준 종목 환산) 근력 가중 중앙값. 없으면 null. */
        fun refOthers(family: Family, self: Long, only: (LoadProfile) -> Boolean, skip: Set<SessionEv>): Double? {
            val items = byFamily[family].orEmpty().filter { it != self && profileOf(it)!!.contributes && only(profileOf(it)!!) }.mapNotNull { id ->
                val ss = sessions[id].orEmpty().filter { !it.discarded && it !in skip }
                val e = Strength.exerciseE1rm(ss, today) ?: return@mapNotNull null
                (e / ratio(id)) to Strength.evidenceCount(ss, today)
            }
            return weightedMedian(items)
        }

        // 교체하면서 이전 종목의 숫자가 그대로 남은 기록(구버전 앱): 그날 Day 에 없는 종목인데 처방이 없고, 모든 세트가 같은 무게·횟수이고,
        // 그날 Day 의 무게 종목 하나가 통째로 빠져 있다. 사용자가 고른 숫자인지 알 수 없으므로 확인 전까지 근거로 쓰지 않는다(13.2).
        val planDays = input.plan?.days.orEmpty().associateBy { it.dayNumber }
        val doneBySession: Map<Long, Set<Long>> = trusted.groupBy({ it.set.sessionId }, { it.set.exerciseId }).mapValues { it.value.toSet() }
        val dayBySession: Map<Long, Int> = trusted.filter { currentPlanDay(it.set) != null }.groupBy { it.set.sessionId }
            .mapValues { (_, v) -> v.minOf { currentPlanDay(it.set)!! } }
        for ((id, ss) in sessions) for (s in ss) {
            if (s.anchored || !s.uniform || profileOf(id)?.weighted != true) continue
            val day = planDays[dayBySession[s.sessionId] ?: continue] ?: continue
            val planned = day.exercises.map { it.exerciseId }
            if (id in planned) continue
            val done = doneBySession[s.sessionId].orEmpty()
            // 의심되면 바로 버린다. 13장 5-6 (나)의 "범위 밖일 때만"으로 바꿔 보았으나(리뷰 12-15) 4,200명 시뮬레이터에서
            // 복사된 가짜 숫자가 살아남아 종목 간 환산 불일치(G8)가 0 → 246 이 됐다. 새 앱은 교체 종목에도 처방이 붙어 여기 걸리지 않는다.
            if (planned.any { it !in done && profileOf(it)?.weighted == true }) s.discard = Discard.COPY
        }

        // -1) 처방이 붙어 있어도 터무니없는 값(5000 → 500kg 오타)은 확인 전까지 배우지 않는다. 처방의 2배를 넘으면서 자기 기록·표로도
        //     설명이 안 되거나, 자기 최고의 3배를 넘는 것. 뒤 세션에서 다시 나오면 진짜로 드는 무게다.
        for ((id, ss) in sessions.toSortedMap()) {
            val p = profileOf(id) ?: continue
            if (!p.weighted) continue
            val table = p.ratio?.let { Rules.tableE1rm(p.family, input.profile) * Rules.onboardingMultiplier(input.profile, p.family.lower) * it } ?: continue
            for ((i, s) in ss.withIndex()) {
                if (s.workingWeight || !s.anchored || s.top <= 0) continue
                val earlier = ss.subList(0, i).filter { !it.discarded && !it.workingWeight }
                val bestLoad = earlier.maxOfOrNull { it.top } ?: 0.0
                val bestE1rm = earlier.maxOfOrNull { it.e1rm } ?: 0.0
                val overRx = s.rxLoad != null && s.top > ABSURD_RX_FACTOR * s.rxLoad && s.e1rm > ABSURD_REF_FACTOR * max(bestE1rm, table)
                val overOwn = bestLoad > 0 && s.top > ABSURD_OWN_FACTOR * bestLoad && s.top - bestLoad > ABSURD_OWN_GAP_KG && s.e1rm > ABSURD_REF_FACTOR * table
                if (!overRx && !overOwn) continue
                if (ss.drop(i + 1).none { it.top >= 0.8 * s.top }) s.discard = Discard.PEER
            }
        }

        // 0) 처방 있는 자기 기록과 어긋나는, 처방 없는 기록(13.2): 그 종목을 처방대로 해 온 무게의 1.6배 밖이면 양쪽 다 버린다.
        //    (교체할 때 다른 종목의 숫자가 복사된 세트 — 바벨 30kg 을 하던 사람의 벤치에 10kg, 5kg 을 들던 레이즈에 15kg.)
        for ((id, ss) in sessions.toSortedMap()) {
            val p = profileOf(id) ?: continue
            if (!p.weighted) continue
            val own = ss.filter { it.anchored && it.e1rm > 0 }
            if (own.isEmpty()) continue
            val ref = Strength.exerciseE1rm(own, today) ?: continue
            for (s in ss) {
                if (s.anchored || s.e1rm <= 0 || s.discarded) continue
                if (s.e1rm > OUTLIER_FACTOR * ref) s.discard = Discard.PEER
                else if (s.e1rm < ref / OUTLIER_FACTOR) s.discard = Discard.LOW
            }
        }

        // 1) 한 번만 튄 값: 그 전 기록의 중앙값보다 1.6배 넘게 무겁고, 뒤에 다시 나오지 않았고, 같은 계열 다른 종목도 받쳐 주지 않는 무게.
        val candidates = HashSet<SessionEv>()
        for (ss in sessions.values) {
            for ((i, s) in ss.withIndex()) {
                if (s.anchored || s.load <= 0 || s.discarded) continue
                val earlier = ss.subList(0, i).filter { it.load > 0 }
                if (earlier.size < 2) continue
                val med = median(earlier.map { it.load })
                if (s.load <= OUTLIER_FACTOR * med) continue
                val confirmed = ss.drop(i + 1).any { it.load >= 0.8 * s.load }
                if (!confirmed) candidates += s
            }
        }
        for (s in candidates.sortedWith(compareBy({ it.exerciseId }, { it.date }, { it.sessionId }))) {
            val p = profileOf(s.exerciseId)!!
            val ref = if (p.ratio != null) refOthers(p.family, s.exerciseId, { true }, candidates) else null
            val supported = ref != null && s.e1rm / p.ratio!! <= OUTLIER_FACTOR * ref
            if (!supported) s.discard = Discard.SPIKE
        }

        // 2) 프리웨이트끼리: 같은 계열의 다른 프리웨이트 종목보다 1.6배 넘게 센 것으로 나오는, 처방 없는 기록(한 손/양손 혼동, 교체 때 복사된 세트).
        //    머신·케이블은 기구마다 저항이 달라 서로 재지 않는다. 여러 번 한 옛 기록의 가벼운 쪽은 깎인 무게일 수 있어 버리지 않는다(2.4 가 읽는다).
        val free: (LoadProfile) -> Boolean = { it.loadUnit == LoadUnit.TOTAL || it.loadUnit == LoadUnit.PER_HAND }
        val peerRefs = HashMap<Long, Double>()
        for ((family, ids) in byFamily) for (id in ids) {
            val p = profileOf(id)!!
            if (!free(p) || !p.contributes) continue
            refOthers(family, id, free, emptySet())?.let { peerRefs[id] = it }
        }
        for ((id, ref) in peerRefs) for (s in sessions[id].orEmpty()) {
            if (s.discarded || s.e1rm / ratio(id) <= OUTLIER_FACTOR * ref) continue
            if (!s.anchored) s.discard = Discard.PEER
            else if (unitSuspect(s, profileOf(id)!!)) unitSuspects += s
        }

        // 3) 처방 없이 딱 한 번 적힌 기록(교체·추가한 종목의 첫 기록)은 견줄 자기 기록이 없다. 같은 계열 환산과 견주고,
        //    계열 기록도 없으면 표 기본값과 견준다. 환산·표가 덜 확실한 만큼 2.5배까지 봐주고, 그 밖이면 양쪽 다 버린다.
        val firstRefs = HashMap<SessionEv, Pair<Double, Double>>()
        for ((family, ids) in byFamily) for (id in ids) {
            val only = sessions[id].orEmpty().filter { !it.discarded }.singleOrNull()?.takeIf { !it.anchored } ?: continue
            val fam = refOthers(family, id, { true }, emptySet())
            val ref = fam ?: (Rules.tableE1rm(family, input.profile) * Rules.onboardingMultiplier(input.profile, family.lower)).takeIf { it > 0 } ?: continue
            // 표 기본값은 사람마다 크게 빗나간다(자기 신고 수준) — 계열 기록보다 넉넉히 봐준다.
            firstRefs[only] = ref to (if (fam != null) FIRST_COPY_FACTOR else TABLE_COPY_FACTOR)
        }
        for ((s, rf) in firstRefs) {
            val e = s.e1rm / ratio(s.exerciseId)
            if (e > rf.second * rf.first) s.discard = Discard.PEER
            else if (e < rf.first / rf.second) s.discard = Discard.LOW
        }
    }

    /**
     * 처방을 받고 한 기록이라도 한 손 무게 칸에 처방보다 무겁게 직접 적었으면 양손 합계로 적었을 수 있다(DESIGN 4.6).
     * 같은 계열 프리웨이트보다 1.6배 넘게 세게 나오면 [unitSuspects] 에 넣어 "한 손 기준이 맞나요?"를 묻는다 — 버리지는 않는다
     * (사용자가 직접 올린 무게는 존중한다). 예전에는 처방이 붙어 있다는 이유로 검사를 건너뛰어 아무것도 묻지 않았다.
     */
    private fun unitSuspect(s: SessionEv, p: LoadProfile): Boolean =
        p.loadUnit == LoadUnit.PER_HAND && !s.workingWeight && s.choseOwn && s.rxLoad != null && s.load > s.rxLoad + 0.005

    companion object {
        /** 기록을 읽는 기간. 쉰 기간 감량표(224일 이상 −25%)가 끝까지 쓰이도록 180일보다 길게 둔다(181일째에 처음 하는 종목으로 급락하던 것). */
        const val HISTORY_DAYS = 1095L
        const val FAKE_TAP_WINDOW_SEC = 10L
        const val BATCH_CHECK_MIN_SEC = 600L
        const val OUTLIER_FACTOR = 1.6
        /** 기본 칸에 없는 무게를 썼을 때, 칸 간격의 이 비율 안에 있는 기본 칸은 그 무게로 갈음한다. */
        const val NEAR_RUNG = 0.3
        const val FIRST_COPY_FACTOR = 2.5
        const val ABSURD_RX_FACTOR = 2.0
        const val ABSURD_REF_FACTOR = 4.0
        const val ABSURD_OWN_FACTOR = 3.0
        const val ABSURD_OWN_GAP_KG = 20.0
        /** 맨몸 종목이 "그 계열을 최근에 했다"는 근거가 되려면: 이 횟수(시간 종목은 초) 이상인 세트가 이만큼. */
        const val MIN_BW_EVIDENCE_REPS = 5
        const val MIN_BW_EVIDENCE_SETS = 2
        const val TABLE_COPY_FACTOR = 4.0
        /** 본 무게의 이 비율 이하로 앞서 한 세트는 워밍업 */
        const val WARMUP_RATIO = 0.85
        /** 작은 무게에서는 한 칸 차이(2.5 → 3kg)를 워밍업으로 치지 않는다 */
        const val WARMUP_MIN_GAP_KG = 5.0
        /** 처방 없는 기록에서 "그 무게를 해냈다"고 볼 횟수 */
        const val MIN_WORK_REPS = 5
        /** 보조 머신의 보조 무게로 믿을 수 있는 상한과, 체중을 모를 때 그 위에 두는 여유 */
        const val MAX_ASSIST_KG = 200.0
        const val ASSIST_HEADROOM_KG = 20.0
        const val MAX_LOAD_KG = 600.0
        const val MAX_REPS = 50
        const val MAX_BW_REPS = 300
        const val MAX_SECONDS = 7200

        /** 세트를 세우는 한 가지 순서: 세트 번호 → 완료 시각 → 무게 → 횟수 → 처방·피드백 유무. 입력 순서에 기대지 않는다. */
        private val SET_ORDER: Comparator<PerformedSet> = compareBy<PerformedSet>(
            { it.exerciseId }, { it.setNumber }, { it.completedAtEpochSec ?: Long.MAX_VALUE }, { it.loadKg }, { it.reps },
            { it.seconds ?: -1 }, { if (it.rx == null) 1 else 0 }, { it.rx?.loadKg ?: -1.0 }, { it.rx?.targetReps ?: -1 },
            { it.rx?.reasonCode?.ordinal ?: -1 }, { it.rx?.baseLoadKg ?: -1.0 },
            { it.effort?.ordinal ?: -1 }, { it.firstSetEffort?.ordinal ?: -1 }, { it.source.ordinal },
        )

        /** e1RM = 무게 × (1 + (횟수 + 남은 횟수) / 30). Epley 식에 여유(RIR)를 더한 형태. */
        fun e1rmOf(load: Double, reps: Int, rir: Double): Double = load * (1 + (reps + rir) / 30.0)

        fun median(xs: List<Double>): Double {
            val s = xs.sorted()
            return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
        }

        /** 가중 중앙값. 누적 가중치가 정확히 절반이면 다음 값과 평균. */
        fun weightedMedian(items: List<Pair<Double, Double>>): Double? {
            val xs = items.filter { it.second > 0 }.sortedBy { it.first }
            if (xs.isEmpty()) return null
            val half = xs.sumOf { it.second } / 2
            var acc = 0.0
            for ((i, x) in xs.withIndex()) {
                acc += x.second
                if (acc > half + 1e-12) return x.first
                if (abs(acc - half) <= 1e-12) return if (i + 1 < xs.size) (x.first + xs[i + 1].first) / 2 else x.first
            }
            return xs.last().first
        }
    }
}
