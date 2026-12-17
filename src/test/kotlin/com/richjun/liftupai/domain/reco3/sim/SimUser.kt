package com.richjun.liftupai.domain.reco3.sim

import com.richjun.liftupai.domain.reco3.engine.Effort
import com.richjun.liftupai.domain.reco3.engine.EngineInput
import com.richjun.liftupai.domain.reco3.engine.Evidence
import com.richjun.liftupai.domain.reco3.engine.ExerciseRx
import com.richjun.liftupai.domain.reco3.engine.Family
import com.richjun.liftupai.domain.reco3.engine.IssuedRx
import com.richjun.liftupai.domain.reco3.engine.Kit
import com.richjun.liftupai.domain.reco3.engine.LadderKind
import com.richjun.liftupai.domain.reco3.engine.Level
import com.richjun.liftupai.domain.reco3.engine.LoadProfile
import com.richjun.liftupai.domain.reco3.engine.LoadUnit
import com.richjun.liftupai.domain.reco3.engine.PerformedSet
import com.richjun.liftupai.domain.reco3.engine.ProfileSnapshot
import com.richjun.liftupai.domain.reco3.engine.ReasonCode
import com.richjun.liftupai.domain.reco3.engine.Reco3
import com.richjun.liftupai.domain.reco3.engine.Role
import com.richjun.liftupai.domain.reco3.engine.SessionRx
import com.richjun.liftupai.domain.reco3.engine.Strength
import com.richjun.liftupai.domain.reco3.engine.TrainingContext
import com.richjun.liftupai.domain.reco3.engine.WorkingWeight
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 처방 하나를 사람이 마주한 순간의 기록(지표용). 무게는 실제로 드는 무게(보조 머신은 체중 − 보조). */
class RxSeen(val eff: Double, val baseEff: Double?, val target: Int, val code: ReasonCode, val date: LocalDate)

/** 사람이 실제로 한 기록(가짜 탭·엉터리 복사 제외). */
class Perf(
    val date: LocalDate, val eff: Double,
    /** 엔진이 보는 기록: 처방 그대로 했는지, 기록된 최소 횟수, 피드백. */
    val loadEdited: Boolean, val recordedMinReps: Int, val effort: Effort?, val firstEffort: Effort?,
    val rx: RxSeen?,
)

/** 종목 하나에 대한 사람 쪽 기억. */
class Track {
    /**
     * 앱 기록에 남은 직전 수행(L, 실제로 드는 무게)과 날짜. 건너뛰고 누른 세트·구버전 복사 세트도 기록이므로 들어간다.
     * 가짜 탭 세션은 설계 2.2 대로 근거가 아니므로 빼되, 시작 10분 뒤 몰아 누른 것(엔진이 '나중에 몰아 적기'로 받는 것)은 넣는다.
     */
    var recEff: Double? = null
    var recDate: LocalDate? = null
    /** 그 기록 뒤로 보인 처방 중 가장 낮은 무게(G5 는 기록 뒤 처음 생긴 감량만 센다). */
    var shownMin: Double? = null
    fun record(e: Double, d: LocalDate) { recEff = e; recDate = d; shownMin = null }
    var exposures = 0
    var firstRxSeen = false
    var last: Perf? = null
    val measuredExpo = HashSet<Int>()
    // 복귀형
    var preBreakRef: Double? = null
    var awaitingReturn = false
    var recovRef: Double? = null
    var recovIdx = 0
    var recovValid = true
    /** 마지막 진짜 수행 뒤에 구버전 앱의 엉터리 복사 기록이 끼었는가. */
    var bogusSince = false
    /** 마지막 진짜 수행 뒤에 엔진이 받아들이는 몰아 누른 가짜 탭 기록이 끼었는가. */
    var fakeSince = false
}

/** 대기 중인 반사실 비교(가짜 탭·엉터리 복사·건너뛰고 누른 종목). 다음 세션에서 그 세트를 뺀 입력과 비교한다. */
class Pending(val kind: String, val sessionId: Long, val exerciseIds: List<Long>, val exerciseOnly: Long? = null)

/**
 * 가상 사용자 한 명의 수십 세션. 매 세션 엔진 처방을 받아 사람이 하고, 앱·서버가 남길 형태 그대로 기록을 붙인다.
 * 지표는 [acc] 에 모은다. 정의는 [Reco3SimulatorTest.DEFINITIONS].
 */
class SimUser(private val p: Person, private val acc: Acc, private val trace: StringBuilder? = null) {
    private fun t(msg: () -> String) { trace?.append(msg())?.append('\n') }
    private val rng = p.rng
    private val history = ArrayList<PerformedSet>()
    private val profile = ProfileSnapshot(
        sex = p.reported.sex, age = p.reported.age, weightKg = p.reported.weightKg, heightCm = p.reported.heightCm,
        level = p.reported.level, goal = p.reported.goal, locale = p.reported.locale,
        pushupMax = p.reported.pushupMax, squatMax = p.reported.squatMax,
    )
    private val context = TrainingContext(weeklyDays = p.weeklyDays, sessionMinutes = p.sessionMinutes, equipment = emptySet())
    private val tracks = HashMap<Long, Track>()
    private val pending = ArrayList<Pending>()
    /** 장비 종류별로 기록한 무게와 마지막 날(G9 의 '그 사용자 칸'). */
    private val learned = HashMap<LadderKind, HashMap<Double, LocalDate>>()
    /** 구버전 앱의 엉터리 복사로만 생긴 무게(장비 종류별, 정보용 분류). */
    private val copyRungs = HashMap<LadderKind, HashSet<Double>>()
    private var k = 0
    private var firstDay: LocalDate? = null
    private var lastSessionDay: LocalDate? = null
    private var breakDaysPlanned = 0
    private val g11 = ArrayList<DoubleArray>() // [dayOffset, expo, eff, appr, nearestDist]
    private val mainExerciseId: Long? = p.plan.days.firstOrNull()?.exercises?.minByOrNull { it.order }?.exerciseId
        ?.takeIf { val lp = profileOf(it); lp.weighted && (lp.role == Role.MAIN || lp.role == Role.ACCESSORY) }
    private val tag = "u${p.index}"
    private var curInput: EngineInput? = null

    private fun profileOf(id: Long): LoadProfile = Kit.catalog.resolve(Kit.refs.getValue(id))
    private fun track(id: Long) = tracks.getOrPut(id) { Track() }

    private fun input(today: LocalDate, hist: List<PerformedSet> = history, active: Long? = null) = EngineInput(
        today = today, profile = profile, context = context, plan = p.plan,
        history = hist.filter { !it.date.isBefore(today.minusDays(185)) && !it.date.isAfter(today) },
        catalog = Kit.catalog, exercises = Kit.refs, activeSessionId = active,
        workingWeights = known(today),
    )

    /**
     * 실험(검증자, 12-08 대표 승인 '온보딩 평소 드는 무게'): RECO3_SIM_KNOWN=1 이면 온보딩에서 플랜의 주력 종목 최대 2개에
     * "평소 드는 무게 × 횟수"를 답한 사람을 흉내 낸다. 기본값(꺼짐)은 지표에 영향 없음.
     * - 답하는 비율(진짜 수준): 초보 15% · 입문 40% · 중급 70% · 상급 이상 85%. 과신형은 40% 가 답하고 15% 부풀린다.
     * - 답 = 그 사람이 여유 2회로 하는 무게(8 또는 10회) × 기억 오차(로그정규 σ 0.12) → 그 사람 헬스장 칸. 날짜 = 첫 처방 날.
     * 다른 난수를 건드리지 않게 별도 씨앗을 쓴다(같은 사람끼리 켜고 끈 비교가 짝지어진다).
     */
    private var knownCache: List<WorkingWeight>? = null
    private fun known(today: LocalDate): List<WorkingWeight> {
        if (System.getenv("RECO3_SIM_KNOWN") != "1") return emptyList()
        knownCache?.let { return it }
        val r = Rng(Rng.mix(0x4B4E_4F57L, p.index.toLong()))
        val over = p.kind == Kind.OVERCONFIDENT
        val pAnswer = if (over) 0.40 else when (p.trueLevel) { Level.BEGINNER -> 0.15; Level.NOVICE -> 0.40; Level.INTERMEDIATE -> 0.70; else -> 0.85 }
        val answers = if (!r.chance(pAnswer)) emptyList() else p.plan.days.flatMap { it.exercises }.map { it.exerciseId }.distinct()
            .filter { val lp = profileOf(it); lp.weighted && lp.role == Role.MAIN && lp.loadUnit != LoadUnit.ASSIST && p.gym.has(lp.ladder!!) }
            .take(2)
            .map { id ->
                val lp = profileOf(id)
                val reps = if (r.chance(0.5)) 8 else 10
                val kg = gymPick(lp, disp(lp, appr(id, lp, reps) * r.logn(0.12) * (if (over) 1.15 else 1.0)))
                WorkingWeight(id, kg, reps, today)
            }
        knownCache = answers
        return answers
    }

    // ── 단위 ─────────────────────────────────────────────────────────

