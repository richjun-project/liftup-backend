package com.richjun.liftupai.domain.reco3.engine

import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.min

/** 세션 하나를 플랜의 어느 Day 로 쳤는지. */
internal class DayDone(val dayNumber: Int, val date: LocalDate, val sessionId: Long)

/** 건너뛴 Day 보충 계획. */
internal class CatchUpPlan(val exerciseId: Long, val type: String, val weeks: Int, val removeExerciseId: Long?)

/**
 * Day 회전(DESIGN 3.2): 달력이 아니라 줄 서기.
 * - "했다" = 그 Day 처방 세트의 절반 이상(또는 6세트 이상)을 믿을 수 있게 완료. 완료 버튼은 상관없다.
 * - 다음 Day = 마지막으로 한 Day 의 다음 번호. 주가 바뀌어도 이어 간다.
 */
internal object Rotation {
    const val DONE_SETS = 6
    const val CATCH_UP_DAYS = 14L
    const val CATCH_UP_OTHER_SESSIONS = 3
    const val DISMISS_BLOCK_DAYS = 28L

    /** 종목이 하나도 남지 않은 Day(종목 삭제)는 줄에서 뺀다 — 끝낼 수 없어 계속 첫 추천이 되던 것. */
    private fun days(plan: PlanSnapshot) = plan.days.sortedBy { it.dayNumber }.let { all -> all.filter { it.exercises.isNotEmpty() }.ifEmpty { all } }

    private fun doneThreshold(day: PlanDay, issued: Int?): Int {
        val planned = issued?.takeIf { it > 0 } ?: day.exercises.sumOf { it.sets ?: 3 }
        return min(DONE_SETS, ceil(planned / 2.0).toInt()).coerceAtLeast(1)
    }

    /** 세션에 Day 번호가 없으면 종목이 가장 많이 겹치는 Day 로 판정한다(2.7). */
    private fun dayOf(info: SessionInfo, plan: PlanSnapshot): PlanDay? {
        val all = days(plan)
        info.planDayNumber?.let { n -> all.firstOrNull { it.dayNumber == n }?.let { return it } }
        return all.map { d -> d to d.exercises.count { it.exerciseId in info.setsByExercise } }
            .filter { it.second > 0 }
            .maxWithOrNull(compareBy<Pair<PlanDay, Int>> { it.second }.thenByDescending { it.first.dayNumber })?.first
    }

    /** '한' 세션들(날짜순). 플랜과 겹치지 않는 세션은 빠진다. */
    fun done(ev: Evidence, plan: PlanSnapshot): List<DayDone> = ev.rotationInfos.mapNotNull { info ->
        val day = dayOf(info, plan) ?: return@mapNotNull null
        val issued = ev.input.prescribedDaySets[info.sessionId]?.takeIf { info.planDayNumber == day.dayNumber }
        if (info.totalSets >= doneThreshold(day, issued)) DayDone(day.dayNumber, info.date, info.sessionId) else null
    }

    /** 그 Day 의 주력 계열(코어·유산소 제외). */
    private fun mainFamilies(day: PlanDay, ev: Evidence): Set<Family> = day.exercises.mapNotNull { ev.profileOf(it.exerciseId) }
        .filter { it.family.strength && it.family != Family.CORE && (it.role == Role.MAIN || it.role == Role.ACCESSORY) }
        .map { it.family }.toSet()

    /** 그 Day 주력 계열의 절반 이상을 [asOf] 기준 48시간 안(그 전날·그날)에 했는가. */
    private fun worked48h(day: PlanDay, ev: Evidence, asOf: LocalDate): Boolean {
        val fams = mainFamilies(day, ev)
        if (fams.isEmpty()) return false
        val recent = fams.count { f -> ev.familyLastTrained(f)?.let { daysBetween(it, asOf) <= 1 } == true }
        return recent * 2 >= fams.size
    }

    fun next(ev: Evidence, locale: String): DayChoice {
        val plan = ev.input.plan
        val all = plan?.let { days(it) }.orEmpty()
        if (plan == null || all.isEmpty()) return DayChoice(null, ReasonText.day(DayReasonCode.NO_PLAN, locale))
        val last = done(ev, plan).lastOrNull()
            ?: return DayChoice(all.first().dayNumber, ReasonText.day(DayReasonCode.FIRST_DAY, locale, day = all.first().name))
        val idx = all.indexOfFirst { it.dayNumber == last.dayNumber }
        val lastDay = all[idx]
        val queued = all[(idx + 1) % all.size]
        // 오늘 운동을 이미 했으면 다음 Day 는 빨라야 내일 한다 → 회복은 내일 기준으로 본다(12-23 524: 어제 등·이두를 해
        // 오늘 저녁 홈이 Day 4 를 건너뛰고 Day 5 를 보였다 — 완료 메시지는 "다음은 Day 4", 내일이면 이미 48시간이 지난다)
        val asOf = if (!last.date.isBefore(ev.today)) ev.today.plusDays(1) else ev.today
        if (all.size >= 3 && worked48h(queued, ev, asOf)) {
            val after = all[(idx + 2) % all.size]
            if (after.dayNumber != queued.dayNumber && !worked48h(after, ev, asOf)) {
                return DayChoice(
                    after.dayNumber, ReasonText.day(DayReasonCode.RECOVERY_48H, locale, day = after.name, other = queued.name),
                    alternativeDayNumber = queued.dayNumber, lastDoneDayNumber = last.dayNumber, lastDoneDate = last.date,
                )
            }
        }
        return DayChoice(
            queued.dayNumber, ReasonText.day(DayReasonCode.NEXT_IN_ROTATION, locale, day = queued.name, other = lastDay.name),
            lastDoneDayNumber = last.dayNumber, lastDoneDate = last.date,
        )
    }

