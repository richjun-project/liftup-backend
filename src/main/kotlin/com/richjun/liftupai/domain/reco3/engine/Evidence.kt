package com.richjun.liftupai.domain.reco3.engine

import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal fun daysBetween(from: LocalDate, to: LocalDate): Long = ChronoUnit.DAYS.between(from, to)

internal enum class Discard { SPIKE, PEER }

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
) {
    var discard: Discard? = null
    val discarded: Boolean get() = discard != null

    /** 처방·피드백·직접 입력 중 하나라도 있어 뜻이 분명한 기록. 없으면 옛 기록이거나 교체·추가한 종목. */
    val anchored: Boolean get() = rx != null || workingWeight || effort != null || firstSetEffort != null

    val strong: Boolean get() = workingWeight || edited || effort != null || firstSetEffort != null

    /** 엔진이 낮춘 무게를 그대로 한 세션. */
    val reduced: Boolean get() = rxBase != null && rxLoad != null && rxBase > rxLoad + 0.005 && !loadEdited

    /** 낮춘 무게를 피드백 없이 마침 → "이 무게는 가능했다"만 인정(추정치를 내리지 못함). */
    val floor: Boolean get() = reduced && !strong

    /** 근거의 세기(DESIGN 2.2). */
    val weight: Double get() = when { weak -> 0.25; strong -> 1.0; else -> 0.5 }
}

/** 세션 한 번의 요약(Day 회전용). */
internal class SessionInfo(val sessionId: Long, val date: LocalDate, val planDayNumber: Int?, val setsByExercise: Map<Long, Int>) {
    val totalSets: Int get() = setsByExercise.values.sum()
}

/**
 * 기록을 "믿을 수 있는 근거"로 바꾼다(DESIGN 2.2, 2.4, 13.2).
 * - 완료된 세트만. 세션이 끝났는지는 보지 않는다.
 * - 누르기만 한 세트(가짜 탭)는 버리고, 끝에 한꺼번에 체크한 세트는 약한 근거로 둔다.
 * - 처방 없이 적힌 무게가 한 번만 튀었거나 같은 계열의 다른 프리웨이트 종목과 1.6배 넘게 어긋나면 버린다.
 */
internal class Evidence(val input: EngineInput) {
    val today: LocalDate = input.today
    val bodyWeight: Double = Rules.bodyWeight(input.profile)
    private val profileCache = HashMap<Long, LoadProfile?>()

    fun profileOf(exerciseId: Long): LoadProfile? =
        profileCache.getOrPut(exerciseId) { input.exercises[exerciseId]?.let { input.catalog.resolve(it) } }

    fun space(profile: LoadProfile) = LoadSpace(profile.loadUnit, bodyWeight)

    private class TSet(val set: PerformedSet, val weak: Boolean)

    private val trusted: List<TSet> = trustedSets()

    /** 종목별 기록(날짜순). 버려진 기록도 들어 있다(discarded 로 구분). */
    val sessions: Map<Long, List<SessionEv>> = buildSessions()

    /** 장비 종류별로 사용자가 실제로 쓴 무게(표기 단위 kg). */
    val learned: Map<LadderKind, Set<Double>> = buildLearned()

    val sessionInfos: List<SessionInfo> = trusted.groupBy { it.set.sessionId }.map { (sid, sets) ->
        SessionInfo(sid, sets.minOf { it.set.date }, sets.firstNotNullOfOrNull { it.set.planDayNumber },
            sets.groupBy { it.set.exerciseId }.mapValues { it.value.size })
    }.sortedWith(compareBy({ it.date }, { it.sessionId }))

    /** 믿을 수 있는 세션 수(첫 2주 판정용). */
    val trustedSessionCount: Int get() = sessionInfos.size

    private val lastTrainedByFamily: Map<Family, LocalDate> = run {
        val out = HashMap<Family, LocalDate>()
        for (t in trusted) {
            val f = profileOf(t.set.exerciseId)?.family ?: continue
            val cur = out[f]
            if (cur == null || t.set.date.isAfter(cur)) out[f] = t.set.date
        }
        out
    }

    /** 그 계열을 마지막으로 믿을 수 있게 한 날(어떤 종목이든). */
    fun familyLastTrained(f: Family): LocalDate? = lastTrainedByFamily[f]

    fun accepted(exerciseId: Long): List<SessionEv> = sessions[exerciseId].orEmpty().filter { !it.discarded }

