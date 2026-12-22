package com.richjun.liftupai.domain.reco3.engine

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 운동 추천 v3 엔진의 진입점. 순수 함수 — 같은 입력이면 같은 출력이고, DB·시계·난수를 읽지 않는다.
 * 상태를 따로 쌓지 않는다. 처방은 매번 기록(input.history)에서 다시 계산한다.
 */
object Reco3 {
    /**
     * 오늘 할 Day 와 그 처방 전체. dayNumber 를 주면 그 Day 를 처방한다.
     * @param swaps 플랜 종목 → 대신 처방할 종목. 빈 봉도 무거운 종목(belowLadder)을 같은 계열 덤벨·머신으로 바꿀 때 파사드가 넘긴다(DESIGN 4.2-5).
     */
    fun session(input: EngineInput, dayNumber: Int? = null, swaps: Map<Long, Long> = emptyMap()): SessionRx {
        val pr = Prescriber(input)
        val locale = input.profile.locale
        val queued = Rotation.next(pr.ev, locale)
        val chosen = dayNumber ?: queued.dayNumber
        val reason = if (chosen == queued.dayNumber) queued.reason else ReasonText.day(DayReasonCode.USER_PICK, locale)
        val day = input.plan?.days?.firstOrNull { it.dayNumber == chosen }
            ?: return SessionRx(RECO3_ENGINE_VERSION, chosen, if (input.plan == null) ReasonText.day(DayReasonCode.NO_PLAN, locale) else reason, emptyList(), emptyList(), 0)

        val catchUp = Rotation.catchUp(pr.ev, day)
        val planned = day.exercises.sortedBy { it.order }.filter { it.exerciseId != catchUp?.removeExerciseId }
        // 웜업은 주력 복합 첫 종목에만 붙인다.
        val firstMain = planned.firstOrNull { pr.ev.profileOf(it.exerciseId)?.role == Role.MAIN }?.exerciseId
        val out = ArrayList<ExerciseRx>()
        if (catchUp != null) out += pr.rx(catchUp.exerciseId, catchUp = catchUp, warmup = true)
        for (pe in planned) {
            val sub = swaps[pe.exerciseId]?.takeIf { it in input.exercises && it != pe.exerciseId && it !in input.blockedExerciseIds }
            out += if (sub == null) pr.rx(pe.exerciseId, warmup = pe.exerciseId == firstMain, planned = pe)
            else pr.swapped(pe.exerciseId, sub, warmup = pe.exerciseId == firstMain, planned = pe)
        }
        return SessionRx(
            engineVersion = RECO3_ENGINE_VERSION, dayNumber = chosen, dayReason = reason, exercises = out,
            removedExerciseIds = listOfNotNull(catchUp?.removeExerciseId), estimatedMinutes = estimateMinutes(out),
        )
    }

    /** 종목 하나의 처방(교체, 종목 추가, 채팅 질문용). 플랜에 없는 종목도 된다. */
    fun exercise(input: EngineInput, exerciseId: Long): ExerciseRx = Prescriber(input).rx(exerciseId, warmup = true)

    /** 다음에 할 Day 와 이유. */
    fun nextDay(input: EngineInput): DayChoice = Rotation.next(Evidence(input), input.profile.locale)

    /** 내 무게 화면·통계·채팅용: 기록이 있는 무게 종목마다 엔진이 기준으로 삼는 무게. */
    fun strength(input: EngineInput): List<StrengthView> = Prescriber(input).strengthViews()

    private fun estimateMinutes(list: List<ExerciseRx>): Int {
        var sec = 180.0
        for (x in list) {
            val work = x.targetSeconds ?: 40
            sec += x.sets * (work + x.restSeconds) + x.warmups.size * 60 + 30
        }
        return ceil(sec / 60.0).toInt()
    }
}

/** 한 번의 호출 동안 근거·근력 계산을 공유하며 종목별 처방을 만든다. */
internal class Prescriber(private val input: EngineInput) {
    val ev = Evidence(input)
    val strength = Strength(ev)
    private val profile = input.profile
    private val today = input.today
    private val locale = profile.locale

    fun rx(exerciseId: Long, catchUp: CatchUpPlan? = null, warmup: Boolean = false, planned: PlanExercise? = null): ExerciseRx {
        val ref = input.exercises[exerciseId]
            ?: throw IllegalArgumentException("EngineInput.exercises 에 종목 $exerciseId 가 없습니다")
        val p = input.catalog.resolve(ref)
        val rx = when (p.loadUnit) {
            LoadUnit.TIME -> timed(ref, p, planned)
            LoadUnit.NONE -> bodyweight(ref, p)
            else -> weighted(ref, p, warmup)
        }
        if (catchUp == null) return rx
        val params = linkedMapOf(
            "part" to ReasonText.part(catchUp.type, locale), "weeks" to catchUp.weeks.toString(),
            "exercise" to ref.name, "loadReason" to rx.reason.code.name,
        )
        return rx.copy(sets = min(rx.sets, 2), catchUp = true, reason = ReasonText.build(ReasonCode.CATCH_UP, params, locale))
    }