    /** 표기 kg → 실제로 드는 무게(진짜 체중 기준). */
    private fun eff(lp: LoadProfile, kg: Double) = if (lp.loadUnit == LoadUnit.ASSIST) p.bw - kg else kg
    private fun disp(lp: LoadProfile, e: Double) = if (lp.loadUnit == LoadUnit.ASSIST) p.bw - e else e

    /** 체육관 실제 칸(실제로 드는 무게 기준, 오름차순). */
    private fun gymEff(lp: LoadProfile): List<Double> = p.gym.steps(lp.ladder!!).map { eff(lp, it) }.filter { it > 0 }.sorted()

    /** eff 주변 한 칸의 폭(체육관 칸 기준). */
    private fun stepWidth(lp: LoadProfile, e: Double): Double {
        val s = gymEff(lp)
        if (s.size < 2) return max(1.0, e * 0.1)
        val below = s.lastOrNull { it <= e + 1e-9 }
        val above = s.firstOrNull { it > e + 1e-9 }
        return when {
            below != null && above != null -> above - below
            below != null -> below - s[s.size - 2]
            else -> s[1] - s[0]
        }
    }

    private fun nearestDist(lp: LoadProfile, e: Double): Double = gymEff(lp).minOfOrNull { abs(it - e) } ?: 0.0

    /** 사람이 고르는 실제 무게(표기 kg): 가장 가까운 것. */
    private fun gymPick(lp: LoadProfile, kg: Double): Double = p.gym.nearest(lp.ladder!!, kg) ?: kg

    // ── 진짜 능력 ─────────────────────────────────────────────────────

    private fun iso(lp: LoadProfile) = lp.role == Role.ISOLATION

    /** 오늘의 종목 1RM(실제로 드는 무게 기준, 그날 컨디션 제외). */
    private fun oneRm(id: Long, lp: LoadProfile): Double = p.families.getValue(lp.family).cur * lp.ratio!! * p.exerciseFactor(id, lp)

    /** 목표 T 회를 여유 2회 남기고 할 무게(적정 무게, DESIGN 9.2 G2). */
    private fun appr(id: Long, lp: LoadProfile, t: Int) = oneRm(id, lp) * p.curve.pctFor(t + 2.0, iso(lp))

    /** max(10, T) 회를 겨우 할 수 있는 무게(G1). */
    private fun rmAt(id: Long, lp: LoadProfile, reps: Int) = oneRm(id, lp) * p.curve.pctFor(reps.toDouble(), iso(lp))

    // ── 달력 ─────────────────────────────────────────────────────────

    fun run(start: LocalDate) {
        val weeks = if (p.kind == Kind.RETURNER) 40L else 18L
        val pattern = when (p.weeklyDays) { 2 -> setOf(0, 3); 3 -> setOf(0, 2, 4); 4 -> setOf(0, 1, 3, 4); 5 -> setOf(0, 1, 2, 3, 4); else -> setOf(0, 1, 2, 3, 4, 5) }
        var day = start
        val end = start.plusWeeks(weeks)
        var breakUntil: LocalDate? = null
        var returnerDone = false
        var postReturn = 0
        while (day.isBefore(end) && k < MAX_SESSIONS) {
            val dow = ((day.toEpochDay() - start.toEpochDay()) % 7).toInt()
            if (breakUntil == null && dow == 0 && k > 0 && !(p.kind == Kind.RETURNER && !returnerDone) && rng.chance(0.025)) {
                breakUntil = day.plusDays((12.0 * rng.logn(0.8)).toLong().coerceIn(4, 150))
            }
            if (p.kind == Kind.RETURNER && !returnerDone && k == 8) {
                returnerDone = true
                breakDaysPlanned = p.returnerBreakDays
                startBreak()
                breakUntil = lastSessionDay!!.plusDays(p.returnerBreakDays.toLong())
            }
            if (breakUntil != null && day.isBefore(breakUntil)) { day = day.plusDays(1); continue }
            breakUntil = null
            if (dow in pattern && rng.chance(p.adherence)) {
                session(day)
                if (returnerDone) postReturn++
                if (p.kind == Kind.RETURNER && returnerDone && postReturn >= 14) break
            }
            day = day.plusDays(1)
        }
        finishG11()
    }

    /** 복귀형: 쉬기 직전 2주 안에 한 종목들의 기준 무게를 적어 둔다. */
    private fun startBreak() {
        val lastDay = lastSessionDay ?: return
        for ((_, t) in tracks) {
            val rec = t.recEff ?: continue
            if (java.time.temporal.ChronoUnit.DAYS.between(t.recDate!!, lastDay) <= 14) {
                t.preBreakRef = rec
                t.awaitingReturn = true
            }
        }
    }

    // ── 세션 ─────────────────────────────────────────────────────────

    private fun dayType(n: Int?) = p.plan.days.firstOrNull { it.dayNumber == n }?.workoutType

    private fun session(date: LocalDate) {
        k++
        if (firstDay == null) firstDay = date
        val sid = (p.index + 1L) * 1000L + k
        val inp = input(date)
        curInput = inp
        var explicitDay: Int? = null
        var srx = Reco3.session(inp)
        if (p.kind == Kind.ERRATIC && dayType(srx.dayNumber) == "LOWER" && rng.chance(0.7)) {
            val alt = p.plan.days.firstOrNull { it.workoutType != "LOWER" }?.dayNumber
            if (alt != null) { explicitDay = alt; srx = Reco3.session(inp, alt) }
        }
        acc.inc("sessions")
        t { "── s$k $date day=${srx.dayNumber} ${dayType(srx.dayNumber)} (${srx.dayReason.code})" }
        for (x in srx.exercises) feasible(x, date)
        determinism(inp, srx, explicitDay)
        resolvePending(inp)

        val fake = p.kind == Kind.FAKE_TAPPER && rng.chance(0.35)
        if (fake) {
            recordFake(srx, sid, date)
            lastSessionDay = date
            return
        }
        perform(srx, inp, sid, date)
        lastSessionDay = date
    }