    fun ladder(profile: LoadProfile): Ladder {
        val kind = profile.ladder ?: return Ladder(emptyList())
        return Load.ladder(kind, learned[kind].orEmpty(), space(profile))
    }

    init {
        markOutliers()
    }

    // ── 믿을 수 있는 세트 ────────────────────────────────────────────

    private fun trustedSets(): List<TSet> {
        val from = today.minusDays(HISTORY_DAYS)
        val clean = input.history.filter { s ->
            s.completed && s.sessionId != input.activeSessionId && !s.date.isAfter(today) && !s.date.isBefore(from) && sane(s)
        }
        val out = ArrayList<TSet>()
        for ((_, sets) in clean.groupBy { it.sessionId }.toSortedMap()) {
            val timed = sets.filter { it.completedAtEpochSec != null }.sortedBy { it.completedAtEpochSec }
            val times = timed.map { it.completedAtEpochSec!! }
            val tapSession = (0..times.size - 3).any { times[it + 2] - times[it] <= FAKE_TAP_WINDOW_SEC }
            val rapid = HashSet<PerformedSet>()
            if (tapSession) {
                for (i in timed.indices) {
                    val prev = i > 0 && times[i] - times[i - 1] <= FAKE_TAP_WINDOW_SEC
                    val next = i < timed.size - 1 && times[i + 1] - times[i] <= FAKE_TAP_WINDOW_SEC
                    if (prev || next) rapid += timed[i]
                }
            }
            // 끝에 한꺼번에 체크하는 옛 방식: 세션을 연 지 10분 넘어서 몰아 누른 것은 약한 근거로 인정.
            val start = sets.firstNotNullOfOrNull { it.sessionStartEpochSec }
            val firstRapid = timed.firstOrNull { it in rapid }?.completedAtEpochSec
            val batchCheck = start != null && firstRapid != null && firstRapid - start >= BATCH_CHECK_MIN_SEC
            for (s in sets.sortedWith(compareBy({ it.exerciseId }, { it.setNumber }))) {
                val isRapid = s in rapid
                if (isRapid && !batchCheck) continue
                out += TSet(s, weak = isRapid || s.source == SetSource.CHAT_LOG)
            }
        }
        return out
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

    private fun buildSessions(): Map<Long, List<SessionEv>> {
        val out = HashMap<Long, MutableList<SessionEv>>()
        for ((exId, bySession) in trusted.groupBy { it.set.exerciseId }) {
            val profile = profileOf(exId) ?: continue
            val space = space(profile)
            for ((sid, tsets) in bySession.groupBy { it.set.sessionId }) {
                val sets = tsets.map { it.set }.sortedBy { it.setNumber }
                val rx = sets.firstNotNullOfOrNull { it.rx }
                val effort = sets.firstNotNullOfOrNull { it.effort }
                val firstEffort = sets.firstNotNullOfOrNull { it.firstSetEffort }
                val time = profile.loadUnit == LoadUnit.TIME
                fun count(s: PerformedSet) = if (time) (s.seconds ?: s.reps) else s.reps
                // 가장 많이 쓴 무게. 같으면 나중 세트의 무게(첫 세트 확인으로 바꾼 뒤의 무게).
                val loadKg = if (profile.weighted) {
                    sets.groupBy { r2(it.loadKg) }.entries
                        .sortedWith(compareByDescending<Map.Entry<Double, List<PerformedSet>>> { it.value.size }.thenByDescending { e -> e.value.maxOf { it.setNumber } })
                        .first().key
                } else 0.0
                val atLoad = if (profile.weighted) sets.filter { same(it.loadKg, loadKg) } else sets
                val reps = atLoad.minOf { count(it) }
                val rxLoadKg = rx?.loadKg
                val loadEdited = profile.weighted && rxLoadKg != null && !same(rxLoadKg, loadKg)
                val repsEdited = rx != null && sets.any { count(it) != (if (time) rx.targetSeconds ?: rx.targetReps else rx.targetReps) }
                val e1rm = if (profile.weighted) sets.maxOf { s ->
                    val rir = if (rx != null && s.reps < rx.targetReps) 0.0 else Rules.rirOf(effort)
                    e1rmOf(space.toEff(s.loadKg), s.reps, rir)
                } else 0.0
                out.getOrPut(exId) { ArrayList() } += SessionEv(
                    exerciseId = exId, sessionId = sid, date = sets.minOf { it.date },
                    load = if (profile.weighted) space.toEff(loadKg) else 0.0, loadKg = loadKg, reps = reps, setCount = sets.size,
                    rx = rx, effort = effort, firstSetEffort = firstEffort,
                    weak = tsets.all { it.weak }, workingWeight = false,
                    loadEdited = loadEdited, edited = loadEdited || repsEdited, e1rm = e1rm,
                    rxBase = if (profile.weighted) rx?.baseLoadKg?.let { space.toEff(it) } else null,
                    rxLoad = if (profile.weighted) rxLoadKg?.let { space.toEff(it) } else null,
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
                )
            }
        return out.mapValues { (_, v) -> v.sortedWith(compareBy({ it.date }, { it.sessionId })) }
    }

    private fun buildLearned(): Map<LadderKind, Set<Double>> {
        val out = HashMap<LadderKind, MutableSet<Double>>()
        for (t in trusted) {
            val kind = profileOf(t.set.exerciseId)?.takeIf { it.weighted }?.ladder ?: continue
            out.getOrPut(kind) { HashSet() } += r2(t.set.loadKg)
        }
        for (w in input.workingWeights) {
            val kind = profileOf(w.exerciseId)?.takeIf { it.weighted }?.ladder ?: continue
            if (w.loadKg.isFinite() && w.loadKg >= 0 && w.loadKg <= MAX_LOAD_KG) out.getOrPut(kind) { HashSet() } += r2(w.loadKg)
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

        // 1) 한 번만 튄 값: 그 전 기록의 중앙값보다 1.6배 넘게 무겁고, 뒤에 다시 나오지 않았고, 같은 계열 다른 종목도 받쳐 주지 않는 무게.
        val candidates = HashSet<SessionEv>()
        for (ss in sessions.values) {
            for ((i, s) in ss.withIndex()) {
                if (s.anchored || s.load <= 0) continue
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
        //    머신·케이블은 기구마다 저항이 달라 서로 재지 않는다. 위쪽만 버린다(가벼운 쪽을 버리면 무거운 처방이 나가므로).
        val free: (LoadProfile) -> Boolean = { it.loadUnit == LoadUnit.TOTAL || it.loadUnit == LoadUnit.PER_HAND }
        val peerRefs = HashMap<Long, Double>()
        for ((family, ids) in byFamily) for (id in ids) {
            val p = profileOf(id)!!
            if (!free(p) || !p.contributes) continue
            refOthers(family, id, free, emptySet())?.let { peerRefs[id] = it }
        }
        for ((id, ref) in peerRefs) for (s in sessions[id].orEmpty()) {
            if (!s.discarded && !s.anchored && s.e1rm / ratio(id) > OUTLIER_FACTOR * ref) s.discard = Discard.PEER
        }

        // 3) 머신·케이블 종목을 처방 없이 처음 한 기록이 계열 환산의 2.5배를 넘으면 버린다(바벨 무게가 그대로 복사된 경우).
        val firstRefs = HashMap<SessionEv, Double>()
        for ((family, ids) in byFamily) for (id in ids) {
            val p = profileOf(id)!!
            if (free(p)) continue
            val only = sessions[id].orEmpty().filter { !it.discarded }.singleOrNull()?.takeIf { !it.anchored } ?: continue
            refOthers(family, id, { true }, emptySet())?.let { firstRefs[only] = it }
        }
        for ((s, ref) in firstRefs) if (s.e1rm / ratio(s.exerciseId) > FIRST_COPY_FACTOR * ref) s.discard = Discard.PEER
    }

    companion object {
        const val HISTORY_DAYS = 180L
        const val FAKE_TAP_WINDOW_SEC = 10L
        const val BATCH_CHECK_MIN_SEC = 600L
        const val OUTLIER_FACTOR = 1.6
        const val FIRST_COPY_FACTOR = 2.5
        const val MAX_LOAD_KG = 600.0
        const val MAX_REPS = 50
        const val MAX_BW_REPS = 300
        const val MAX_SECONDS = 7200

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
                if (kotlin.math.abs(acc - half) <= 1e-12) return if (i + 1 < xs.size) (x.first + xs[i + 1].first) / 2 else x.first
            }
            return xs.last().first
        }
    }
}