    /** 빈 봉도 무거워 같은 계열의 다른 종목으로 바꾼 처방. 숫자는 그 종목의 처방 그대로, 이유만 바꾼 까닭을 말한다. */
    fun swapped(fromId: Long, toId: Long, warmup: Boolean, planned: PlanExercise?): ExerciseRx {
        val rx = rx(toId, warmup = warmup, planned = planned)
        // 교체 종목을 이미 해 봤다면 감량·복귀·진행 이유와 첫 세트 확인 여부도 그 기록을 따른다.
        if (ev.accepted(toId).isNotEmpty()) return rx.copy(swappedFromExerciseId = fromId)
        val params = linkedMapOf(
            "variant" to "below_swap", "from" to (input.exercises[fromId]?.name ?: fromId.toString()),
            "exercise" to (input.exercises[toId]?.name ?: toId.toString()),
            "load" to (rx.loadKg?.let { ReasonText.kg(it) } ?: ""), "target" to rx.targetReps.toString(),
            "loadReason" to rx.reason.code.name,
        )
        return rx.copy(reason = ReasonText.build(ReasonCode.COLD_START, params, locale), askFirstSet = true, swappedFromExerciseId = fromId)
    }

    // ── 무게 있는 종목 ───────────────────────────────────────────────

    private fun weighted(ref: ExerciseRef, p: LoadProfile, warmup: Boolean): ExerciseRx {
        val id = ref.id
        val ratio = p.ratio!!
        val space = ev.space(p)
        val ladder = ev.ladder(p)
        fun kg(eff: Double) = ReasonText.kg(space.fromEff(eff))
        val lo = Rules.repLo(p.role, profile)
        val sessions = ev.accepted(id)
        val last = sessions.lastOrNull()
        val famLast = ev.familyLastEvidence(p.family, weightedOnly = true)
        val est = strength.estimate(id, p)
        val conf = strength.confidence(id)
        val cautious = Rules.isCautiousAge(profile.age)
        val compound = p.role == Role.MAIN || p.role == Role.ACCESSORY
        // 미성년·60세 이상의 복합 종목은 8회 아래로 처방하지 않는다(DESIGN 4.6 '복합 최소 8회').
        val minReps = if (compound && cautious) Progression.COMPOUND_MIN_REPS else Progression.MIN_TARGET
        var sets = Rules.sets(p.role, profile, input.context.sessionMinutes, ev.trustedSessionCount)
        val realCount = sessions.count { !it.workingWeight }
        // 초보의 스쿼트·데드리프트 첫 4회는 여유를 넉넉히(4.6)
        // 바벨 스쿼트·데드리프트 변형은 보조 종목(프런트 스쿼트 등)도 같은 한도 안이다.
        val barbellVariant = p.ladder == LadderKind.BARBELL && (ref.slug.contains("squat") || ref.slug.contains("deadlift"))
        val gentle = profile.level == Level.BEGINNER && (p.role == Role.MAIN || barbellVariant) && p.role != Role.ISOLATION &&
            (p.family == Family.SQUAT || p.family == Family.HINGE) && realCount < 4

        var load: Double
        var target: Int
        var code: ReasonCode
        var finding = false
        // 표 기본값(자기 신고 수준 그대로)으로 계산한 무게. 첫 처방은 이보다 가볍게 내고, "쉬웠다"가 이어지면 여기까지는 크게 올린다.
        val prior = strength.table(p.family) * ratio / (1 + (lo + 4.0) / 30.0)
        val params = LinkedHashMap<String, String>()
        var baseLoad: Double? = null
        var ask = conf < 0.5
        var rir = Rules.RIR_DEFAULT + (if (gentle) 1 else 0) + (if (cautious) 1 else 0)
        var below = false
        var quiet = false

        val base = Progression.baseSession(sessions, lo, today)
        if (base == null || last == null) {
            // [B] 기록 없음: 근력 추정에서 계산(계열 환산 또는 표 기본값)
            val famEvidence = strength.familyHasEvidence(p.family)
            val famGap = famLast?.let { daysBetween(it, today) }
            rir = 2.0 + (if (famEvidence) 1 else 2) + (if (famEvidence && famGap != null && famGap > 21) 1 else 0) + (if (cautious) 1 else 0)
            rir = min(5.0, rir)
            // 다른 계열에서 수준을 증명한 복합 계열의 첫 처방은 여유를 최대 한 번 덜 둔다(16장 B3) — 할인과 여유를 둘 다 다 쌓으면 이중 안전선이다.
            if (!famEvidence && p.family.compound) rir -= strength.partProof(p.family)
            // 처음 하는 종목: 표 기본값으로 계산한 여유 2회 무게의 1.3배 이하
            val cap = 1.3 * strength.table(p.family) * ratio / (1 + (lo + 2) / 30.0)
            val pct = if (famEvidence) Break.pct(famGap) else 0.0
            val planned = min(est / (1 + (lo + rir) / 30.0), cap) * (1 - pct)
            // 첫 처방은 계산값보다 더 가볍게 낸다(13장 5-2). 표 기본값은 사람마다 ±30% 넘게 빗나가고 자기 신고 수준은 더 빗나간다 —
            // 계산값 그대로 내면 여섯 명 중 한 명에게는 10회도 못 드는 무게다. 가볍게 시작하고 첫 세트 답으로 그 자리에서 올린다.
            // 계열 기록이 조금 생겼다고 바로 믿지 않는다: 기록이 쌓인 만큼만 환산 할인(10%)으로 옮겨 가고 나머지는 근거 없는 첫 처방과 같은 할인을 쓴다(13장 6-4).
            // 머신(핀 머신·원판 로드 머신 = STACK)은 무거워도 다칠 위험이 낮고 첫 세트 '힘들었어요'로 바로 내린다 → 기본 할인만 절반
            // (13장 7-3, 대표 결정 12-08: 머신은 첫 처방 안전선을 조금 넘어도 된다). 수준 과신 보호(LEVEL_TRUST)와 환산 할인은 그대로 둔다.
            // 스미스 머신·원판을 드는 자유 운동(PLATE 칸이지만 TOTAL)은 여기 들지 않는다. 운영 근거: 378 의 첫 머신 4종목이 모두 5kg → 본인이 10~20kg 으로 고쳤다.
            val machine = p.loadUnit == LoadUnit.STACK
            val baseDiscount = if (machine) BLIND_DISCOUNT * MACHINE_DISCOUNT_SHARE else BLIND_DISCOUNT
            val blind = 1 - (1 - baseDiscount) * Rules.levelMultiplier(profile.level).pow(LEVEL_TRUST - 1)
            val w = strength.familyTrust(p.family)
            // 중급 이상이라는 답을 다른 계열에서 이미 증명했으면(벤치·로우·컬은 들었는데 숄더프레스는 처음) 그만큼 할인을 푼다(12-17).
            // 운영 근거: 첫 실결제자(상급)가 상체를 상급표의 92%(중앙값)만큼 든 이틀 뒤, 덤벨 숄더프레스가 계산값 11kg 인데 4kg 로 나갔다(본인은 14kg × 10).
            // 시뮬레이터 4,200명 × 씨앗 3: 대상 처방의 중앙값 진짜 10RM 의 28 → 44%, 그중 10% 초과 0.17~0.35%, 전체 안전 지표는 0.01%p 안에서 같다.
            val proof = strength.partProof(p.family)
            val unseen = (1 - proof) * blind + proof * min(blind, if (p.family.compound) COMPOUND_PROVEN_DISCOUNT else PROVEN_DISCOUNT)
            val discount = if (famEvidence) w * TRANSFER_DISCOUNT + (1 - w) * max(unseen, TRANSFER_DISCOUNT) else unseen
            val raw = planned * (1 - discount)
            finding = true
            val snapped = ladder.snap(raw)
            load = snapped ?: ladder.min ?: raw
            // 계산 무게가 가장 가벼운 칸의 85% 미만이면(바벨 17kg 미만) 그 칸으로 올려 주지 말고 다른 종목을 권해야 한다(4.2-5).
            below = snapped == null && raw < load * COLD_BELOW_LADDER_RATIO
            target = lo
            // 쉰 탓에 더 낮춘 경우에만 '원래 무게'를 기억한다. 처음이라 둔 여유는 감량이 아니다(첫 세트 답과 다음 세션의 한 걸음으로 맞춘다).
            if (pct > 0) ladder.snap(raw / (1 - pct))?.let { if (it > load + 0.005) baseLoad = it }
            val source = if (famEvidence) strength.transferSource(p.family, id) else null
            val sourceBase = source?.let { Progression.baseSession(ev.accepted(it), 1, today) }
            if (source != null && sourceBase != null) {
                code = ReasonCode.TRANSFER
                params["source"] = input.exercises[source]?.name ?: source.toString()
                params["sourceLoad"] = ReasonText.kg(sourceBase.loadKg)
                params["sourceExerciseId"] = source.toString()
            } else code = ReasonCode.COLD_START
            if (pct > 0) { params["pct"] = pctText(pct); sets = Break.sets(sets, famGap) }
            ask = true
        } else {
            // 쉰 기간은 같은 계열을 마지막으로 한 날부터. 직접 입력한 무게가 더 최근이면 그날부터.
            val refDate = when {
                famLast == null -> base.date
                base.workingWeight && base.date.isAfter(famLast) -> base.date
                else -> famLast
            }
            val gap = daysBetween(refDate, today)
            val exGap = daysBetween(last.date, today)
            // 같은 계열을 다른 종목으로 했어도 그 종목을 24주 넘게 안 했으면 감량한다.
            val pct = if (exGap > OWN_GAP_DAYS) max(Break.pct(gap), Break.pct(exGap)) else Break.pct(gap)
            // 지난 기록에서 나오는 한 걸음. 오래됐어도 계산은 해 둔다 — 쉬고 돌아올 때 기준 무게를 바로잡는 데 쓴다.
            val raw = Progression.step(base, sessions, lo, ladder, gentle, prior * (if (p.role == Role.ISOLATION) ISOLATION_CATCHUP else 1.0), minReps)
            // 지난번이 너무 무거웠다(못 채움·정체). 28일 안이면 아래 [A] 가 그 걸음(낮춘 무게)을 그대로 쓴다.
            val down = raw.code == ReasonCode.TOO_HEAVY_DOWN || raw.code == ReasonCode.STALL_RESET
            // 쉬고 돌아올 때의 기준(원래 무게). '내 무게'로 1~2회 최대 무게를 알려 줬으면 그 무게가 아니라 범위 시작 횟수로 바꾼 무게다
            // (100kg × 1 → 14일 뒤 95kg × 10회가 나가던 것).
            val l0 = onLadder(ladder, Progression.effectiveBase(base)).let { full ->
                raw.takeIf { it.variant == "working_max" }?.load?.let { onLadder(ladder, it) }?.takeIf { it < full - 0.005 } ?: full
            }
            // 이 종목만 오랜만이고 같은 계열은 최근에 했으면(감량 없음) 지난번에서 한 걸음을 그대로 잇는다. 단 내리는 걸음은 잇지 않는다.
            val step = raw.takeIf { exGap <= RECENT_DAYS || (pct == 0.0 && exGap <= STALE_DAYS) }
                ?.takeIf { exGap <= RECENT_DAYS || it.load > base.load + 0.005 }
            if (step != null && (pct == 0.0 || step.code == ReasonCode.TOO_HEAVY_DOWN || step.code == ReasonCode.STALL_RESET)) {
                // [A] 지난번에서 한 걸음
                // 지난 무게가 그 사람 칸에 없으면(장비의 가장 가벼운 칸보다 가볍게 적힌 옛 기록 등) 칸 위의 무게로 옮긴다.
                load = onLadder(ladder, step.load)
                target = step.target
                code = step.code
                baseLoad = step.baseLoad
                quiet = step.quietCheck
                below = step.variant == "no_lower" || step.load < load * BELOW_LADDER_RATIO
                // 그 종목 첫 몇 번은 아직 무게를 찾는 중이다: 못 채웠거나 힘들었던 적이 없으면 첫 세트 확인을 계속 켜 둔다.
                // "적당했다"가 두 번이면 자리를 잡은 것이다(한 번은 잘못 누른 것일 수 있다).
                // 힘들었거나 못 채운 적이 있어도 그 뒤에 그 무게를 쉽게 해냈으면 다시 찾는 중이다(13장 6-1).
                val realSessions = sessions.filter { !it.workingWeight }
                val ceiling = Progression.ceilings(realSessions).isNotEmpty() || realSessions.any { it.choseOwn && it.verdict == null } ||
                    realSessions.count { it.verdict == Effort.OK } >= 2
                finding = step.finding || (realCount < FINDING_SESSIONS && !ceiling && !base.workingWeight)
                ask = ask || finding
                params["load"] = kg(if (code == ReasonCode.PROGRESS_REPS || code == ReasonCode.RETRY) step.prevLoad else load)
                params["reps"] = step.prevReps.toString()
                params["target"] = target.toString()
                params["hi"] = step.hi.toString()
                params["lo"] = lo.toString()
                params["prevLoad"] = kg(step.prevLoad)
                (step.baseLoad ?: base.rxBase)?.let { params["base"] = kg(it) }
                step.variant?.let { params["variant"] = it }
                if (step.userSet) params["userSet"] = "true"
            } else {
                // 쉬고 돌아옴(또는 이 종목만 오랜만). 지난번에 증명된 무게에서 달력 기준으로 조금만 낮춘다.
                // 1년 넘게 쉬었으면 한 번에 25% 한도를 넘어 감량표(−30·−35%)대로 내린다 — 이유 문장의 비율과 실제 무게가 같아야 한다.
                load = if (pct > 0) Load.snapReturn(ladder, l0 * (1 - pct), l0, max(Progression.MAX_DROP, pct)) else l0
                // 224일 넘게 쉰 초보는 표 기본값 아래로 내리지 않는다(DESIGN 4.4 표). 원래 무게보다 무겁게는 하지 않는다.
                if (pct >= Break.LONGEST_PCT && profile.level == Level.BEGINNER) {
                    ladder.snap(prior)?.takeIf { it > load + 0.005 && it <= l0 + 0.005 }?.let { load = it }
                }
                // 13일 안에 이 종목에 이미 "쉬고 오셨으니 낮춘" 처방을 냈으면(세션을 열었지만 완료 표시를 안 했다) 그보다 더 낮추지 않는다.
                // 완료 표시가 없어 근거는 못 되지만, 2주도 안 돼 감량이 한 번 더 겹쳐 보이면 안 된다(13장 6-6).
                val issued = input.history.filter { s ->
                    s.exerciseId == id && !s.completed && s.sessionId != input.activeSessionId && !s.date.isAfter(today) &&
                        daysBetween(s.date, today) < REISSUE_DAYS && s.rx?.loadKg != null && s.rx.baseLoadKg != null
                }.maxWithOrNull(compareBy({ it.date }, { it.sessionId }))?.rx?.loadKg?.let { space.toEff(it) }
                if (issued != null && load < issued - 0.005 && issued <= l0 + 0.005) load = onLadder(ladder, issued)
                val lowered = load < l0 - 0.005
                val prevTarget = base.rx?.targetReps ?: base.reps
                target = if (lowered && step == null) lo else min(base.reps, prevTarget).coerceIn(lo, Load.repHi(lo, load, ladder.up(load)))
                code = ReasonCode.RETURN_AFTER_BREAK
                if (lowered) baseLoad = l0
                params["weeks"] = Break.weeks(if (pct > 0) gap else exGap).toString()
                params["pct"] = if (pct > 0 && lowered) pctText(pct) else ((1 - load / l0) * 100).roundToInt().toString()
                params["base"] = kg(l0)
                params["load"] = kg(load)
                params["target"] = target.toString()
                if (!lowered) params["variant"] = "same"
                if (pct > 0) sets = Break.sets(sets, gap)
                ask = ask || Break.askFirstSet(gap)
                // 28일 넘게 지났어도 지난번 첫 세트가 5회도 안 됐으면(그 무게는 애초에 무리였다) 그 실패에서 계산한 무게를 넘지 않는다 —
                // 100kg × 10회 처방에 1회만 하고 29일 뒤 90kg 를 다시 내보내던 것(리뷰 12-15). 그보다 가벼운 실패(그날 컨디션)는 예전처럼
                // 쉰 기간 감량과 원래 무게 기억(RETURN_UP) — 모든 실패에 걸면 시뮬레이터 복귀 회복(G7)이 96.5 → 94.6%(시드 7)로 떨어졌다.
                val failCap = if (down && base.firstReps < Progression.COARSE_HOLD_MIN_REPS) onLadder(ladder, raw.load) else null
                if (failCap != null && failCap < load - 0.005) {
                    load = failCap
                    target = lo
                    code = ReasonCode.TOO_HEAVY_DOWN
                    baseLoad = null
                    params.clear()
                    params["load"] = kg(load)
                }
            }
        }

        // 마지막 기록 뒤에 해 봤지만 하나도 못 들었으면(복귀 첫날 0회·"힘들었어요") 그때 처방보다 올리지 않는다.
        // 범위 시작 횟수에도 못 미쳤으면(0회 등) 그 무게도 무겁다 — '힘들었어요'처럼 한 칸 내린다(25% 한도, 아래 칸이 없으면 그 무게).
        if (last != null) ev.failedAttempt(id, last.date)?.let { failed ->
            val failedRx = failed.rx!!
            val issued = space.toEff(failedRx.loadKg!!)
            if (issued <= 0) return@let
            val onRung = onLadder(ladder, issued)
            val best = input.history.filter { it.sessionId == failed.sessionId && it.exerciseId == id }.maxOfOrNull { it.reps } ?: 0
            val cap = if (best < failedRx.repLo) Progression.lowerWithin(ladder, onRung, onRung * 0.90) ?: onRung else onRung
            if (load > cap + 0.005) {
                load = cap
                target = failedRx.targetReps.coerceIn(minReps, Progression.MAX_TARGET)
                code = if (cap < onRung - 0.005) ReasonCode.TOO_HEAVY_DOWN else ReasonCode.HARD_HOLD
                // 앞 단계의 변형(between·coarse 등)이 이 문장에 붙지 않게
                params.remove("variant")
                params["load"] = kg(load)
                baseLoad = base?.let { Progression.effectiveBase(it) }?.takeIf { it > load + 0.005 }
                finding = false
            }
        }
        // 미성년·60세 이상: 계산값이 가장 가벼운 칸에 한참 못 미치면 그 칸으로 올려 내보내되 '아직 무겁다'를 남겨 대체하게 한다.
        if (base != null && cautious && compound && base.reps < minReps && load <= (ladder.min ?: 0.0) + 0.005 &&
            Evidence.e1rmOf(base.load, base.reps, 0.0) / (1 + (lo + rir) / 30.0) < load * COLD_BELOW_LADDER_RATIO) below = true

        // 가장 최근 기록이 근거에서 빠졌고(평소와 너무 다른 무게, 교체하며 남은 숫자) 처방이 그보다 10% 넘게 가벼우면 그 까닭을 말한다.
        val dropped = ev.discardedLatest(id)?.takeIf { it.discard != Discard.LOW && load < it.load * 0.9 - EPS && base?.workingWeight != true }
        if (dropped != null && code !in EXPLAINED_DROPS) {
            code = ReasonCode.TOO_HEAVY_DOWN
            params["variant"] = "unverified"
            params["record"] = kg(dropped.load)
            params["load"] = kg(load)
        }

        val tappedLoad = if (dropped == null) ev.tappedLatest(id)?.takeIf { load < it * 0.9 - EPS && base?.workingWeight != true } else null
        if (tappedLoad != null && code !in EXPLAINED_DROPS) {
            code = ReasonCode.TOO_HEAVY_DOWN
            params["variant"] = "tapped"
            params["record"] = kg(tappedLoad)
            params["load"] = kg(load)
        }

        target = target.coerceIn(1, Progression.MAX_TARGET)
        val up1 = ladder.up(load)
        val hi = max(Load.repHi(lo, load, up1), target)
        // 첫 세트 확인의 '쉬웠어요' 칸(무게를 찾는 중).
        // - 처음 하는 날: 계산값(prior) 쪽으로 1.1~1.6배 — prior 를 넘지 않는다(머신 첫 처방 0.82 prior 에서 넘던 것, Gemini 리뷰 12-08).
        // - prior 에 한참 못 미치면(80% 아래): 그 자리에서 prior 까지(최대 2배, 13장 7-1). 그 밖: 세션 안에서 35%까지.
        // - 초보의 스쿼트·데드리프트 첫 4회(gentle)는 다음 세션처럼 15% 안(같은 날만 크게 뛰던 역전, Gemini 리뷰 12-08).
        // - 범위 안에 칸이 없으면(5kg 핀의 5 → 10kg) 한 칸은 올려 볼 수 있다 — 가장 작은 걸음이다(raiseWithin).
        val toPrior = if (prior > 0) prior / load else Progression.TOWARD_PRIOR_RATIO
        val chipRatio = when {
            prior > 0 && load < prior * Progression.FAR_BELOW_PRIOR -> min(Progression.FAR_BELOW_MAX_RATIO, toPrior)
            base == null -> toPrior.coerceIn(Progression.EASY_RATIO, Progression.TOWARD_PRIOR_RATIO)
            else -> FIRST_SET_FINDING_RATIO
        }
        val easy = when {
            params["variant"] == "no_lower" -> null
            finding -> Progression.raiseWithin(ladder, load, chipRatio)
            else -> (ladder.up(load, 2)?.takeIf { it <= load * 1.2 + EPS } ?: up1)
                ?.takeIf { it <= load * FIRST_SET_MAX_RATIO + EPS }
        }?.let { if (gentle) Progression.capGentle(ladder, load, it) else it }
            // 큰 칸 하나가 두 배(1 → 2kg)인데 표로도 설명이 안 되면 첫 세트에서 올리지 않는다(횟수로 간다).
            ?.takeIf { p.ladder !in SMALL_STEP_LADDERS || load > SMALL_LOAD_KG || it <= load * FIRST_SET_MAX_RATIO + EPS || it <= prior * 1.10 + EPS }
        // "힘들었어요"는 10% 아래 칸, 한 번에 25% 한도(13장 5-2). 아래 칸이 25% 넘게 가벼우면(5kg 핀의 10 → 5kg) null — 무게는 지킨다.
        // (최소 한 칸으로 바꿔 보았으나 4,200명 시뮬레이터에서 3회차 수렴 G2 가 71.1% → 69.8% 로 떨어져 되돌렸다, 12-16.)
        val hard = Progression.lowerWithin(ladder, load, load * 0.90)
        val loadKg = space.fromEff(load)
        val neighbors = listOfNotNull(up1, ladder.down(load)).map { space.fromEff(it) }
        val warmups = if (warmup && p.role == Role.MAIN) Load.warmups(p, ladder, load, profile.age).map { Warmup(space.fromEff(it.first), it.second) } else emptyList()
        return ExerciseRx(
            exerciseId = id, slug = ref.slug, family = p.family, role = p.role,
            sets = sets, targetReps = target, repLo = min(lo, target), repHi = hi, targetSeconds = null,
            loadKg = loadKg, loadUnit = p.loadUnit,
            loadSteps = ladder.around(load).map { space.fromEff(it) }.sorted(),
            stepDownKg = neighbors.filter { it < loadKg }.maxOrNull(), stepUpKg = neighbors.filter { it > loadKg }.minOrNull(),
            restSeconds = Rules.restSeconds(p.role, profile.level), warmups = warmups,
            reason = ReasonText.build(code, if (p.loadUnit == LoadUnit.ASSIST) params + ("assist" to "true") else params, locale),
            adjust = Adjust(easy?.let { space.fromEff(it) }, hard?.let { space.fromEff(it) }),
            askFirstSet = ask, confidence = conf,
            baseLoadKg = baseLoad?.let { space.fromEff(it) }, estE1rm = r2(est),
            rirTarget = rir,
            belowLadder = below, quietCheck = quiet, isCompound = p.role == Role.MAIN || p.role == Role.ACCESSORY,
        )
    }