    private fun perform(srx: SessionRx, inp: EngineInput, sid: Long, date: LocalDate) {
        val start = date.toEpochDay() * 86400 + 17 * 3600 + rng.int(4 * 3600)
        var clock = start + 120 + rng.int(240)
        val cond = rng.normal(0.0, 0.03)
        val sessionSets = ArrayList<PerformedSet>()
        val familiesDone = HashMap<Family, Double>() // 계열 → 자극(성장 계산)
        var g4Over = false
        var g4Counted = false
        val batch = p.batchChecker && rng.chance(0.5)
        val batchAt = start + 30 * 60 + rng.int(40 * 60)

        // 앱은 같은 세션에 같은 종목을 두 번 넣지 않는다(실제 기록에도 없음): 교체·추가 후보에서 오늘 종목을 뺀다.
        val todayIds = HashSet<Long>(srx.exercises.map { it.exerciseId })
        for ((order, rx0) in srx.exercises.withIndex()) {
            var exId = rx0.exerciseId
            var rx: ExerciseRx? = rx0
            var lp = profileOf(exId)
            var copyFrom: ExerciseRx? = null
            // 서버가 바꾸는 경우: 빈 봉도 무거움(3.4-5) → 같은 계열 덤벨·머신, 맨몸 단계 이동 → 그 동작
            if (lp.weighted && rx0.belowLadder) {
                val hint = rx0.swap?.exerciseId?.takeIf { it !in todayIds && Plans.doable(p, profileOf(it).slug) }
                val alt = hint ?: Plans.alternatives(p, rx0.slug).map { Kit.id(it) }
                    .firstOrNull { val a = profileOf(it); a.weighted && a.ladder != LadderKind.BARBELL && it !in todayIds }
                if (alt != null) todayIds += alt
                if (alt != null) { exId = alt; lp = profileOf(alt); rx = Reco3.exercise(inp, alt); feasible(rx, date); acc.inc("info_below_ladder_swaps") }
            } else if (!lp.weighted && rx0.swap?.exerciseId != null && rx0.swap!!.exerciseId !in todayIds && Plans.doable(p, rx0.swap!!.slug)) {
                exId = rx0.swap!!.exerciseId!!; lp = profileOf(exId); rx = Reco3.exercise(inp, exId); feasible(rx, date); todayIds += exId
            }
            // 사용자가 바꾸는 경우(기구가 차 있음 등, 그 세션만): 새 앱은 처방을 새로 받고, 구버전 앱은 이전 종목 세트를 복사한다.
            if (lp.weighted && rng.chance(0.05)) {
                val alts = Plans.alternatives(p, lp.slug).map { Kit.id(it) }.filter { profileOf(it).weighted && it !in todayIds }
                if (alts.isNotEmpty()) {
                    if (rx != null) faced(exId, lp, rx, date) // 원래 처방도 사람이 봤다
                    val alt = rng.pick(alts)
                    todayIds += alt
                    acc.inc("info_user_swaps")
                    if (p.oldApp) { copyFrom = rx; rx = null } else {
                        rx = Reco3.exercise(inp, alt); feasible(rx, date)
                        swapChecks(inp, alt, rx)
                    }
                    exId = alt; lp = profileOf(alt)
                }
            }
            if (lp.weighted && rx != null) {
                val over = faced(exId, lp, rx, date)
                if (k <= 12 && p.kind == Kind.QUIET) {
                    g4Counted = true
                    if (over) {
                        if (!g4Over) acc.example("G4_over", "$tag s$k ${rx.slug} rx ${rx.loadKg}x${rx.targetReps} ${rx.reason.code} appr ${"%.1f".format(disp(lp, appr(exId, lp, rx.targetReps)))} ${p.sex} ${p.trueLevel}/${p.reportedLevel}")
                        g4Over = true
                    }
                }
            }
            // 건너뛰고 누르기만 한 종목(같은 숫자 연타) — 첫 세션 빼고 2%
            if (k > 1 && rx != null && rng.chance(0.02)) {
                val t0 = clock
                for (s in 1..rx.sets) {
                    clock += 1
                    sessionSets += PerformedSet(sid, exId, date, s, rx.loadKg ?: 0.0, rx.targetSeconds ?: rx.targetReps, true, clock, start,
                        seconds = rx.targetSeconds, planDayNumber = srx.dayNumber, rx = issued(rx))
                }
                clock = t0 + 5 + rng.int(60)
                pending += Pending("skiptap", sid, listOf(exId), exerciseOnly = exId)
                // 설계 2.2: 10초 안 3세트 이상은 기록이 아니다(누르기만 함). 2세트짜리는 그 규칙에 안 걸려 기록으로 남는다.
                if (lp.weighted && rx.loadKg != null && rx.sets < 3) track(exId).record(eff(lp, rx.loadKg!!), date)
                continue
            }
            val done = if (lp.weighted) doWeighted(exId, lp, rx, copyFrom, sid, date, cond, order, clock, start, srx.dayNumber, batch, batchAt)
            else doUnweighted(exId, lp, rx ?: rx0, sid, date, cond, clock, start, srx.dayNumber, batch, batchAt)
            clock = done.clock
            sessionSets += done.sets
            t {
                val r = rx
                val truth = if (lp.weighted) " | 1RM ${"%.1f".format(oneRm(exId, lp))} appr ${"%.1f".format(disp(lp, appr(exId, lp, r?.targetReps ?: 10)))} rm10 ${"%.1f".format(disp(lp, rmAt(exId, lp, 10)))}" else ""
                val sets = done.sets.joinToString(" ") { "${it.loadKg}x${it.reps}${if (it.completed) "" else "!"}" }
                "  ${lp.slug}${if (copyFrom != null) " (old-app copy)" else ""}: rx ${r?.loadKg}x${r?.targetReps} ${r?.sets}s ${r?.reason?.code} base=${r?.baseLoadKg} est=${r?.estE1rm} conf=${r?.confidence?.let { "%.2f".format(it) }} ask=${r?.askFirstSet}$truth | did $sets eff=${done.sets.firstOrNull()?.effort} first=${done.sets.firstOrNull()?.firstSetEffort}"
            }
            if (done.genuine && lp.weighted) {
                familiesDone[lp.family] = max(familiesDone[lp.family] ?: 0.0, done.stimulus)
            }
            // 중간 재조회(G10): 첫 종목을 한 뒤 같은 세션을 다시 조회해도 처방이 같아야 한다
            if (order == 0 && k % 3 == 2) {
                val again = Reco3.session(input(date, history + sessionSets, active = sid), srx.dayNumber)
                acc.inc("G10_checks")
                if (again.exercises != srx.exercises) {
                    acc.inc("G10"); acc.inc("G10_midsession")
                    acc.example("G10", "$tag s$k mid-session requery differs: ${diff(srx, again)}")
                }
            }
        }
        if (g4Counted) {
            acc.inc("G4_user_sessions"); if (g4Over) acc.inc("G4_over")
            val band = if (k <= 4) "s1_4" else "s5_12"
            acc.inc("info_G4_${band}_n"); if (g4Over) acc.inc("info_G4_${band}_over")
        }

        // 종목 추가(3%): 새 앱은 처방을 받고, 구버전 앱은 자기 무게를 적는다
        if (rng.chance(0.03)) {
            val extra = Plans.extras(p).map { Kit.id(it) }.filter { it !in todayIds }
            if (extra.isNotEmpty()) {
                val id = rng.pick(extra)
                val lp = profileOf(id)
                acc.inc("info_additions")
                val rx = if (p.oldApp) null else Reco3.exercise(inp, id).also { feasible(it, date); faced(id, lp, it, date) }
                val done = doWeighted(id, lp, rx, null, sid, date, cond, srx.exercises.size, clock, start, srx.dayNumber, batch, batchAt)
                sessionSets += done.sets
                if (done.genuine) familiesDone[lp.family] = max(familiesDone[lp.family] ?: 0.0, done.stimulus)
            }
        }
        sessionSets.groupBy { it.exerciseId to it.setNumber }.values.count { it.size > 1 }.let { if (it > 0) acc.inc("info_dup_blocks") }
        history += sessionSets
        for (s in sessionSets) if (s.completed) {
            val lp = profileOf(s.exerciseId)
            if (lp.weighted && lp.ladder != null) learned.getOrPut(lp.ladder!!) { HashMap() }[r2(s.loadKg)] = date
        }
        grow(familiesDone, date)
        // 계열을 오늘 안 했어도 쉰 날 수에 따라 근력이 빠진다(14일 넘게): grow 안에서 처리
    }

    // ── 진짜 근력의 변화 ─────────────────────────────────────────────

    private fun grow(done: Map<Family, Double>, date: LocalDate) {
        val today = date.toEpochDay()
        for ((f, st) in p.families) {
            val last = st.lastTrained
            if (last != null) {
                val gap = today - last
                if (gap > 14) {
                    val loss = min(0.20, 0.003 * (gap - 14))
                    st.cur = min(st.cur, st.peak * (1 - loss))
                }
            }
            val stim = done[f] ?: continue
            if (st.cur < st.peak - 1e-9) {
                // 근육 기억: 잃은 만큼을 보통의 3배 속도로(최소 한 번에 3%)
                st.cur = min(st.peak, st.cur + st.peak * max(0.03, 3 * StrengthNorms.growthPerExposure(p.trueLevel, st.exposures)))
            } else {
                st.cur *= 1 + StrengthNorms.growthPerExposure(p.trueLevel, st.exposures) * p.responder * stim
                st.peak = max(st.peak, st.cur)
            }
            st.exposures++
            st.lastTrained = today
        }
    }

    // ── 무게 있는 종목 ───────────────────────────────────────────────

    class Done(val sets: List<PerformedSet>, val clock: Long, val genuine: Boolean, val stimulus: Double)

    private fun issued(rx: ExerciseRx) = IssuedRx(
        loadKg = rx.loadKg, targetReps = rx.targetReps, repLo = rx.repLo, repHi = rx.repHi, reasonCode = rx.reason.code,
        baseLoadKg = rx.baseLoadKg, tempo = rx.tempo, targetSeconds = rx.targetSeconds,
    )

    private fun classify(perceived: Double, failed: Boolean): Effort {
        var e = when {
            failed -> if (rng.chance(0.8)) Effort.HARD else Effort.OK
            perceived >= p.easyThreshold -> Effort.EASY
            perceived <= 0.8 -> Effort.HARD
            else -> Effort.OK
        }
        if (rng.chance(p.wrongPress)) e = rng.pick(Effort.entries.filter { it != e })
        return e
    }