    private fun typeOf(day: PlanDay): String? = day.workoutType?.trim()?.uppercase()?.takeIf { it.isNotEmpty() && !it.contains("FULL") }

    /**
     * 건너뛴 Day 보충(3.2-5). 어떤 Day 유형이 14일 넘게 0회이고 그 사이 다른 세션이 3회 이상이면,
     * 그 유형의 주력 종목 1개(2세트)를 맨 앞에 넣고 가장 가치가 낮은 고립 종목 1개를 뺀다.
     * 오늘 뺐으면 다시 넣지 않고, 4주 안에 두 번 뺐으면 4주간 넣지 않는다.
     */
    fun catchUp(ev: Evidence, today: PlanDay): CatchUpPlan? {
        val plan = ev.input.plan ?: return null
        val now = ev.today
        val dismissals = ev.input.catchUpDismissals.filter { !it.date.isAfter(now) }
        if (dismissals.any { it.date == now }) return null
        if (dismissals.count { daysBetween(it.date, now) < DISMISS_BLOCK_DAYS } >= 2) return null

        val todayType = typeOf(today)
        val byNumber = days(plan).associateBy { it.dayNumber }
        val doneList = done(ev, plan)
        val todayIds = today.exercises.map { it.exerciseId }.toSet()
        val todayFamilies = today.exercises.mapNotNull { ev.profileOf(it.exerciseId)?.family }.toSet()

        class Cand(val type: String, val last: LocalDate?, val staleDays: Long, val exerciseId: Long)

        val blocked = ev.input.blockedExerciseIds
        val cands = days(plan).mapNotNull { typeOf(it) }.distinct().filter { it != todayType }.sorted().mapNotNull { type ->
            val ofType = doneList.filter { byNumber[it.dayNumber]?.let(::typeOf) == type }
            val last = ofType.maxOfOrNull { it.date }
            val others = doneList.filter { byNumber[it.dayNumber]?.let(::typeOf) != type && (last == null || it.date.isAfter(last)) }
            if (others.size < CATCH_UP_OTHER_SESSIONS) return@mapNotNull null
            val since = last ?: others.minOf { it.date }
            if (daysBetween(since, now) <= CATCH_UP_DAYS) return@mapNotNull null
            // 그 유형의 주력 종목(없으면 보조 복합) 중 오늘 Day 에 없는 계열. 부상으로 막힌 종목은 넣지 않는다(무릎 부상에 스쿼트 보충).
            val pool = days(plan).filter { typeOf(it) == type }.flatMap { d -> d.exercises.sortedBy { it.order } }
                .mapNotNull { pe -> ev.profileOf(pe.exerciseId)?.let { pe.exerciseId to it } }
                .filter { (id, p) -> id !in todayIds && id !in blocked && p.family.strength && p.family != Family.CORE && p.family !in todayFamilies && p.loadUnit != LoadUnit.TIME }
            val pick = pool.firstOrNull { it.second.role == Role.MAIN } ?: pool.firstOrNull { it.second.role == Role.ACCESSORY } ?: return@mapNotNull null
            // 그 계열을 그 사이에 했으면(어제 보충으로 스쿼트를 했다) 그날부터 센다 — 다음 날 같은 보충이 또 들어가던 것.
            val trained = ev.familyLastTrained(pick.second.family)
            val from = if (trained != null && trained.isAfter(since)) trained else since
            val stale = daysBetween(from, now)
            if (stale <= CATCH_UP_DAYS) return@mapNotNull null
            Cand(type, last, stale, pick.first)
        }
        val c = cands.maxWithOrNull(compareBy<Cand> { it.staleDays }.thenByDescending { it.type }) ?: return null

        // 뺄 종목: 맨 뒤의 고립 종목, 없으면 맨 뒤의 코어. 종목이 3개 미만이면 빼지 않는다.
        val ordered = today.exercises.sortedBy { it.order }
        val remove = if (ordered.size < 3) null else
            ordered.lastOrNull { ev.profileOf(it.exerciseId)?.role == Role.ISOLATION }
                ?: ordered.lastOrNull { ev.profileOf(it.exerciseId)?.role == Role.CORE }
        return CatchUpPlan(c.exerciseId, c.type, Break.weeks(c.staleDays), remove?.exerciseId)
    }
}