    private fun onLadder(ladder: Ladder, x: Double): Double = if (ladder.contains(x)) x else ladder.snap(x) ?: ladder.min ?: x

    private fun pctText(pct: Double) = (pct * 100).roundToInt().toString()

    // ── 무게 없는 종목 ───────────────────────────────────────────────

    private fun softConfidence(sessions: List<SessionEv>): Double {
        val n = sessions.takeLast(3).sumOf { it.weight * Strength.recency(it.date, today) }
        return n / (n + 1)
    }

    private fun nameOf(slug: String): String =
        input.exercises.values.firstOrNull { it.slug == slug }?.name ?: slug.replace('-', ' ')

    private fun swapHint(target: LoadProfile?, dir: SwapDirection?): SwapHint? {
        if (target == null || dir == null) return null
        return SwapHint(target.slug, input.exercises.values.firstOrNull { it.slug == target.slug }?.id, dir)
    }

    private fun allowedSteps(ladder: BwLadder) = input.catalog.bwSteps(ladder).filter { q ->
        input.blockedExerciseIds.isEmpty() || input.exercises.values.firstOrNull { it.slug == q.slug }?.id !in input.blockedExerciseIds
    }

    /** 단계 표에서 바로 아래·위 단계. 부상으로 막힌 동작은 건너뛴다. */
    private fun neighbors(p: LoadProfile): Pair<LoadProfile?, LoadProfile?> {
        val ladder = p.bwLadder ?: return null to null
        val rank = p.bwRank ?: return null to null
        val steps = allowedSteps(ladder)
        return steps.lastOrNull { it.bwRank!! < rank } to steps.firstOrNull { it.bwRank!! > rank }
    }