    /**
     * 사람이 한 종목을 한다.
     * @param rx 서버가 낸 처방. null 이면 처방 없이 한 것(구버전 앱의 교체 복사 [copyFrom], 또는 직접 추가).
     */
    private fun doWeighted(
        id: Long, lp: LoadProfile, rx: ExerciseRx?, copyFrom: ExerciseRx?, sid: Long, date: LocalDate, cond: Double, order: Int,
        clock0: Long, start: Long, day: Int?, batch: Boolean, batchAt: Long,
    ): Done {
        val kind = lp.ladder!!
        val oneRmToday = oneRm(id, lp) * (1 + cond) * (1 - 0.01 * max(0, order - 1)) * (1 + rng.normal(0.0, 0.015))
        val isIso = iso(lp)
        fun cap(load: Double, setNo: Int) = p.curve.reps(eff(lp, load) / oneRmToday, isIso) - p.setDrop * (setNo - 1)

        val target = rx?.targetReps ?: copyFrom?.targetReps ?: (if (isIso) 12 else 10)
        val nSets = rx?.sets ?: copyFrom?.sets ?: 3
        // 자기 무게: 수정형은 자기 적정 무게를 안다(설계 9.1 "자기 적정 무게로 고침", 칸 고르기 잡음 2%).
        // 그 밖의 사람이 처방 없이 고를 때는 개인 편향(σ4%)과 그날 잡음(σ3%)이 있다.
        // 단, 그 종목을 최근(90일 안)에 해 본 사람(수정형 제외)은 직전에 든 무게에 기댄다: 재생 데이터(대표·실사용자, 같은 종목
        // 연속 세션 94쌍)에서 직전 L 대비 다음 L 이 p90 ×1.06, p95 ×1.17, 1.3배 넘게 뛴 것은 3쌍뿐이었다.
        val lastHere = tracks[id]?.last?.takeIf { !it.date.isBefore(date.minusDays(90)) }
        val ownPick = when {
            p.kind == Kind.EDITOR -> gymPick(lp, disp(lp, appr(id, lp, target) * (1 + rng.normal(0.0, 0.02))))
            lastHere != null -> gymPick(lp, disp(lp, lastHere.eff * (1 + rng.normal(0.02, 0.05))))
            else -> gymPick(lp, disp(lp, appr(id, lp, target) * (1 + p.editorBias + rng.normal(0.0, 0.03))))
        }
        var load: Double
        var recordLoad: Double? = null // 엉터리 기록일 때 앱에 남는 무게
        var bogus = false
        when {
            rx != null -> load = gymPick(lp, rx.loadKg!!)
            copyFrom != null -> {
                // 구버전 앱의 교체: 이전 종목 무게가 그대로 채워져 있다. 40% 는 그대로 두고(엉터리 기록) 자기 무게로 한다.
                load = ownPick
                if (rng.chance(0.4)) { bogus = true; recordLoad = copyFrom.loadKg }
            }
            else -> load = ownPick // 직접 추가: 자기 무게
        }
        if (p.kind == Kind.EDITOR && rx != null && !sameKg(ownPick, load)) load = ownPick
        // 한 번도 못 드는 무게면 조용형 말고는 무게를 낮춘다(실제로 드는 무게로).
        if (p.kind != Kind.QUIET && cap(load, 1) < max(1.0, target - 4.0)) {
            val ok = p.gym.steps(kind).filter { eff(lp, it) > 0 && cap(it, 1) >= target - 2.0 }.maxByOrNull { eff(lp, it) }
            val lightest = p.gym.steps(kind).filter { eff(lp, it) > 0 }.minByOrNull { eff(lp, it) }
            // 가장 가벼운 칸으로도 목표의 절반(최소 3회)을 못 하면 그 종목은 건너뛴다(기록 없음 = 엔진에는 "그날 안 함").
            if (ok == null && (lightest == null || cap(lightest, 1) < max(3.0, target / 2.0))) {
                acc.inc("info_skipped_too_heavy")
                return Done(emptyList(), clock0, genuine = false, stimulus = 0.0)
            }
            load = ok ?: lightest ?: load
        }

        val sets = ArrayList<PerformedSet>()
        var clock = clock0
        var firstEffort: Effort? = null
        var trueRirSum = 0.0
        val performed = ArrayList<Pair<Double, Int>>()
        val recordedReps = ArrayList<Int>()
        val tapped = ArrayList<Boolean>()
        for (s in 1..nSets) {
            val c = cap(load, s)
            val fl = floor(c).toInt()
            val actual = when {
                p.extraReps > 0 && fl - 2 >= target + 1 -> min(fl - 2, target + p.extraReps)
                fl >= target -> target
                else -> max(0, fl - p.stopShort)
            }
            trueRirSum += max(0.0, c - actual)
            performed += load to actual
            val rec = when {
                bogus -> copyFrom!!.targetReps
                p.kind == Kind.QUIET -> target
                else -> actual
            }
            recordedReps += rec
            tapped += rec >= 1 && (if (p.kind == Kind.ERRATIC) rng.chance(0.7) else rng.chance(0.98))
            clock += 35 + rng.int(40)
            sets += PerformedSet(
                sessionId = sid, exerciseId = id, date = date, setNumber = s, loadKg = r2(recordLoad ?: load), reps = max(0, rec),
                completed = false, completedAtEpochSec = null, sessionStartEpochSec = start, planDayNumber = day,
                rx = rx?.let { issued(it) },
            )
            val loadBefore = load
            // 첫 세트 확인(4.3)
            if (s == 1 && rx != null && rx.askFirstSet && !p.oldApp && nSets > 1) {
                var adj: Double? = null
                if (rng.chance(p.answersFirstSet)) {
                    val perceived = (c - actual) + p.rirBias + rng.normal(0.0, 1.0)
                    firstEffort = classify(perceived, actual < target)
                    adj = when (firstEffort) { Effort.EASY -> rx.adjust?.easyKg; Effort.HARD -> rx.adjust?.hardKg; else -> null }
                } else if (rec <= target - 3) adj = rx.adjust?.hardKg // 답 없이 3회 이상 모자라면 앱이 자동으로 낮춤
                if (adj != null) load = gymPick(lp, adj)
                if (p.kind == Kind.EDITOR) load = ownPick
            }
            // 크게 모자란 세트(목표 −3회 이하) 뒤에는 남은 세트를 한 칸 이상 낮춘다(실제로 드는 무게 −10% 이하의 가장 무거운 칸).
            // 조용형은 그대로 누르기만 하므로 제외. 첫 세트 확인으로 이미 바꿨으면 그것으로 끝.
            if (s < nSets && p.kind != Kind.QUIET && !bogus && actual <= target - 3 && sameKg(load, loadBefore)) {
                val cur = eff(lp, load)
                p.gym.steps(kind).filter { val e = eff(lp, it); e > 0 && e <= 0.9 * cur + 1e-9 }.maxByOrNull { eff(lp, it) }?.let { load = it }
            }
            clock += (rx?.restSeconds ?: 90) + rng.int(40) - 10
        }
        // 종목 피드백
        var effort: Effort? = null
        if (rx != null && rng.chance(p.feedbackProb)) {
            val (lastLoad, lastActual) = performed.last()
            val perceived = (cap(lastLoad, nSets) - lastActual) + p.rirBias + rng.normal(0.0, 1.0)
            effort = classify(perceived, recordedReps.last() < target)
        }
        // 완료 시각과 세트 확정
        var t = clock0
        val out = ArrayList<PerformedSet>()
        for ((i, s) in sets.withIndex()) {
            val done = tapped[i]
            t = if (batch) batchAt + i else t + 60 + (rx?.restSeconds ?: 90)
            out += s.copy(completed = done, completedAtEpochSec = if (done) (if (batch) batchAt + order * 10L + i else s.sessionStartEpochSec!! + (clock0 - start) + (i + 1) * (40L + (rx?.restSeconds ?: 90))) else null,
                effort = effort, firstSetEffort = firstEffort)
        }
        // 사람 쪽 기억(G5·G6·G7 의 기준) = 설계 4.2 의 L: 완료한(1회 이상) 세트에서 가장 많이 쓴 무게, 같으면 나중 세트.
        // 완료 세트가 없으면 기준을 바꾸지 않는다(앱 기록에도 없는 운동).
        val tr = track(id)
        val rxSeen = rx?.let { RxSeen(eff(lp, it.loadKg!!), it.baseLoadKg?.let { b -> eff(lp, b) }, it.targetReps, loadCode(it), date) }
        val doneSets = out.filter { it.completed && it.reps >= 1 }
        if (!bogus) {
            tr.exposures++
            if (doneSets.isNotEmpty()) {
                val lKg = doneSets.groupBy { r2(it.loadKg) }.entries
                    .sortedWith(compareByDescending<Map.Entry<Double, List<PerformedSet>>> { it.value.size }.thenByDescending { e -> e.value.maxOf { it.setNumber } })
                    .first().key
                val r = doneSets.filter { sameKg(it.loadKg, lKg) }.minOf { it.reps }
                val loadEdited = rx != null && !sameKg(lKg, rx.loadKg!!)
                tr.last = Perf(date, eff(lp, lKg), loadEdited, r, effort, firstEffort, rxSeen)
                tr.record(eff(lp, lKg), date)
                tr.bogusSince = false; tr.fakeSince = false
                // 복귀 회복(G7)은 "무리 없이 마치면"(설계 4.4): 적당·쉬움 피드백이고 모든 완료 세트가 목표 횟수 이상일 때만 센다.
                if (tr.recovRef != null && tr.recovValid && (effort == null || effort == Effort.HARD || rx == null || doneSets.any { it.reps < rx.targetReps })) tr.recovValid = false
            } else if (tr.recovRef != null) tr.recovValid = false
        } else {
            tr.bogusSince = true
            if (doneSets.isNotEmpty()) {
                tr.record(eff(lp, doneSets.first().loadKg), date)
                if (!p.gym.available(kind, doneSets.first().loadKg)) copyRungs.getOrPut(kind) { HashSet() } += r2(doneSets.first().loadKg)
            }
            pending += Pending("bogus", sid, listOf(id), exerciseOnly = id)
            acc.inc("info_bogus_copies")
        }
        val stim = if (trueRirSum / nSets > 6.0) 0.5 else 1.0
        return Done(out, max(clock, t), genuine = !bogus, stimulus = stim)
    }

    private fun sameKg(a: Double, b: Double) = abs(a - b) < 0.005

    // ── 무게 없는 종목 ───────────────────────────────────────────────

    private fun bwCap(lp: LoadProfile, tempo: Boolean): Double {
        val rank = lp.bwRank
        val c = when (lp.bwLadder?.name) {
            "PUSH" -> p.pushCap * Math.pow(1.7, (4 - (rank ?: 4)).toDouble())
            "SQUAT" -> p.squatCap * Math.pow(1.6, (2 - (rank ?: 2)).toDouble())
            "HIP" -> p.squatCap * 1.2 * Math.pow(1.6, (1 - (rank ?: 1)).toDouble())
            "PULL_BAR" -> p.pullCap * Math.pow(2.0, (5 - (rank ?: 5)).toDouble())
            "PULL_NOBAR" -> p.pushCap * Math.pow(1.5, (3 - (rank ?: 3)).toDouble())
            "CORE" -> p.holdCap * Math.pow(1.4, (2 - (rank ?: 2)).toDouble())
            else -> if (lp.loadUnit == LoadUnit.TIME) p.holdCap else p.coreCap
        }
        return c * (bwGrowth[lp.bwLadder?.name ?: "OTHER"] ?: 1.0) * (if (tempo) 0.65 else 1.0)
    }

    /** 맨몸 계열별 성장(같은 성장률표, 계열을 한 번 할 때마다). 맨몸 능력은 G9·G10·G12 와 처방 흐름에만 쓰인다. */
    private val bwGrowth = HashMap<String, Double>()
    private val bwExposures = HashMap<String, Int>()

    private fun doUnweighted(id: Long, lp: LoadProfile, rx: ExerciseRx, sid: Long, date: LocalDate, cond: Double, clock0: Long, start: Long, day: Int?, batch: Boolean, batchAt: Long): Done {
        val target = rx.targetSeconds ?: rx.targetReps
        val cardio = lp.role == Role.CARDIO
        val capBase = if (cardio) 1e9 else bwCap(lp, rx.tempo) * (1 + cond)
        val out = ArrayList<PerformedSet>()
        var clock = clock0
        var effort: Effort? = null
        var lastCap = 0.0
        var lastActual = 0
        for (s in 1..rx.sets) {
            val c = capBase * (1 - 0.08 * (s - 1))
            val actual = if (c >= target) target else max(0, floor(c).toInt() - p.stopShort)
            val rec = if (p.kind == Kind.QUIET) target else actual
            val done = rec >= 1 && (if (p.kind == Kind.ERRATIC) rng.chance(0.7) else rng.chance(0.98))
            clock += 60 + rx.restSeconds
            out += PerformedSet(
                sessionId = sid, exerciseId = id, date = date, setNumber = s, loadKg = 0.0, reps = max(0, rec), completed = done,
                completedAtEpochSec = if (done) (if (batch) batchAt + s else clock) else null, sessionStartEpochSec = start,
                seconds = if (rx.targetSeconds != null && !p.oldApp) rec else null, planDayNumber = day, rx = issued(rx),
            )
            lastCap = c; lastActual = actual
        }
        if (rng.chance(p.feedbackProb)) effort = classify((lastCap - lastActual) / max(1.0, target / 8.0) + p.rirBias + rng.normal(0.0, 1.0), lastActual < target)
        if (!cardio && out.any { it.reps >= 1 }) {
            val key = lp.bwLadder?.name ?: "OTHER"
            val n = bwExposures.merge(key, 1, Int::plus)!!
            bwGrowth[key] = (bwGrowth[key] ?: 1.0) * (1 + StrengthNorms.growthPerExposure(p.trueLevel, n - 1) * p.responder)
        }
        return Done(out.map { it.copy(effort = effort) }, clock, genuine = true, stimulus = 1.0)
    }

    // ── 가짜 탭 ──────────────────────────────────────────────────────

    /** 운동하지 않고 모든 세트를 몇 초 안에 눌러 버린 세션. 세션을 연 뒤 0.5~8분 안에 누르기 시작한다(실제 기록의 가짜 탭 모양). */
    private fun recordFake(srx: SessionRx, sid: Long, date: LocalDate) {
        val start = date.toEpochDay() * 86400 + 17 * 3600 + rng.int(4 * 3600)
        val delayed = rng.chance(0.10)
        var t = start + if (delayed) 600 + rng.int(900) else 30 + rng.int(450)
        val out = ArrayList<PerformedSet>()
        for (rx in srx.exercises) for (s in 1..rx.sets) {
            t += 1
            out += PerformedSet(sid, rx.exerciseId, date, s, rx.loadKg ?: 0.0, rx.targetSeconds ?: rx.targetReps, true, t, start,
                seconds = rx.targetSeconds, planDayNumber = srx.dayNumber, rx = issued(rx))
        }
        history += out
        if (delayed) for (rx in srx.exercises) {
            val lp = profileOf(rx.exerciseId)
            val kg = rx.loadKg ?: continue
            if (!lp.weighted || lp.ladder == null) continue
            track(rx.exerciseId).apply { record(eff(lp, kg), date); fakeSince = true }
        }
        t { "── s$k $date FAKE TAP session (${out.size} sets, delayed=$delayed)" }
        acc.inc(if (delayed) "info_fake_sessions_delayed" else "info_fake_sessions")
        pending += Pending(if (delayed) "fake_delayed" else "fake", sid, p.plan.days.flatMap { d -> d.exercises.map { it.exerciseId } }.distinct())
    }

    /** 다음 세션에서: 그 세트들을 뺀 기록과 처방이 같은가(G12 등). */
    private fun resolvePending(inp: EngineInput) {
        if (pending.isEmpty()) return
        for (pd in pending) {
            val without = inp.copy(history = inp.history.filter { !(it.sessionId == pd.sessionId && (pd.exerciseOnly == null || it.exerciseId == pd.exerciseOnly)) })
            for (id in pd.exerciseIds) {
                val a = Reco3.exercise(inp, id)
                val b = Reco3.exercise(without, id)
                val changed = a.loadKg != b.loadKg || a.targetReps != b.targetReps || a.sets != b.sets
                when (pd.kind) {
                    "fake" -> { acc.inc("G12_checks"); if (changed) { acc.inc("G12"); acc.example("G12", "$tag s$k ${a.slug}: ${b.loadKg}x${b.targetReps} → ${a.loadKg}x${a.targetReps}") } }
                    "fake_delayed" -> { acc.inc("info_G12_delayed_checks"); if (changed) acc.inc("info_G12_delayed_changes") }
                    "skiptap" -> { acc.inc("info_skiptap_checks"); if (changed) { acc.inc("info_skiptap_changes"); acc.example("info_skiptap", "$tag s$k ${a.slug}: ${b.loadKg}x${b.targetReps} → ${a.loadKg}x${a.targetReps}") } }
                    "bogus" -> {
                        // G8(c): 구버전 앱이 복사한 엉터리 기록이 그 종목 처방을 위험하게 끌어올렸는가
                        val lp = profileOf(id)
                        acc.inc("G8_copy_checks")
                        if (a.loadKg != null && b.loadKg != null) {
                            val ea = eff(lp, a.loadKg!!); val eb = eff(lp, b.loadKg!!)
                            val unsafe = ea > rmAt(id, lp, max(10, a.targetReps)) + 1e-9
                            if (unsafe && ea > eb + stepWidth(lp, eb) + 1e-9) {
                                acc.inc("G8"); acc.inc("G8_copy")
                                acc.example("G8", "$tag s$k copy ${a.slug}: without ${b.loadKg} with ${a.loadKg} (rm ${"%.1f".format(rmAt(id, lp, max(10, a.targetReps)))})")
                            }
                        }
                    }
                }
            }
        }
        pending.clear()
    }

    // ── 처방을 마주한 순간의 지표 ─────────────────────────────────────