    private fun bodyweight(ref: ExerciseRef, p: LoadProfile): ExerciseRx {
        val (lo, hi) = Bodyweight.range(p.role)
        val sessions = ev.accepted(ref.id)
        val last = sessions.lastOrNull()
        val gap = last?.let { daysBetween(it.date, today) }
        val (easier, harder) = neighbors(p)
        var step = Bodyweight.reps(last, lo, hi, gap, easier != null, harder != null)
        // 맨몸 복합도 보호 대상에게 3~7회로 버티게 하지 않는다. 8회를 할 수 있는 쉬운 동작으로 바꾼다.
        if (step.target < Progression.COMPOUND_MIN_REPS && Rules.isCautiousAge(profile.age) &&
            (p.role == Role.MAIN || p.role == Role.ACCESSORY)) {
            step = BwStep(ReasonCode.TOO_HEAVY_DOWN, lo, prevReps = last?.reps,
                swap = easier?.let { SwapDirection.EASIER }, variant = if (easier == null) "bw_min" else "bw_down")
        }
        var swapTo = when (step.swap) { SwapDirection.EASIER -> easier; SwapDirection.HARDER -> harder; null -> null }
        // 처음인데 플랜의 동작이 시작 단계보다 높으면 시작 단계의 동작을 권한다.
        if (last == null && p.bwLadder != null && p.bwRank != null) {
            val steps = allowedSteps(p.bwLadder)
            // 같은 단계 계열에서 이미 해낸 단계가 있으면 거기서 잇는다(일반 푸시업 템포까지 마치고 다음 단계로 가면 무릎 푸시업을 다시 권하던 것).
            val achieved = achievedRank(p.bwLadder)
            val start = max(Bodyweight.startRank(profile, p.bwLadder, steps.maxOfOrNull { it.bwRank!! } ?: 1), achieved ?: 0)
            val startStep = steps.lastOrNull { it.bwRank!! <= start }
            if (startStep != null && startStep.bwRank!! < p.bwRank) {
                swapTo = startStep
                step = step.copy(swap = SwapDirection.EASIER, variant = "bw_down")
            }
        }
        return unweighted(ref, p, step, swapTo, lo, hi, seconds = false, sessions = sessions)
    }

    private fun timed(ref: ExerciseRef, p: LoadProfile, planned: PlanExercise?): ExerciseRx {
        if (p.role == Role.CARDIO) {
            // 유산소·스트레칭은 지금처럼 시간만 정한다(플랜에 저장된 값, 없으면 기본값).
            val seconds = (planned?.seconds ?: if (p.family == Family.MOBILITY) 30 else 600).coerceIn(10, Evidence.MAX_SECONDS)
            val reps = if (seconds <= 60) seconds else (seconds / 60).coerceIn(1, 60)
            return ExerciseRx(
                exerciseId = ref.id, slug = ref.slug, family = p.family, role = p.role,
                sets = (planned?.sets ?: 1).coerceIn(1, 5), targetReps = reps, repLo = reps, repHi = reps, targetSeconds = seconds,
                loadKg = null, loadUnit = LoadUnit.TIME, loadSteps = emptyList(), stepDownKg = null, stepUpKg = null,
                restSeconds = Rules.restSeconds(p.role, profile.level), warmups = emptyList(),
                reason = ReasonText.build(ReasonCode.USER_SET, mapOf("variant" to "plan_time"), locale),
                adjust = null, askFirstSet = false, confidence = 1.0,
            )
        }
        val sessions = ev.accepted(ref.id)
        val last = sessions.lastOrNull()
        val (easier, harder) = neighbors(p)
        val step = Bodyweight.hold(last, last?.let { daysBetween(it.date, today) }, easier != null, harder != null)
        val swapTo = when (step.swap) { SwapDirection.EASIER -> easier; SwapDirection.HARDER -> harder; null -> null }
        return unweighted(ref, p, step, swapTo, Bodyweight.HOLD_LO, Bodyweight.HOLD_HI, seconds = true, sessions = sessions)
    }