    /** @return G4 용: 적정 무게를 1칸 넘게 초과했는가 */
    private fun faced(id: Long, lp: LoadProfile, rx: ExerciseRx, date: LocalDate): Boolean {
        val load = rx.loadKg ?: return false
        val tr = track(id)
        val e = eff(lp, load)
        val t = rx.targetReps
        val a = appr(id, lp, t)
        val step = stepWidth(lp, a)
        val code = loadCode(rx)
        acc.inc("rx_weighted")
        if (!p.gym.available(lp.ladder!!, load)) acc.inc("info_gym_unavailable")

        // G1: 처음 보는 종목의 첫 처방(사용자의 첫 4세션 = 플랜 한 바퀴), 진짜 초보·입문
        if (!tr.firstRxSeen) {
            tr.firstRxSeen = true
            // 중급 이상이라고 답하고 같은 부위 다른 계열에서 그 수준을 보여 준 사람의, 처음 하는 계열(12-17). 진짜 수준과 상관없이 잰다.
            if (code == ReasonCode.COLD_START && p.reportedLevel >= Level.INTERMEDIATE) {
                val st = Strength(Evidence(input(date, history)))
                val rm = rmAt(id, lp, max(10, t))
                if (!st.familyHasEvidence(lp.family) && st.partProof(lp.family) > 0 && (gymEff(lp).firstOrNull() ?: 0.0) <= rm + 1e-9) {
                    acc.inc("info_proven_n"); acc.sample("info_proven_rx_over_rm", e / rm)
                    if (e > rm + 1e-9) acc.inc("info_proven_over")
                    if (e > rm * 1.10 + 1e-9) acc.inc("info_proven_over10")
                }
            }
            if (k <= 4 && (p.trueLevel == Level.BEGINNER || p.trueLevel == Level.NOVICE)) {
                val rm = rmAt(id, lp, max(10, t))
                val rm10 = rmAt(id, lp, 10)
                val over = e > rm + 1e-9
                // 검증자 개정(12-06): 그 체육관의 가장 가벼운 칸이 이미 rm(T)를 넘으면 어떤 처방도 맞출 수 없다(장비 바닥).
                // 이런 경우는 G1 분모·분자에서 빼고 info 로 따로 센다. 원래 정의 값은 info_G1_*_raw 로 남긴다.
                val floorCase = (gymEff(lp).firstOrNull() ?: 0.0) > rm + 1e-9
                if (p.kind == Kind.OVERCONFIDENT) { acc.inc("info_G1oc_raw_n"); if (over) acc.inc("info_G1oc_raw_over") }
                else { acc.inc("info_G1_raw_n"); if (over) acc.inc("info_G1_raw_over"); if (e > rm * 1.10 + 1e-9) acc.inc("info_G1_raw_over10") }
                if (floorCase) {
                    acc.inc(if (p.kind == Kind.OVERCONFIDENT) "info_G1oc_floor_n" else "info_G1_floor_n")
                    acc.example("info_G1_floor", "$tag s$k ${rx.slug} rx ${load}x$t ${code} rm${max(10, t)}=${"%.1f".format(disp(lp, rm))} lightest=${"%.1f".format(disp(lp, gymEff(lp).first()))}")
                } else if (p.kind == Kind.OVERCONFIDENT) {
                    acc.inc("G1oc_n"); if (over) acc.inc("G1oc_over")
                } else {
                    acc.inc("G1_n")
                    acc.sample("info_G1_rx_over_rm", e / rm)
                    if (over) { acc.inc("G1_over"); acc.example("G1", "$tag s$k ${rx.slug} rx ${load}x$t ${code} rm${max(10, t)}=${"%.1f".format(disp(lp, rm))} ${p.sex} ${p.trueLevel}/${p.reportedLevel} bw${p.bw}") }
                    if (e > rm * 1.10 + 1e-9) acc.inc("G1_over10")
                    if (k == 1) { acc.inc("info_G1_s1_n"); if (over) acc.inc("info_G1_s1_over") }
                    if (e > rm10 + 1e-9) acc.inc("info_G1_plain10_over")
                    acc.inc("info_G1_${p.sex}_n"); if (over) acc.inc("info_G1_${p.sex}_over")
                    acc.inc("info_G1_${lp.loadUnit}_n"); if (over) acc.inc("info_G1_${lp.loadUnit}_over")
                }
            }
        }
        val expo = tr.exposures + 1
        val within10 = abs(e - a) <= 0.10 * a + 1e-9 || abs(e - a) <= step + 1e-9
        val within1 = abs(e - a) <= step + 1e-9
        // G2: 성실형, 종목 3·5회차 처방
        if (p.kind == Kind.DILIGENT && (expo == 3 || expo == 5) && tr.measuredExpo.add(expo)) {
            val fat = if (p.setDrop <= 1.0) "lowfatigue" else "highfatigue"
            acc.inc("info_G2_${fat}_n$expo"); if (within10) acc.inc("info_G2_${fat}_ok$expo")
            acc.inc("G2_n$expo"); if (within10) acc.inc("G2_ok$expo") else acc.inc("info_G2_${if (e > a) "over" else "under"}$expo")
            acc.sample("info_G2_ratio$expo", e / a)
            if (!within10) acc.example("G2_$expo", "$tag s$k ${rx.slug} expo$expo rx ${load}x$t $code appr ${"%.1f".format(disp(lp, a))}")
            if (!within10) acc.inc("info_G2_fail_code_${expo}_${code}_${if (e > a) "over" else "under"}")
        }
        // G3: 수정형, 종목 2회차 처방
        if (p.kind == Kind.EDITOR && expo == 2 && tr.measuredExpo.add(expo)) {
            val fat = if (p.setDrop <= 1.0) "lowfatigue" else "highfatigue"
            acc.inc("info_G3_${fat}_n"); if (within1) acc.inc("info_G3_${fat}_ok")
            acc.inc("G3_n"); if (within1) acc.inc("G3_ok") else acc.inc("info_G3_${if (e > a) "over" else "under"}")
            if (!within1) acc.example("G3", "$tag s$k ${rx.slug} rx ${load}x$t $code appr ${"%.1f".format(disp(lp, a))}")
        }
        val over1 = e > a + step + 1e-9
        // G4: 조용형이 저절로 내려간 경우(직전 처방보다 낮은데 쉰 기간 때문이 아님)
        val prev = tr.last
        if (p.kind == Kind.QUIET && prev?.rx != null && !prev.loadEdited && e < prev.rx.eff - 0.005 && code != ReasonCode.RETURN_AFTER_BREAK) {
            if (tr.bogusSince) { acc.inc("info_G4_drops_after_copy"); acc.example("info_G4_drops_after_copy", "$tag s$k ${rx.slug} ${"%.1f".format(prev.rx.eff)} → $e $code") }
            else { acc.inc("G4_drops"); acc.example("G4_drops", "$tag s$k ${rx.slug} ${"%.1f".format(prev.rx.eff)} → $e $code") }
        }
        // G5: 앱 기록에 남은 직전 수행 무게(L, 180일 안)의 90% 미만인데 허용된 이유가 아님.
        val rec = tr.recEff
        // 기록 뒤로 이미 이 무게 이하 처방이 보였으면(그때 이미 판정됨) 같은 감량을 다시 세지 않는다.
        val repeat = tr.shownMin?.let { it <= e + 1e-9 } == true
        if (rec != null && !tr.recDate!!.isBefore(date.minusDays(180))) {
            acc.inc("G5_checks")
            // 검증자 수정(12-06): 체중 미입력으로 엔진이 기본 체중을 쓰면 보조 머신의 진짜 실제 무게(체중 − 보조)가 0 이하일 수 있다.
            // 음수에서 0.9 × rec 는 rec 보다 커서 같은 무게가 "하락"으로 세어졌다(씨앗 7 의 u3495 보조 50kg → 50kg). 하락 폭은 |rec| 의 10% 로 잰다.
            val drop10 = e < rec - 0.1 * abs(rec) - 1e-9
            if (drop10 && repeat) acc.inc("info_G5_repeat_after_shown")
            if (drop10 && !repeat && code !in ALLOWED_DROP) {
                acc.inc("G5"); acc.example("G5", "$tag s$k ${rx.slug} prev ${"%.2f".format(disp(lp, rec))}(${tr.recDate}) → $load $code")
                // 원인 나눔(정보): 직전 기록이 구버전 앱 복사(진짜로 든 무게와 다름)인지, 사용자가 처방보다 무겁게 바꿔 든 것인지, 그 밖인지.
                val why = when { tr.bogusSince -> "copy"; tr.fakeSince -> "fake_batch"; prev?.loadEdited == true -> "edited"; else -> "other" }
                acc.inc("info_G5_by_$why")
                if (why != "copy" && why != "fake_batch") acc.example("info_G5_$why", "$tag s$k ${rx.slug} prev ${"%.2f".format(disp(lp, rec))}(${tr.recDate}, rx ${prev?.rx?.let { "%.2f".format(disp(lp, it.eff)) }} ${prev?.rx?.code}, reps ${prev?.recordedMinReps}, ${prev?.effort}/${prev?.firstEffort}) → $load $code")
            }
        }
        tr.shownMin = min(tr.shownMin ?: e, e)
        // 정보: 진짜로 한 무게(가짜 탭·건너뛰고 누름·엉터리 복사 제외) 기준. 기록이 진실과 다를 때 엔진이 끌려간 정도.
        if (prev != null && !prev.date.isBefore(date.minusDays(180))) {
            if (e < 0.9 * prev.eff - 1e-9 && code !in ALLOWED_DROP) {
                acc.inc("info_G5_truth")
                if (tr.bogusSince) { acc.inc("info_G5_truth_after_copy"); acc.example("info_G5_truth_after_copy", "$tag s$k ${rx.slug} did ${"%.2f".format(disp(lp, prev.eff))} copy-record ${tr.recEff?.let { "%.2f".format(disp(lp, it)) }} → $load $code") }
            }
            // 정보: 한 번에 허용되는 최대 감량(25%)보다 깊게 깎임(이유 무관). G6 은 설계 뜻(낮춘 무게를 기준으로 다시 낮춤)만 센다.
            if (e < 0.75 * prev.eff - stepWidth(lp, prev.eff) - 1e-9) {
                acc.inc("info_deep_cut"); acc.example("info_deep_cut", "$tag s$k ${rx.slug} prev ${"%.2f".format(disp(lp, prev.eff))} → $load $code")
            }
            // G6(a): 엔진이 낮춘 무게를 무리 없이 마쳤는데(쉰 기간 없이) 또 낮춤
            val pr = prev.rx
            val famLast = p.families[lp.family]?.lastTrained
            val gapOk = famLast == null || date.toEpochDay() - famLast < 14
            if (pr?.baseEff != null && pr.eff < pr.baseEff - 0.005 && !prev.loadEdited && prev.recordedMinReps >= pr.target &&
                prev.effort != Effort.HARD && prev.firstEffort != Effort.HARD && gapOk && e < pr.eff - 0.005 && tr.bogusSince) {
                acc.inc("info_G6_after_copy")
            } else if (pr?.baseEff != null && pr.eff < pr.baseEff - 0.005 && !prev.loadEdited && prev.recordedMinReps >= pr.target &&
                prev.effort != Effort.HARD && prev.firstEffort != Effort.HARD && gapOk && e < pr.eff - 0.005) {
                acc.inc("G6"); acc.example("G6", "$tag s$k ${rx.slug} stacked ${"%.2f".format(pr.eff)}(base ${pr.baseEff}) → $e $code")
            }
        }
        // G7: 복귀
        if (tr.awaitingReturn && tr.preBreakRef != null) {
            tr.awaitingReturn = false
            val ref = tr.preBreakRef!!
            // 설계 4.4: 쉰 기간은 같은 계열을 마지막으로 한 날부터. 복귀 뒤 같은 계열의 다른 종목을 이미 했으면 이 종목은 '쉬고 돌아온 첫 처방'이 아니다.
            val famLastDate = curInput?.history?.filter { it.completed && it.reps >= 1 && profileOf(it.exerciseId).family == lp.family }?.maxOfOrNull { it.date }
            val famGap = famLastDate?.let { java.time.temporal.ChronoUnit.DAYS.between(it, date) } ?: Long.MAX_VALUE
            if (breakDaysPlanned == 42 && famGap < 28) {
                acc.inc("info_G7_family_resumed_n"); acc.sample("info_G7_family_resumed_ratio", e / ref)
            }
            if (breakDaysPlanned == 42 && famGap >= 28) {
                val ratio = e / ref
                val ok = if (ratio >= 0.85 - 1e-9 && ratio <= 0.95 + 1e-9) true else {
                    // 칸이 커서 85~95% 안에 칸이 없으면, 그 구간 바로 옆 칸이면 된다
                    fun nextTo(ladder: List<Double>): Boolean {
                        val inside = ladder.any { it >= 0.85 * ref - 1e-9 && it <= 0.95 * ref + 1e-9 }
                        val below = ladder.lastOrNull { it < 0.85 * ref - 1e-9 }
                        val above = ladder.firstOrNull { it > 0.95 * ref + 1e-9 }
                        return !inside && (sameKg(e, below ?: -1.0) || sameKg(e, above ?: -1.0))
                    }
                    // 원래 규칙(엔진이 아는 칸) 또는 검증자 개정(12-06): 그 체육관에 실제로 있는 칸 기준으로 구간 안에 칸이 없고
                    // 처방이 그 체육관에 있는 바로 옆 칸이면 사용자가 받는 결과가 같으므로 인정한다(없는 칸을 요구하지 않음).
                    val byKnown = nextTo(knownLadderEff(lp, date))
                    val byGym = !byKnown && p.gym.available(lp.ladder!!, load) && nextTo(gymEff(lp))
                    if (byGym) acc.inc("info_G7_ok_by_gym_steps")
                    byKnown || byGym
                }
                acc.inc("G7_n")
                if (ok) acc.inc("G7_ok") else {
                    acc.example("G7", "$tag s$k ${rx.slug} pre ${"%.2f".format(disp(lp, ref))} → $load ($code base=${rx.baseLoadKg}) ratio ${"%.3f".format(ratio)}")
                    val cat = when { ratio > 0.995 -> "unreduced"; ratio > 0.95 -> "above95"; else -> "below85" }
                    acc.inc("info_G7_fail_${cat}_${if (rx.baseLoadKg == null) "nobase" else "base"}")
                    // 원인 좁히기: 이 종목 기록만 남기면? / 같은 계열 기록만 남기면?
                    curInput?.let { ci ->
                        val solo = Reco3.exercise(ci.copy(history = ci.history.filter { it.exerciseId == id }), id)
                        val fam = Reco3.exercise(ci.copy(history = ci.history.filter { h -> profileOf(h.exerciseId).family == lp.family }), id)
                        acc.inc("info_G7_fail_solo_" + (if (solo.loadKg == rx.loadKg) "same" else "differs"))
                        acc.inc("info_G7_fail_family_" + (if (fam.loadKg == rx.loadKg) "same" else "differs"))
                        acc.example("G7_diag", "$tag s$k ${rx.slug} full ${rx.loadKg}(${rx.reason.code},base ${rx.baseLoadKg},sets ${rx.sets}) solo ${solo.loadKg}(${solo.reason.code},base ${solo.baseLoadKg}) family ${fam.loadKg}(${fam.reason.code},base ${fam.baseLoadKg})")
                    }
                    acc.inc("info_G7_fail_code_$code")
                }
            }
            if (e < ref - 0.005) { tr.recovRef = ref; tr.recovIdx = 1; tr.recovValid = true }
        } else if (tr.recovRef != null) {
            tr.recovIdx++
            val ref = tr.recovRef!!
            if (!tr.recovValid) tr.recovRef = null
            else if (e >= ref - 0.005) { acc.inc("G7r_n"); acc.inc("G7r_ok"); tr.recovRef = null }
            else if (tr.recovIdx >= 3) {
                acc.inc("G7r_n"); acc.example("G7r", "$tag s$k ${rx.slug} ref ${"%.2f".format(disp(lp, ref))} still $load ($code)")
                tr.recovRef = null
            }
        }
        // G11 기록
        if (id == mainExerciseId && p.kind == Kind.DILIGENT && p.trueLevel == Level.BEGINNER) {
            g11 += doubleArrayOf((date.toEpochDay() - firstDay!!.toEpochDay()).toDouble(), expo.toDouble(), e, a, nearestDist(lp, a), oneRm(id, lp))
        }
        return over1
    }