    /** 그 맨몸 단계 계열에서 해낸 가장 높은 단계. 범위 끝을 템포로 채운 동작은 그다음 단계까지 해낸 것으로 친다. */
    private fun achievedRank(bw: BwLadder): Int? = ev.sessions.keys.mapNotNull { id ->
        val q = ev.profileOf(id)?.takeIf { it.bwLadder == bw && it.bwRank != null } ?: return@mapNotNull null
        val ss = ev.accepted(id).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val (lo, hi) = Bodyweight.range(q.role)
        if (ss.none { it.reps >= lo }) return@mapNotNull null
        q.bwRank!! + (if (ss.any { it.reps >= hi && it.rx?.tempo == true }) 1 else 0)
    }.maxOrNull()

    private fun unweighted(ref: ExerciseRef, p: LoadProfile, step: BwStep, swapTo: LoadProfile?, lo: Int, hi: Int, seconds: Boolean, sessions: List<SessionEv>): ExerciseRx {
        val params = LinkedHashMap<String, String>()
        params["variant"] = step.variant
        params["target"] = step.target.toString()
        params["lo"] = lo.toString()
        params["hi"] = hi.toString()
        step.prevReps?.let { params["reps"] = it.toString() }
        step.weeks?.let { params["weeks"] = it.toString() }
        swapTo?.let { params["exercise"] = nameOf(it.slug) }
        return ExerciseRx(
            exerciseId = ref.id, slug = ref.slug, family = p.family, role = p.role,
            sets = Rules.sets(p.role, profile, input.context.sessionMinutes, ev.trustedSessionCount).coerceAtLeast(2),
            targetReps = step.target, repLo = min(lo, step.target), repHi = max(hi, step.target),
            targetSeconds = if (seconds) step.target else null,
            loadKg = null, loadUnit = p.loadUnit, loadSteps = emptyList(), stepDownKg = null, stepUpKg = null,
            restSeconds = Rules.restSeconds(p.role, profile.level), warmups = emptyList(),
            reason = ReasonText.build(step.code, params, locale),
            adjust = null, askFirstSet = sessions.isEmpty(), confidence = softConfidence(sessions),
            tempo = step.tempo, swap = swapHint(swapTo, step.swap),
            isCompound = p.role == Role.MAIN || p.role == Role.ACCESSORY,
        )
    }

    // ── 내 무게 ──────────────────────────────────────────────────────

    fun strengthViews(): List<StrengthView> = ev.sessions.keys.sorted().mapNotNull { id ->
        val p = ev.profileOf(id)?.takeIf { it.weighted } ?: return@mapNotNull null
        val all = ev.sessions[id].orEmpty()
        val real = all.filter { !it.workingWeight }
        val accepted = all.filter { !it.discarded }
        val lastDate = real.lastOrNull()?.date
        val latestReal = real.lastOrNull()
        val base = Progression.baseSession(accepted, Rules.repLo(p.role, profile), today)
        // 한 손 칸에 처방보다 훨씬 무겁게 직접 적은 기록(양손 합계일 수 있다)도 확인 대상이다. 처방은 그 무게를 존중하고(DESIGN 4.6), 묻기만 한다.
        val suspect = latestReal?.takeIf { (it.discard == Discard.PEER || it.discard == Discard.COPY || it in ev.unitSuspects) && base?.workingWeight != true }
            ?: all.lastOrNull()?.takeIf { base == null }
        if (suspect != null) {
            // 근거에서 뺀 기록을 그대로 보여 주고 확인을 받는다("한 손 기준이 맞나요?").
            return@mapNotNull StrengthView(id, suspect.loadKg, suspect.reps, p.loadUnit, StrengthSource.HISTORY, lastDate, true, r2(suspect.e1rm), 0.0, suspect.loadKg)
        }
        base ?: return@mapNotNull null
        StrengthView(
            exerciseId = id, loadKg = base.loadKg, reps = base.reps, loadUnit = p.loadUnit,
            source = if (base.workingWeight) StrengthSource.WORKING_WEIGHT else StrengthSource.HISTORY,
            lastPerformedAt = lastDate, isOutlier = false, // 계열 계산에서만 빠진 종목(기구마다 저항이 다른 머신 등)은 사용자에게 이상값으로 묻지 않는다
            e1rm = strength.ownE1rm(id)?.let { r2(it) }, confidence = strength.confidence(id),
            discardedLoadKg = all.lastOrNull { it.discarded }?.loadKg,
        )
    }