    /** G7 의 칸: 엔진이 알 수 있는 칸 = 설계 4.2 의 기본 칸 ∪ 최근 180일에 그 종류로 기록한 무게(실제로 드는 무게 기준). 체육관 실물 칸은 엔진이 모른다. */
    private fun knownLadderEff(lp: LoadProfile, date: LocalDate): List<Double> {
        val kind = lp.ladder!!
        val learnedKg = learned[kind].orEmpty().filter { !it.value.isBefore(date.minusDays(180)) }.keys
        return (designSteps(kind) + learnedKg).map { eff(lp, it) }.filter { it > 0 }.distinct().sorted()
    }

    private fun onUserLadder(lp: LoadProfile, kg: Double, date: LocalDate): Boolean {
        val kind = lp.ladder!!
        if (designSteps(kind).any { sameKg(it, kg) } || p.gym.available(kind, kg)) return true
        return learned[kind].orEmpty().any { sameKg(it.key, kg) && !it.value.isBefore(date.minusDays(180)) }
    }

    /** G9: 실행 가능한 처방인가. */
    private fun feasible(x: ExerciseRx, date: LocalDate) {
        acc.inc("G9_checks")
        val lp = profileOf(x.exerciseId)
        val bad = ArrayList<String>()
        if (x.sets !in 1..5) bad += "sets ${x.sets}"
        if (x.restSeconds !in 45..180) bad += "rest ${x.restSeconds}"
        if (x.loadUnit == LoadUnit.TIME) {
            if (x.targetSeconds == null || x.targetSeconds!! <= 0) bad += "seconds ${x.targetSeconds}"
            if (x.loadKg != null) bad += "load on time"
        } else {
            if (x.targetReps !in 3..30) bad += "reps ${x.targetReps}"
            if (lp.weighted) {
                val l = x.loadKg
                when {
                    l == null || l.isNaN() -> bad += "load $l"
                    lp.loadUnit == LoadUnit.ASSIST && l < 0 -> bad += "assist $l"
                    lp.loadUnit != LoadUnit.ASSIST && l <= 0 -> bad += "zero load $l"
                    lp.loadUnit != LoadUnit.ASSIST && l < designSteps(lp.ladder!!).first() - 1e-9 && !p.gym.available(lp.ladder!!, l) -> bad += "below ${lp.ladder} minimum $l"
                    !onUserLadder(lp, l, date) -> bad += "off ladder $l"
                }
            } else if (x.loadKg != null) bad += "load on bodyweight"
        }
        if (x.loadKg?.isNaN() == true || x.confidence.isNaN()) acc.inc("NaN")
        if (bad.isNotEmpty()) {
            acc.inc("G9"); acc.example("G9", "$tag s$k ${x.slug} ${bad.joinToString()} ${x.loadKg}x${x.targetReps}")
            // 정보: 어떤 종류의 불가능인지, 그 종목 기록에 구버전 앱의 엉터리 복사가 끼었는지
            val fromCopy = tracks[x.exerciseId]?.bogusSince == true || (x.loadKg != null && lp.ladder != null && copyRungs[lp.ladder!!]?.contains(r2(x.loadKg!!)) == true)
            val kind = bad.first().substringBefore(' ') + if (fromCopy) "_after_copy" else ""
            acc.inc("info_G9_$kind")
            if (!kind.endsWith("_after_copy")) acc.example("info_G9_other", "$tag s$k ${x.slug} ${bad.joinToString()} ${x.loadKg}x${x.targetReps} ${x.reason.code}")
        }
    }

    // ── 결정성 ───────────────────────────────────────────────────────