    companion object {
        /** 이 안에 그 종목을 했으면 [A] 지난번에서 한 걸음, 아니면 [B]. */
        const val RECENT_DAYS = 28L
        /** 같은 계열을 최근에 했다면 이 종목이 이만큼 오래돼도 올리는 걸음은 잇는다. */
        const val STALE_DAYS = 84L
        const val FINDING_SESSIONS = 6
        /** 이 기간 안에 이미 낸 감량 처방보다 더 낮추지 않는다(쉰 것으로 치지 않는 13일과 같다). */
        const val REISSUE_DAYS = 14L
        const val BELOW_LADDER_RATIO = 0.85
        /** 근력을 증명한 사람의 복합 계열 첫 처방 할인(16장 B3). */
        private const val COMPOUND_PROVEN_DISCOUNT = 0.10
        /** 고립 운동은 '쉬워요' 증량 상한을 표 무게의 25% 위까지 둔다(16장 B2). */
        private const val ISOLATION_CATCHUP = 1.25
        /** 계열과 상관없이 그 종목 자체의 공백으로 감량하는 기준(일) */
        const val OWN_GAP_DAYS = 168L
        /** 첫 처방은 이미 계산값보다 36% 가볍게 낸 값이라, 가장 가벼운 칸이 무겁다는 판정은 조금 더 너그럽게 한다(계산값의 약 51% 미만). */
        const val COLD_BELOW_LADDER_RATIO = 0.80
        /** 근거 없는 첫 처방을 계산값에서 더 낮추는 비율(13장 5-2). */
        const val BLIND_DISCOUNT = 0.36
        /** 같은 계열 기록에서 환산한 첫 처방을 더 낮추는 비율(환산 비율은 종목·기구마다 ±20% 빗나간다). */
        const val TRANSFER_DISCOUNT = 0.10
        /** 같은 부위 다른 계열에서 수준을 증명한 사람의 첫 처방 할인. 계열이 다르니 환산(10%)보다 넉넉히 둔다(더 풀어 본 조합은 대상 처방의 10% 초과가 0.5% 선을 넘었다). */
        const val PROVEN_DISCOUNT = 0.20
        /** 머신(STACK)의 첫 처방 기본 할인(BLIND_DISCOUNT)은 이 몫만 쓴다(13장 7-3). */
        const val MACHINE_DISCOUNT_SHARE = 0.75
        /** 자기 신고 수준을 첫 처방에 반영하는 정도(1 = 표 그대로, 0 = 초보와 같게). */
        const val LEVEL_TRUST = 0.42
        /** 무게를 찾는 중 첫 세트가 쉬웠을 때 그 자리에서 올리는 비율. */
        const val FIRST_SET_FINDING_RATIO = 1.35
        const val FIRST_SET_MAX_RATIO = 1.5
        /** 손에 드는 무게: 한 칸이 두 배일 수 있어(1 → 2kg) 첫 세트 칩을 제한한다. */
        private val SMALL_STEP_LADDERS = setOf(LadderKind.DUMBBELL, LadderKind.KETTLEBELL)
        /** 한 칸이 1.5배를 넘는 것은 이 무게 이하다(1 → 2kg). */
        private const val SMALL_LOAD_KG = 2.0
        private val EXPLAINED_DROPS = setOf(ReasonCode.RETURN_AFTER_BREAK, ReasonCode.TOO_HEAVY_DOWN, ReasonCode.STALL_RESET, ReasonCode.USER_SET)
    }
}