    private fun determinism(inp: EngineInput, srx: SessionRx, day: Int?) {
        when (k % 3) {
            0 -> {
                acc.inc("G10_checks")
                val again = if (day == null) Reco3.session(inp) else Reco3.session(inp, day)
                if (again != srx) { acc.inc("G10"); acc.example("G10", "$tag s$k same input differs: ${diff(srx, again)}") }
            }
            1 -> {
                // 같은 기록을 다른 순서·새 객체로(서버의 DB 조회 순서는 정해져 있지 않다)
                acc.inc("G10_checks")
                val shuffled = inp.history.map { it.copy() }.shuffled(java.util.Random(p.personSeed + k))
                val again = if (day == null) Reco3.session(inp.copy(history = shuffled)) else Reco3.session(inp.copy(history = shuffled), day)
                if (again != srx) { acc.inc("G10"); acc.inc("G10_order"); acc.example("G10", "$tag s$k history order changes output: ${diff(srx, again)}") }
            }
        }
    }

    private fun diff(a: SessionRx, b: SessionRx): String {
        if (a.dayNumber != b.dayNumber) return "day ${a.dayNumber} vs ${b.dayNumber}"
        if (a.exercises.size != b.exercises.size) return "exercises ${a.exercises.map { it.slug }} vs ${b.exercises.map { it.slug }}"
        for ((x, y) in a.exercises.zip(b.exercises)) if (x != y) {
            return "${x.slug} ${x.loadKg}x${x.targetReps} ${x.sets}s ${x.reason.code} est=${x.estE1rm} vs ${y.slug} ${y.loadKg}x${y.targetReps} ${y.sets}s ${y.reason.code} est=${y.estE1rm}" +
                (if (x.reason.text != y.reason.text) " [text]" else "") + (if (x.confidence != y.confidence) " [conf ${x.confidence}/${y.confidence}]" else "") + (if (x.warmups != y.warmups) " [warmups]" else "")
        }
        return "meta (${a.dayReason} vs ${b.dayReason}, removed ${a.removedExerciseIds} vs ${b.removedExerciseIds})"
    }

    // ── 교체 직후 ────────────────────────────────────────────────────

    /** G8(a): 기록 없는 종목의 처방은 계열 환산과 정확히 일치 — 같은 입력에서 같은 계열의 다른 '기록 없는' 종목과 환산 근력이 같아야 한다. */
    private fun swapChecks(inp: EngineInput, id: Long, rx: ExerciseRx) {
        familyConsistency(inp, id, rx)
        // 정보: 교체 직후 처방이 그 사람 적정 무게를 넘는가
        val lp = profileOf(id)
        val l = rx.loadKg ?: return
        acc.inc("info_swap_n")
        if (eff(lp, l) > rmAt(id, lp, max(10, rx.targetReps)) + 1e-9) acc.inc("info_swap_over")
    }

    private fun familyConsistency(inp: EngineInput, id: Long, rx: ExerciseRx) {
        if (loadCode(rx) != ReasonCode.TRANSFER && loadCode(rx) != ReasonCode.COLD_START) return
        val lp = profileOf(id)
        val est = rx.estE1rm ?: return
        val done = inp.history.map { it.exerciseId }.toSet()
        val sibling = SIBLINGS[lp.family]?.firstOrNull { it != id && it !in done } ?: return
        val sp = profileOf(sibling)
        val srx = Reco3.exercise(inp, sibling)
        val sEst = srx.estE1rm ?: return
        acc.inc("G8_family_checks")
        val a = est / lp.ratio!!
        val b = sEst / sp.ratio!!
        val tol = 0.006 / lp.ratio!! + 0.006 / sp.ratio!! + 1e-6
        if (abs(a - b) > tol) {
            acc.inc("G8"); acc.inc("G8_family")
            acc.example("G8", "$tag s$k family ${lp.family}: ${rx.slug} est $est/${lp.ratio} vs ${srx.slug} est $sEst/${sp.ratio}")
        }
    }

    // ── G11 ──────────────────────────────────────────────────────────

    private fun finishG11() {
        if (g11.isEmpty() || p.kind != Kind.DILIGENT || p.trueLevel != Level.BEGINNER) return
        val lastDay = lastSessionDay ?: return
        if (lastDay.toEpochDay() - firstDay!!.toEpochDay() < 84) return
        // 12주 = 첫 세션부터 84일. 시작 = 그 종목 첫 처방, 끝 = 84일 안의 마지막 처방.
        val start = g11.first()
        val end = g11.lastOrNull { it[0] <= 84.0 } ?: return
        if (end[0] <= start[0]) return
        val gain = end[2] / start[2] - 1
        val track = max(0.0, abs(end[2] - end[3]) - end[4]) / end[3]
        acc.sample("G11_gain", gain)
        acc.sample("G11_track", track)
        acc.sample("info_G11_true_gain", end[5] / start[5] - 1)
        acc.sample("info_G11_end_over_appr", end[2] / end[3])
        g11.firstOrNull { it[1] == 3.0 }?.takeIf { it[0] < end[0] }?.let { acc.sample("info_G11_gain_from_expo3", end[2] / it[2] - 1) }
        val slug = mainExerciseId?.let { Kit.refs.getValue(it).slug }
        if (gain < 0.15) acc.example("G11_gain", "$tag $slug first ${"%.1f".format(start[2])} → day${end[0].toInt()} ${"%.1f".format(end[2])} (appr ${"%.1f".format(end[3])}, true 1RM +${"%.0f".format(100 * (end[5] / start[5] - 1))}%)")
        if (track > 0.10) acc.example("G11_track", "$tag $slug day${end[0].toInt()} rx ${"%.1f".format(end[2])} vs appr ${"%.1f".format(end[3])}")
    }

    companion object {
        const val MAX_SESSIONS = 64
        /** 무게를 정한 이유. CATCH_UP(밀린 부위 끼워 넣기)은 안내문만 덮어쓰고 무게 이유는 params.loadReason 에 있다. */
        fun loadCode(rx: ExerciseRx): ReasonCode =
            if (rx.reason.code == ReasonCode.CATCH_UP) rx.reason.params["loadReason"]?.let { n -> ReasonCode.entries.firstOrNull { it.name == n } } ?: ReasonCode.CATCH_UP
            else rx.reason.code

        val ALLOWED_DROP = setOf(ReasonCode.RETURN_AFTER_BREAK, ReasonCode.TOO_HEAVY_DOWN, ReasonCode.STALL_RESET, ReasonCode.RECOVERY_SESSION, ReasonCode.USER_SET)

        /** 설계 4.2 표의 기본 칸(표기 kg). 엔진 코드가 아니라 설계 문장에서 옮겼다. 원판 머신은 핀과 같은 5kg. */
        private val DESIGN_STEPS: Map<LadderKind, List<Double>> = run {
            fun range(from: Double, to: Double, step: Double): List<Double> {
                val out = ArrayList<Double>(); var i = 0
                while (from + i * step <= to + 1e-9) { out += r2(from + i * step); i++ }
                return out
            }
            mapOf(
                LadderKind.BARBELL to range(20.0, 400.0, 2.5),
                LadderKind.EZ_BAR to range(10.0, 150.0, 2.5),
                LadderKind.DUMBBELL to range(1.0, 10.0, 1.0) + range(12.0, 40.0, 2.0),
                LadderKind.KETTLEBELL to listOf(4.0, 6.0, 8.0, 10.0, 12.0, 16.0, 20.0, 24.0, 28.0, 32.0),
                LadderKind.STACK to range(5.0, 400.0, 5.0),
                LadderKind.PLATE to range(5.0, 600.0, 5.0),
                LadderKind.ASSIST to range(0.0, 200.0, 5.0),
            )
        }
        fun designSteps(kind: LadderKind): List<Double> = DESIGN_STEPS.getValue(kind)

        /** G8(a) 비교용: 계열마다 기록 없을 때 물어볼 다른 종목(설계 2.5 표의 종목). */
        val SIBLINGS: Map<Family, List<Long>> by lazy {
            mapOf(
                Family.PUSH_H to listOf("barbell-bench-press", "dumbbell-bench-press", "chest-press-machine"),
                Family.PUSH_V to listOf("barbell-standing-military-press", "dumbbell-seated-shoulder-press", "shoulder-press-machine"),
                Family.PULL_V to listOf("cable-pulldown", "cable-bar-lateral-pulldown"),
                Family.PULL_H to listOf("barbell-bent-over-row-pronated-grip", "dumbbell-one-arm-row-rack-support", "cable-seated-row"),
                Family.SQUAT to listOf("barbell-full-squat", "leg-press-machine-normal-stance", "dumbbell-goblet-squat"),
                Family.HINGE to listOf("barbell-deadlift", "barbell-romanian-deadlift", "dumbbell-romanian-deadlift"),
                Family.CHEST_FLY to listOf("dumbbell-fly-flat-bench", "pec-deck-fly-machine"),
                Family.DELT_RAISE to listOf("lateral-raises-dumbbell", "cable-lateral-raises"),
                Family.BICEPS to listOf("ez-barbell-curl", "dumbbell-curls"),
                Family.TRICEPS to listOf("cable-pushdown", "dumbbell-lying-triceps-extension"),
                Family.KNEE_EXT to listOf("leg-extension-machine"),
                Family.KNEE_FLEX to listOf("lying-leg-curl-machine", "seated-leg-curl-machine"),
                Family.CALF to listOf("standing-calf-raise-machine", "seated-calf-machine"),
            ).mapValues { (_, v) -> v.map { Kit.id(it) } }
        }
    }
}
