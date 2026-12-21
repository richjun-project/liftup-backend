package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.workout.service.new.RecoRules
import com.richjun.liftupai.domain.workout.service.new.SessionFit

import com.richjun.liftupai.domain.user.entity.ExperienceLevel
import com.richjun.liftupai.domain.workout.entity.Exercise
import com.richjun.liftupai.domain.workout.entity.ExerciseCategory
import com.richjun.liftupai.domain.workout.entity.RecommendationTier
import kotlin.math.roundToInt

/**
 * 템플릿을 한 사람에게 맞게 고쳐 쓰는 순수 로직 (DB·Spring 비의존).
 *
 *  1) 부상 부위를 건드리거나 보유 장비로 못 하는 종목, 이 사람에게 맞지 않는 종목(철봉 필요·너무 어려운 동작)을 뺀다
 *  2) 빠져서 하루가 헐거워지면 안전한 운동으로 다시 채운다 (한 번 쓴 운동은 플랜 전체에서 다시 안 쓴다)
 *  3) 집중 부위(하체·둔근·팔 …)가 주간 볼륨에서 모자라면 해당 부위 운동을 끼워 넣는다
 *  4) 집/부상 사용자의 플랜은 같은 운동이 주 2회를 넘지 않게 다양화한다
 *  5) 하루의 첫 운동은 그날의 대표 복합운동으로
 *  6) 초보·고령·미성년의 처방을 보수적으로 (주력 복합 3세트 이하·8회 이상, 연령별 세트 상한)
 *  7) 저장된 세션 시간의 85~110% 에 들어오게 세트·휴식을 맞추고, 모자라면 종목을 더한다 / 넘치면 덜 중요한 종목부터 뺀다
 *
 * UserPlanService.applyTemplate(실제 플랜 생성)과 TemplateRecommendationEngine(추천 점수 시뮬레이션)이
 * 같은 규칙을 쓰도록 한곳에 모았다. 추천기가 "이 템플릿은 이 사람에게 몇 %가 살아남나"를 재는 기준이 곧 실제 적용 결과다.
 */
class TemplatePlanAdapter(
    /** 카테고리별 플랜 후보 운동(인기도 내림차순) */
    private val poolByCategory: (ExerciseCategory) -> List<Exercise>,
    /** 부상 제한 여부 */
    private val isRestricted: (Exercise) -> Boolean,
) {

    data class SourceExercise(
        val exercise: Exercise,
        val sets: Int,
        val minReps: Int,
        val maxReps: Int,
        val restSeconds: Int,
        val isCompound: Boolean,
        val targetRPE: Double,
        val notes: String? = null,
    )

    data class SourceDay(val dayNumber: Int, val workoutType: String, val exercises: List<SourceExercise>)

    /** BALANCE: 등 위쪽 운동이 없거나 밀기에 비해 모자라 [balanceUpperBack] 이 넣은 운동 */
    enum class Origin { TEMPLATE, REFILL, FOCUS, BALANCE }

    data class PlannedExercise(val source: SourceExercise, val origin: Origin) {
        val exercise: Exercise get() = source.exercise
    }

    data class AdaptedDay(
        val dayNumber: Int,
        val workoutType: String,
        val exercises: List<PlannedExercise>,
        val skippedForInjury: Int,
        val skippedForEquipment: Int,
        val skippedForSuitability: Int = 0,
    ) {
        /** 이 하루의 추정 시간(분) — 세션 시간 맞춤에 쓴 것과 같은 식 */
        fun estimatedMinutes(): Int = SessionFit.minutes(exercises.map { slotOf(it.source, null, null, false) })
    }

    data class Context(
        /** Equipment enum 이름(BARBELL 등). 비어 있으면 제한 없음 */
        val allowedEquipment: Set<String> = emptySet(),
        val injuries: Set<String> = emptySet(),
        val focus: List<FocusArea> = emptyList(),
        /** 채워 넣는 운동의 난이도 상한(1-100). null 이면 제한 없음 */
        val maxDifficulty: Int? = null,
        /** 저장된 회당 운동 시간(분). null 이면 시간 맞춤을 하지 않는다 */
        val sessionMinutes: Int? = null,
        /** 이 사람이 실제로 할 수 있는 운동인가(철봉·난이도). 기본은 전부 허용 */
        val suitable: (Exercise) -> Boolean = { true },
        /** 경험 수준. null 이면 처방 보정을 하지 않는다 */
        val level: ExperienceLevel? = null,
        val age: Int? = null,
        /** 한 운동이 주에 이 횟수를 넘지 않게 다양화한다. null 이면 제한 없음(헬스장 템플릿은 같은 운동을 반복하는 게 정상) */
        val repeatCap: Int? = null,
    ) {
        internal val beginner: Boolean get() = level != null && RecoRules.isBeginnerBand(level)
    }

    fun adapt(days: List<SourceDay>, ctx: Context): List<AdaptedDay> {
        // 1단계: 부상·장비·적합성으로 못 하는 종목을 뺀다
        class Filtered(val day: SourceDay, val kept: MutableList<PlannedExercise>, var injury: Int, var equipment: Int, var suitability: Int)
        val filtered = days.map { day ->
            val f = Filtered(day, mutableListOf(), 0, 0, 0)
            for (src in day.exercises) {
                // 부상 부위를 건드리는 종목은 플랜에 넣지 않는다.
                //
                // 2026-08-26 실사용 사고: 무릎 수술을 신고한 사용자의 템플릿 플랜에 하체 운동 6개가 그대로 들어갔다.
                if (ctx.injuries.isNotEmpty() && isRestricted(src.exercise)) {
                    f.injury++
                    continue
                }
                // 보유 장비로 못 하는 종목도 넣지 않는다(덤벨만 있는 사용자에게 바벨 벤치 — 2026-09-16 운영 검증).
                if (!equipmentAllowed(src.exercise, ctx.allowedEquipment)) {
                    f.equipment++
                    continue
                }
                // 철봉이 없는 사람에게 풀업, 초보에게 데드리프트 변형·고급 동작은 넣지 않는다 (template apply 에 이 규칙이 없었다)
                if (!ctx.suitable(src.exercise)) {
                    f.suitability++
                    continue
                }
                f.kept += PlannedExercise(src, Origin.TEMPLATE)
            }
            f
        }

        // 2단계: 빠져서 헐거워진 날을 안전한 운동으로 다시 채운다.
        // 2026-09-15 실사용: 무릎·고관절·허리 부상 사용자의 diet_circuit 플랜이 하루 2·3·4개로 줄었다.
        // 재구성으로 넣은 운동은 플랜 전체에서 한 번만(운영 계정 123: 3일 모두 같은 3개가 들어갔다).
        // 다른 날에 이미 남아 있는 템플릿 운동도 피한다(허리 부상 사용자 플랜에 같은 데드리프트 변형이 두 날 들어갔다).
        val planKept = filtered.flatMap { f -> f.kept.map { it.exercise.id } }.toSet()
        val refillUsedAcrossPlan = mutableSetOf<Long>()
        val adapted = filtered.map { f ->
            val removed = f.day.exercises.size - f.kept.size
            if (removed > 0 && f.kept.size < TARGET_EXERCISES_PER_DAY) {
                val needed = TARGET_EXERCISES_PER_DAY - f.kept.size
                val dayKept = f.kept.map { it.exercise.id }.toSet()
                val dayPatterns = f.kept.mapNotNull { it.exercise.movementPattern }
                var refill = emptyList<Exercise>()
                fun pick(exclude: Set<Long>, maxDifficulty: Int?, allowOffDay: Boolean) {
                    if (refill.size >= needed) return
                    refill = refill + pickRefill(
                        workoutType = f.day.workoutType, injuries = ctx.injuries, exclude = exclude + refill.map { it.id },
                        needed = needed - refill.size, allowedEquipment = ctx.allowedEquipment, maxDifficulty = maxDifficulty,
                        suitable = ctx.suitable, avoidPatterns = dayPatterns + refill.mapNotNull { it.movementPattern },
                        allowOffDay = allowOffDay,
                    )
                }
                // 같은 사다리를 그날의 부위로 먼저 끝까지 오른 뒤에야 다른 부위로 — 난이도 상한 밖·다른 날과 겹치는 하체 종목이
                // 하체 날의 푸시업보다 낫다(2026-12-21: 고관절 부상 맨몸 초보의 '하체' 날이 클로즈그립 푸시업으로 시작했다)
                for (allowOffDay in listOf(false, true)) {
                    pick(planKept + refillUsedAcrossPlan, ctx.maxDifficulty, allowOffDay)
                    // 난이도 상한(초보 40)에 맞는 후보가 없는 부위(맨몸 등운동 0개)는 "맞는 운동" 규칙만 지키고 채운다
                    if (ctx.maxDifficulty != null) pick(planKept + refillUsedAcrossPlan, null, allowOffDay)
                    // 후보가 모자라는 좁은 장비(맨몸뿐 등)에서는 다른 날과 겹치더라도 하루를 채운다
                    pick(dayKept + refillUsedAcrossPlan, null, allowOffDay)
                }
                refillUsedAcrossPlan += refill.map { it.id }
                refill.forEach { f.kept += PlannedExercise(refillSource(it), Origin.REFILL) }
            }
            AdaptedDay(f.day.dayNumber, f.day.workoutType, f.kept.toList(), f.injury, f.equipment, f.suitability)
        }
        val focused = if (ctx.focus.isEmpty()) adapted else addFocusVolume(adapted, ctx)
        val varied = balanceUpperBack(diversify(focused, ctx), ctx)
        val ordered = varied.map { it.copy(exercises = leadWithBestCompound(it.exercises)) }
        val finished = finishDays(ordered, ctx)
        // 시간 맞춤이 집중 부위 운동을 잘라 냈을 수 있다 — 모자라면 다시 채우고 한 번 더 맞춘다 (집중 볼륨은 시간 맞춤 뒤에도 지켜져야 한다)
        if (ctx.focus.isEmpty() || ctx.sessionMinutes == null) return rebalanceAfterFit(finished, ctx)
        val refocused = addFocusVolume(finished, ctx)
        return rebalanceAfterFit(
            if (refocused == finished) finished
            else finishDays(refocused.map { it.copy(exercises = leadWithBestCompound(it.exercises)) }, ctx),
            ctx,
        )
    }

    /**
     * 부상 부위를 피하는 대체 운동. 그날의 부위(라운드로빈, 인기순)를 먼저, 바닥나면 다른 부위.
     * 카탈로그에 후보가 없으면 빈 목록(그날은 있는 만큼만 간다).
     * @param avoidPatterns 이미 하루에 있는 동작 패턴(같은 패턴이 두 번이면 두 번 넣는다) — 후보가 충분하면 겹치지 않게 뒤로 미룬다(푸시업만 3개 같은 쏠림 방지)
     */
    fun pickRefill(
        workoutType: String,
        injuries: Set<String>,
        exclude: Set<Long>,
        needed: Int,
        allowedEquipment: Set<String> = emptySet(),
        maxDifficulty: Int? = null,
        suitable: (Exercise) -> Boolean = { true },
        avoidPatterns: Collection<String> = emptyList(),
        allowOffDay: Boolean = true,
    ): List<Exercise> {
        if (needed <= 0) return emptyList()
        // 그날의 부위가 먼저, 다른 부위는 마지막 수단 — 부상·장비로 그날의 부위 후보가 바닥난 긴 세션이 반쯤 빈 채 나가지 않게.
        // 2026-12-21: 예전엔 다른 부위까지 한 라운드로빈에 섞여, 무릎 부상 헬스장 초보의 '하체' 날이 랫풀다운으로 시작하고
        // 덤벨 벤치·푸시업이 들어갔다(실제 카탈로그 × 전 템플릿 × 부상 6종: 분할 날 1,836개 중 1,136개, 채운 종목의 36%가 다른 부위).
        // 무릎·허리 부상자도 힙쓰러스트·글루트 브리지·내전근·외전근·코어로 하체 날을 채울 수 있다.
        val own = refillCategoriesFor(workoutType).distinct()
        val off = FALLBACK_CATEGORIES.filter { it !in own }
        val picked = mutableListOf<Exercise>()
        val seen = exclude.toMutableSet()
        // 하루 안의 동작 패턴 수
        val patternCount = avoidPatterns.groupingBy { it }.eachCount().toMutableMap()
        fun count(ex: Exercise) = ex.movementPattern?.let { patternCount[it] } ?: 0
        // 카테고리별 후보 큐를 만들고 라운드로빈으로 뽑는다 — 한 부위(가슴)만 몰리지 않게
        fun roundRobin(categories: List<ExerciseCategory>, accept: (Exercise) -> Boolean) {
            if (categories.isEmpty() || picked.size >= needed) return
            val its = categories.map { category ->
                poolByCategory(category).filter { ex ->
                    ex.id !in seen && equipmentAllowed(ex, allowedEquipment) &&
                        (maxDifficulty == null || ex.difficulty <= maxDifficulty) &&
                        suitable(ex) &&
                        (injuries.isEmpty() || !isRestricted(ex))
                }.iterator()
            }
            var progressed = true
            while (picked.size < needed && progressed) {
                progressed = false
                for (q in its) {
                    if (picked.size >= needed) break
                    while (q.hasNext()) {
                        val ex = q.next()
                        if (ex.id in seen || !accept(ex)) continue
                        seen += ex.id; picked += ex; progressed = true
                        ex.movementPattern?.let { patternCount[it] = (patternCount[it] ?: 0) + 1 }
                        break
                    }
                }
            }
        }
        // 1) 그날 부위·새 동작 패턴 2) 그날 부위·같은 패턴 2개까지(맨몸 상체 날의 푸시업 변형 등)
        // 3) 다른 부위·새 패턴 — 어느 날에나 어울리는 코어 먼저(상체 날에 글루트 브리지보다 플랭크) 4) 모자라면 무엇이든
        roundRobin(own) { count(it) == 0 }
        roundRobin(own) { count(it) < 2 }
        if (!allowOffDay) return picked
        val (neutral, rest) = off.partition { it == ExerciseCategory.CORE }
        roundRobin(neutral) { count(it) == 0 }
        roundRobin(rest) { count(it) == 0 }
        roundRobin(own + off) { true }
        return picked
    }

    // ── 집중 부위 볼륨 ─────────────────────────────────────────────

    /**
     * 집중 부위의 주간 운동 수가 목표에 못 미치면 그 부위 운동을 끼워 넣는다.
     * - 그 부위를 하기에 어색하지 않은 날에만, 해당 부위 운동이 가장 적은 날부터
     * - 하루 운동 수는 늘리지 않고 보조 종목(비복합 중 인기 낮은 것)과 바꾼다. 바꿀 게 없으면 하루 [MAX_EXERCISES_PER_DAY]개까지 추가
     * - 부상·장비·난이도·적합성 필터를 그대로 통과한 운동만
     */
    private fun addFocusVolume(days: List<AdaptedDay>, ctx: Context): List<AdaptedDay> {
        val mutable = days.map { it.dayNumber to it.exercises.toMutableList() }.toMap(LinkedHashMap())
        val usedInPlan = days.flatMap { d -> d.exercises.map { it.exercise.id } }.toMutableSet()
        val patternsUsed = days.flatMap { d -> d.exercises.map { it.exercise.movementPattern } }.toMutableList()
        val allFocus = ctx.focus.toSet()
        val target = focusTargetPerWeek(days.size)

        for (area in ctx.focus) {
            var current = mutable.values.sumOf { list -> list.count { area.hits(it.exercise) } }
            val pool = focusPool(area, ctx)
            var guard = 0
            while (current < target && guard++ < 12) {
                // 이 부위가 가장 적은 날(어색하지 않은 날 중)
                val dayCandidates = days.filter { area.fitsDay(it.workoutType) }
                    .sortedWith(compareBy({ d -> mutable[d.dayNumber]!!.count { area.hits(it.exercise) } }, { it.dayNumber }))
                var placed = false
                for (day in dayCandidates) {
                    val list = mutable[day.dayNumber]!!
                    val inDay = list.map { it.exercise.id }.toSet()
                    val pick = chooseFocusExercise(pool, area, day.workoutType, inDay, usedInPlan, patternsUsed) ?: continue
                    val swapIdx = swappableIndex(list, allFocus) { a ->
                        // 다른 집중 부위가 목표를 넘겨 갖고 있으면 그 부위의 보조 종목은 바꿔도 된다
                        a != area && mutable.values.sumOf { l -> l.count { a.hits(it.exercise) } } > target
                    }
                    val planned = PlannedExercise(focusSource(pick), Origin.FOCUS)
                    if (swapIdx != null) {
                        list[swapIdx] = planned
                    } else if (list.size < MAX_EXERCISES_PER_DAY) {
                        list += planned
                    } else {
                        // 하루가 가득 차 있고 바꿀 보조 종목도 없으면, 채워 넣은(REFILL) 종목 중 집중 부위가 아닌 것 하나를 바꾼다 — 템플릿 본래 종목은 건드리지 않는다
                        val refillIdx = list.withIndex()
                            .filter { (i, p) -> i > 0 && p.origin == Origin.REFILL && allFocus.none { it.hits(p.exercise) } }
                            .minByOrNull { (_, p) -> p.exercise.popularity }?.index ?: continue
                        list[refillIdx] = planned
                    }
                    usedInPlan += pick.id
                    patternsUsed += pick.movementPattern
                    current++
                    placed = true
                    break
                }
                if (!placed) break
            }
        }
        return days.map { it.copy(exercises = mutable[it.dayNumber]!!.toList()) }
    }

    private fun focusPool(area: FocusArea, ctx: Context): List<Exercise> =
        area.candidateCategories().flatMap { poolByCategory(it) }
            .filter { ex ->
                area.hits(ex) && equipmentAllowed(ex, ctx.allowedEquipment) &&
                    ctx.suitable(ex) &&
                    (ctx.injuries.isEmpty() || !isRestricted(ex))
            }
            // 난이도 상한(초보 40) 안의 운동을 먼저, 모자라면 상한 밖(적합성은 통과)도 쓴다 — 카탈로그 난이도는 초보 기준으로 믿기 어렵다
            // (바벨 로우 등이 상한 밖이라 등 집중 목표 초보에게 등 운동이 하나도 안 들어갔다). 그다음 티어 → 인기도, 같으면 id 로 고정(재현성)
            .sortedWith(compareBy<Exercise>({ if (ctx.maxDifficulty != null && it.difficulty > ctx.maxDifficulty) 1 else 0 }, { tierRank(it.recommendationTier) }, { -it.popularity }, { it.id }))

    /** 새 패턴 우선(스쿼트만 3개 같은 쏠림 방지), 플랜에 아직 없는 운동 우선, 같은 날 중복 금지 */
    private fun chooseFocusExercise(
        pool: List<Exercise>,
        area: FocusArea,
        workoutType: String,
        inDay: Set<Long>,
        usedInPlan: Set<Long>,
        patternsUsed: List<String?>,
    ): Exercise? {
        val fit = pool.filter { it.id !in inDay && area.fitsExerciseOnDay(it, workoutType) }
        return fit.firstOrNull { it.id !in usedInPlan && it.movementPattern !in patternsUsed }
            ?: fit.firstOrNull { it.id !in usedInPlan }
            ?: fit.firstOrNull()
    }

    /**
     * 바꿔도 되는 보조 종목: 복합이 아니고, 집중 부위가 아니거나 (집중 부위여도 그 부위가 [surplus]) 인 것 중 인기도가 가장 낮은 것.
     * 상체 위주 4개 부위를 집중하는 사용자처럼 모든 보조 종목이 집중 부위일 때도 모자란 부위를 채울 수 있게 한다.
     */
    private fun swappableIndex(list: List<PlannedExercise>, focus: Set<FocusArea>, surplus: (FocusArea) -> Boolean): Int? =
        list.withIndex()
            .filter { (_, p) ->
                !p.source.isCompound && p.origin != Origin.FOCUS && p.origin != Origin.BALANCE &&
                    focus.filter { it.hits(p.exercise) }.all(surplus)
            }
            .minByOrNull { (_, p) -> p.exercise.popularity }
            ?.index


    private fun focusSource(ex: Exercise): SourceExercise {
        val compound = RecoRules.isCompound(ex)
        val core = ex.category == ExerciseCategory.CORE
        return SourceExercise(
            exercise = ex, sets = 3,
            minReps = if (core) 12 else 10, maxReps = if (core) 20 else 15,
            restSeconds = if (compound) 75 else 60, isCompound = compound, targetRPE = 7.0,
        )
    }

    private fun refillSource(ex: Exercise): SourceExercise {
        val compound = RecoRules.isCompound(ex)
        val core = ex.category == ExerciseCategory.CORE
        return SourceExercise(
            exercise = ex, sets = 3, minReps = if (core) 12 else 10, maxReps = if (core) 20 else 15,
            restSeconds = if (compound) 75 else 60, isCompound = compound, targetRPE = 7.0,
        )
    }

    private fun tierRank(t: RecommendationTier) = when (t) {
        RecommendationTier.ESSENTIAL -> 0
        RecommendationTier.STANDARD -> 1
        else -> 2
    }

    // ── 등 위쪽 균형 (플랜 불변 조건) ─────────────────────────────────────

    /**
     * 전신·상체·당기기 날에 등 위쪽 운동이 하나도 없거나, 주간 밀기 운동이 등 위쪽의 2배를 넘으면 등 위쪽 운동을 더한다.
     * 2026-11-14: 초보 맨몸 템플릿은 3일 내내 푸시업이고 등 운동이 0이었고(맨몸 페르소나 대부분이 이 템플릿),
     * 헬스장 템플릿도 일부 사람에게는 밀기 9 : 등 3 이 됐다. 템플릿마다 고치는 대신 적용 단계에서 [PlanInvariants] 를 지킨다.
     * 진짜 당기기(로우·풀업)를 할 도구가 있으면 그것을, 없으면 맨몸 등 위쪽 운동(슈퍼맨 풀·Y 레이즈)을 쓴다. 후보가 없으면 그대로 둔다.
     */
    /** 이 사람이 할 수 있는 등 위쪽 운동(장비·필요 도구·수준·부상 통과) */
    private fun upperBackPool(ctx: Context): List<Exercise> =
        listOf(ExerciseCategory.BACK, ExerciseCategory.SHOULDERS, ExerciseCategory.CORE)
            .flatMap { poolByCategory(it) }
            .filter { ex ->
                PlanInvariants.isUpperBack(ex) && equipmentAllowed(ex, ctx.allowedEquipment) && ctx.suitable(ex) &&
                    (ctx.injuries.isEmpty() || !isRestricted(ex))
            }
            .distinctBy { it.id }

    /** 등 위쪽 후보 하나: 플랜에서 덜 쓴 것 → (도구가 있으면) 진짜 당기기 → 난이도 상한 안 → 티어 → 인기. 주간 반복 상한은 넘기지 않는다. */
    private fun chooseUpperBack(pool: List<Exercise>, inDay: Set<Long>, used: List<Long>, ctx: Context, realPullOnly: Boolean = false): Exercise? {
        val preferRealPull = PlanInvariants.canDoRealPull(ctx.allowedEquipment) && pool.any(PlanInvariants::isRealPull)
        val cap = ctx.repeatCap ?: Int.MAX_VALUE
        return pool.filter { it.id !in inDay && used.count { id -> id == it.id } < cap && (!realPullOnly || PlanInvariants.isRealPull(it)) }
            .minWithOrNull(compareBy<Exercise>(
                { used.count { id -> id == it.id } },
                { if (preferRealPull && !PlanInvariants.isRealPull(it)) 1 else 0 },
                { if (ctx.maxDifficulty != null && it.difficulty > ctx.maxDifficulty) 1 else 0 },
                { tierRank(it.recommendationTier) }, { -it.popularity }, { it.id },
            ))
    }

    private fun balanceUpperBack(days: List<AdaptedDay>, ctx: Context): List<AdaptedDay> {
        val pool = upperBackPool(ctx)
        if (pool.isEmpty()) return days
        val mutable = days.map { it.exercises.toMutableList() }
        val used = days.flatMap { d -> d.exercises.map { it.exercise.id } }.toMutableList()

        fun add(dayIdx: Int, realPullOnly: Boolean = false): Boolean {
            val pick = chooseUpperBack(pool, mutable[dayIdx].map { it.exercise.id }.toSet(), used, ctx, realPullOnly) ?: return false
            mutable[dayIdx] += PlannedExercise(refillSource(pick), Origin.BALANCE)
            used += pick.id
            return true
        }

        // 1) 등 운동이 필요한 날에 하나씩
        days.forEachIndexed { i, d ->
            if (d.workoutType.uppercase() in PlanInvariants.BACK_DAY_TYPES && mutable[i].isNotEmpty() &&
                mutable[i].none { PlanInvariants.isUpperBack(it.exercise) }) add(i)
        }
        // 1b) 상체·당기기 날에는 도구가 있으면 진짜 당기기(로우·풀업·풀다운) — 페이스 풀·리어 델트만 있는 상체 날 방지
        if (PlanInvariants.canDoRealPull(ctx.allowedEquipment)) days.forEachIndexed { i, d ->
            if (d.workoutType.uppercase() in PlanInvariants.PULL_DAY_TYPES && mutable[i].isNotEmpty() &&
                mutable[i].none { PlanInvariants.isRealPull(it.exercise) }) add(i, realPullOnly = true)
        }
        // 2) 주간 밀기:등 비율 — 밀기가 가장 많은 날부터, 하루 등 위쪽 2개까지
        fun push() = mutable.sumOf { l -> l.count { PlanInvariants.isPush(it.exercise) } }
        fun back() = mutable.sumOf { l -> l.count { PlanInvariants.isUpperBack(it.exercise) } }
        while (push() >= 2 && push() > PlanInvariants.MAX_PUSH_PER_BACK * back()) {
            val target = mutable.indices
                .filter { i -> mutable[i].count { PlanInvariants.isUpperBack(it.exercise) } < MAX_UPPER_BACK_PER_DAY }
                .maxWithOrNull(compareBy<Int>({ i -> mutable[i].count { PlanInvariants.isPush(it.exercise) } }, { -it }))
                ?: break
            if (!add(target)) break
        }
        return days.mapIndexed { i, d -> if (mutable[i].size == d.exercises.size) d else d.copy(exercises = mutable[i].toList()) }
    }

    /**
     * 시간 맞춤·집중 볼륨이 밀기 운동을 다시 채워 넣어 주간 밀기:등 비율이 깨졌으면, 밀기 보조 종목을 등 위쪽 운동으로 바꾼다.
     * 세트·휴식은 바뀌는 자리의 것을 이어받아 하루 시간이 거의 그대로다. 그날의 첫 운동, 집중 부위 최소량에 필요한 종목은 바꾸지 않는다.
     * 바꿀 종목이나 후보가 없으면 그대로 둔다(하네스가 실패로 보인다).
     */
    private fun rebalanceAfterFit(days: List<AdaptedDay>, ctx: Context): List<AdaptedDay> {
        fun push(l: List<List<PlannedExercise>>) = l.sumOf { d -> d.count { PlanInvariants.isPush(it.exercise) } }
        fun back(l: List<List<PlannedExercise>>) = l.sumOf { d -> d.count { PlanInvariants.isUpperBack(it.exercise) } }
        val mutable = days.map { it.exercises.toMutableList() }
        if (push(mutable) < 2 || push(mutable) <= PlanInvariants.MAX_PUSH_PER_BACK * back(mutable)) return days
        val pool = upperBackPool(ctx)
        if (pool.isEmpty()) return days
        val focusNeed = focusTargetPerWeek(days.size)
        val used = mutable.flatMap { d -> d.map { it.exercise.id } }.toMutableList()
        var guard = 0
        while (push(mutable) > PlanInvariants.MAX_PUSH_PER_BACK * back(mutable) && guard++ < 20) {
            // 바꿀 자리: 첫 운동이 아니고, 집중 부위 최소량을 깨지 않는 밀기 — 고립 → 템플릿 밖에서 들어온 것 → 인기 낮은 것
            val slot = mutable.withIndex().flatMap { (di, list) ->
                list.withIndex().filter { (ei, p) ->
                    ei > 0 && PlanInvariants.isPush(p.exercise) &&
                        ctx.focus.none { area -> area.hits(p.exercise) && mutable.sumOf { d -> d.count { area.hits(it.exercise) } } <= focusNeed }
                }.map { (ei, p) -> Triple(di, ei, p) }
            }.minWithOrNull(compareBy<Triple<Int, Int, PlannedExercise>>(
                { if (it.third.source.isCompound) 1 else 0 },
                { if (it.third.origin == Origin.TEMPLATE) 1 else 0 },
                { -mutable[it.first].count { p -> PlanInvariants.isPush(p.exercise) } },
                { it.third.exercise.popularity },
            )) ?: break
            val (di, ei, old) = slot
            val pick = chooseUpperBack(pool, mutable[di].map { it.exercise.id }.toSet(), used, ctx) ?: break
            val fresh = refillSource(pick)
            val src = fresh.copy(sets = old.source.sets, restSeconds = maxOf(old.source.restSeconds, fresh.restSeconds.coerceAtMost(old.source.restSeconds + 15)))
            mutable[di][ei] = prescribe(PlannedExercise(src, Origin.BALANCE), ctx)
            used.remove(old.exercise.id)
            used += pick.id
        }
        // 바꿔 넣은 등 운동이 그날의 대표 복합운동일 수 있다 — 첫 운동 순서를 다시 맞춘다
        return days.mapIndexed { i, d -> if (mutable[i] == d.exercises) d else d.copy(exercises = leadWithBestCompound(mutable[i].toList())) }
    }

    // ── 다양화 (집/부상 사용자의 같은 운동 반복) ─────────────────────────────

    /**
     * 같은 운동이 주에 [Context.repeatCap] 번을 넘으면 넘는 날의 운동을 같은 부위의 안 쓴 운동으로 바꾼다.
     * 처방(세트·반복·휴식)은 같은 성격이면 자리의 것을 쓰고(복합↔고립·코어 여부가 바뀌면 새 종목 기준), 맞는 후보가 없으면 그대로 둔다(후보가 모자란 좁은 장비).
     * 2026-10 탐색: 무릎 부상 홈트 사용자 플랜에서 글루트 브릿지 변형이 주 3회, 푸시업이 주 2~3회 반복됐다.
     */
    private fun diversify(days: List<AdaptedDay>, ctx: Context): List<AdaptedDay> {
        val cap = ctx.repeatCap ?: return days
        val seen = HashMap<Long, Int>()
        return days.map { day ->
            val list = day.exercises.toMutableList()
            val inDay = list.map { it.exercise.id }.toMutableSet()
            for (i in list.indices) {
                val p = list[i]
                val id = p.exercise.id
                if ((seen[id] ?: 0) < cap) { seen.merge(id, 1, Int::plus); continue }
                // 그날의 대표(ESSENTIAL) 복합운동은 되도록 같은 급 복합운동으로 바꾼다(없으면 반복 제한이 우선) — 다양화 때문에 첫 운동 품질이 떨어지지 않게
                val protectLead = p.exercise.recommendationTier == RecommendationTier.ESSENTIAL && p.source.isCompound
                val repl = (if (protectLead) pickReplacement(p.exercise, day.workoutType, inDay, seen, cap, ctx, requireEssentialCompound = true) else null)
                    ?: pickReplacement(p.exercise, day.workoutType, inDay, seen, cap, ctx)
                if (repl != null) {
                    val rx = p.source
                    val compound = RecoRules.isCompound(repl)
                    // 자리의 처방(예: 복합 3x8-10)은 같은 성격의 종목에만 어울린다. 복합↔고립 또는 코어↔비코어로 바뀌면
                    // 새 종목의 성격에 맞는 기본 처방으로 다시 짠다(플랭크에 복합 처방, 코어 자리에 바벨 복합이 가던 것을 막는다).
                    val sameKind = RecoRules.isCompound(p.exercise) == compound &&
                        (p.exercise.category == ExerciseCategory.CORE) == (repl.category == ExerciseCategory.CORE)
                    val next = if (sameKind) rx.copy(exercise = repl, isCompound = compound, notes = null)
                        else refillSource(repl).copy(targetRPE = rx.targetRPE)
                    list[i] = PlannedExercise(next, Origin.REFILL)
                    inDay += repl.id
                    seen.merge(repl.id, 1, Int::plus)
                } else {
                    seen.merge(id, 1, Int::plus)
                }
            }
            day.copy(exercises = list)
        }
    }

    private fun pickReplacement(
        original: Exercise,
        workoutType: String,
        inDay: Set<Long>,
        seen: Map<Long, Int>,
        cap: Int,
        ctx: Context,
        requireEssentialCompound: Boolean = false,
    ): Exercise? {
        val categories = (listOf(original.category) + refillCategoriesFor(workoutType) + listOf(
            ExerciseCategory.CORE, ExerciseCategory.CHEST, ExerciseCategory.BACK, ExerciseCategory.SHOULDERS, ExerciseCategory.ARMS, ExerciseCategory.LEGS,
        )).distinct()
        val originalCompound = RecoRules.isCompound(original)
        // 집중 부위 볼륨을 채우던 운동은 같은 집중 부위를 채우는 운동으로만 바꾼다(없으면 반복을 허용 — 집중 볼륨이 우선)
        val originalFocus = ctx.focus.filter { it.hits(original) }
        for (category in categories) {
            val candidates = poolByCategory(category).filter { ex ->
                ex.id !in inDay && (seen[ex.id] ?: 0) < cap &&
                    equipmentAllowed(ex, ctx.allowedEquipment) && ctx.suitable(ex) &&
                    (ctx.injuries.isEmpty() || !isRestricted(ex)) &&
                    (originalFocus.isEmpty() || originalFocus.any { it.hits(ex) }) &&
                    (!requireEssentialCompound || (ex.recommendationTier == RecommendationTier.ESSENTIAL && RecoRules.isCompound(ex)))
            }
            if (candidates.isEmpty()) continue
            // 같은 부위(카테고리) 안에서: 안 쓴 것 → 같은 복합/고립 성격 → 티어 → 인기도
            return candidates.minWithOrNull(
                compareBy<Exercise>({ seen[it.id] ?: 0 }, { if (RecoRules.isCompound(it) == originalCompound) 0 else 1 }, { tierRank(it.recommendationTier) }, { -it.popularity }, { it.id })
            ) ?: continue
        }
        return null
    }

    // ── 하루 구성 다듬기 ─────────────────────────────────────────────

    /**
     * 하루의 첫 운동이 그날의 대표 복합운동이 되게 한다: 대표(ESSENTIAL) 복합 → 그 외 복합 순으로 가장 인기 있는 것을 앞으로.
     * 복합운동이 하나도 없으면 코어·유산소가 아닌 운동을 앞으로(복근 운동으로 시작하는 날을 없앤다). 이미 그렇거나 후보가 없으면 그대로.
     */
    private fun leadWithBestCompound(list: List<PlannedExercise>): List<PlannedExercise> {
        if (list.size < 2) return list
        fun isMain(p: PlannedExercise) = p.exercise.category != ExerciseCategory.CORE && p.exercise.category != ExerciseCategory.CARDIO
        fun isEssentialLead(p: PlannedExercise) = p.exercise.recommendationTier == RecommendationTier.ESSENTIAL && p.source.isCompound && isMain(p)
        val first = list.first()
        if (isEssentialLead(first)) return list
        fun promote(index: Int): List<PlannedExercise> {
            val m = list.toMutableList()
            m.add(0, m.removeAt(index))
            return m
        }
        list.withIndex().filter { (_, p) -> isEssentialLead(p) }
            .maxWithOrNull(compareBy<IndexedValue<PlannedExercise>>({ it.value.exercise.popularity }, { -it.index }))
            ?.let { return promote(it.index) }
        if (first.source.isCompound && isMain(first)) return list
        list.withIndex().filter { (_, p) -> p.source.isCompound && isMain(p) }
            .maxWithOrNull(compareBy<IndexedValue<PlannedExercise>>({ it.value.exercise.popularity }, { -it.index }))
            ?.let { return promote(it.index) }
        if (!isMain(first)) list.indexOfFirst { isMain(it) }.takeIf { it > 0 }?.let { return promote(it) }
        return list
    }

    /**
     * 이미 정해진 하루(예: AI 플랜)에 처방 보정(초보·연령)과 세션 시간 맞춤만 적용한다. 종목 필터·채우기는 하지 않는다.
     * 시간이 모자라면 종목을 더하고 넘치면 덜 중요한 종목부터 뺀다.
     */
    fun personalize(days: List<AdaptedDay>, ctx: Context): List<AdaptedDay> = finishDays(days, ctx)

    private fun finishDays(days: List<AdaptedDay>, ctx: Context): List<AdaptedDay> {
        if (ctx.level == null && ctx.age == null && ctx.sessionMinutes == null) return days
        val planUse = HashMap<Long, Int>()
        days.forEach { d -> d.exercises.forEach { planUse.merge(it.exercise.id, 1, Int::plus) } }
        // 하루에 지켜야 할 집중 부위 운동 수 — 짧은 세션에서 시간을 맞추려고 집중 부위 운동부터 잘라 내지 않게 한다
        val dayCount = days.size.coerceAtLeast(1)
        val focusQuota = if (ctx.focus.isEmpty()) 0 else (focusTargetPerWeek(dayCount) + dayCount - 1) / dayCount
        return days.map { day ->
            val prescribed = day.exercises.map { prescribe(it, ctx) }
            val target = ctx.sessionMinutes
            val fitted = if (target != null) fitDay(day.workoutType, prescribed, ctx, target, planUse, focusQuota) else prescribed
            // 시간 맞춤으로 종목이 더해졌을 수 있다 — 그날의 대표 복합운동이 다시 첫 운동이 되게 한다
            day.copy(exercises = leadWithBestCompound(fitted))
        }
    }

    /** 초보·고령·미성년 처방 보정 (주력 복합 3세트 이하·8회 이상, 연령별 세트 상한, 미성년·고령 RPE ≤ 7) */
    private fun prescribe(p: PlannedExercise, ctx: Context): PlannedExercise {
        var s = p.source
        if (ctx.beginner) {
            val rx = RecoRules.beginnerRx(s.exercise, RecoRules.Rx(s.sets, s.minReps, s.maxReps, s.restSeconds), s.isCompound)
            s = s.copy(sets = rx.sets, minReps = rx.minReps, maxReps = rx.maxReps, restSeconds = rx.restSeconds)
        }
        val cap = setCap(s, ctx)
        if (s.sets > cap) s = s.copy(sets = cap)
        if (com.richjun.liftupai.domain.workout.util.ExerciseSuitability.isVulnerable(ctx.age) && s.targetRPE > 7.0) s = s.copy(targetRPE = 7.0)
        return if (s == p.source) p else p.copy(source = s)
    }

    private fun setCap(s: SourceExercise, ctx: Context): Int =
        RecoRules.maxSetsFor(s.exercise, ctx.level, ctx.age, s.isCompound, ctx.sessionMinutes)

    private fun slotOfPlanned(p: PlannedExercise, ctx: Context, softMaxSets: Int? = null): SessionFit.Slot {
        val cap = setCap(p.source, ctx)
        // 이미 그보다 많은 세트로 짜인 종목은 그 수를 유지한다(줄이는 것은 시간이 넘칠 때만)
        val limit = softMaxSets?.let { minOf(cap, maxOf(it, p.source.sets)) } ?: cap
        return slotOf(p.source, limit, null, true)
    }

    /**
     * 목표 시간에 맞춘다. 넘치면 세트·휴식을 줄이고 그래도 넘치면 덜 중요한 종목을 뺀다.
     * 모자라면 세트·휴식을 상한까지 늘리고, 그래도 모자라면 종목을 더한다.
     */
    private fun fitDay(workoutType: String, input: List<PlannedExercise>, ctx: Context, target: Int, planUse: MutableMap<Long, Int>, focusQuota: Int = 0): List<PlannedExercise> {
        var current = input
        // 20분 이하의 아주 짧은 세션은 2종목까지, 30분 이상은 4종목 미만으로 줄이지 않는다
        val minExercises = when {
            target >= 30 -> 4
            target > 20 -> 3
            else -> 2
        }
        val maxExercises = maxExercisesFor(target)
        var adds = 0
        // 1단계: 세트는 표준(3세트)까지만 늘리고, 모자라면 종목을 더한다 — 코치는 세트를 4~5로 올리기 전에 종목을 먼저 늘린다
        while (true) {
            val before = current
            val res = SessionFit.fit(
                current.map { slotOfPlanned(it, ctx, COMFORT_SETS) }, target, minExercises,
                pickDrop = { kept, _ -> dropCandidate(kept.map { before[it] }, ctx, focusQuota, workoutType) },
            )
            current = res.keptIndices.mapIndexed { pos, orig -> applySlot(before[orig], res.slots[pos]) }
            val ratio = SessionFit.ratio(res.slots, target)
            if (ratio >= SessionFit.NEEDS_MORE || current.size >= maxExercises || adds >= MAX_ADDS_PER_DAY) break
            val extra = chooseAddition(workoutType, current, ctx, planUse) ?: break
            current = current + extra
            planUse.merge(extra.exercise.id, 1, Int::plus)
            adds++
        }
        // 2단계: 그래도 모자라면 세트·휴식을 종목별 상한까지 늘려 채운다
        if (SessionFit.ratio(current.map { slotOfPlanned(it, ctx) }, target) < SessionFit.LOWER) {
            val res = SessionFit.fit(current.map { slotOfPlanned(it, ctx) }, target, minExercises)
            current = current.mapIndexed { i, p -> applySlot(p, res.slots[i]) }
        }
        return current
    }

    private fun applySlot(p: PlannedExercise, slot: SessionFit.Slot): PlannedExercise =
        if (p.source.sets == slot.sets && p.source.restSeconds == slot.restSeconds) p
        else p.copy(source = p.source.copy(sets = slot.sets, restSeconds = slot.restSeconds))

    /** 시간이 넘칠 때 뺄 종목: 복합·집중 부위·ESSENTIAL 이 아닌 것 중 가치가 가장 낮은 것. 첫 종목은 지킨다. */
    private fun dropCandidate(list: List<PlannedExercise>, ctx: Context, focusQuota: Int = 0, workoutType: String? = null): Int? {
        if (list.size <= 1) return null
        // 등 위쪽 균형(불변 조건)으로 들어간 운동, 그리고 등 운동이 필요한 날의 하나뿐인 등 위쪽 운동은 보조 종목보다 늦게 뺀다(복합운동보다는 먼저)
        val backDay = workoutType?.uppercase() in PlanInvariants.BACK_DAY_TYPES
        fun backProtected(p: PlannedExercise): Boolean = p.origin == Origin.BALANCE ||
            (backDay && PlanInvariants.isUpperBack(p.exercise) && list.count { PlanInvariants.isUpperBack(it.exercise) } <= 1)
        // 그날 집중 부위 운동이 할당량 이하면 그 종목은 복합운동보다도 먼저 지킨다
        fun focusProtected(p: PlannedExercise): Boolean = focusQuota > 0 && ctx.focus.any { area ->
            area.hits(p.exercise) && list.count { area.hits(it.exercise) } <= focusQuota
        }
        fun keep(p: PlannedExercise): Double = RecoRules.keepValue(p.exercise, p.source.isCompound, ctx.focus, p.origin == Origin.TEMPLATE) +
            (if (focusProtected(p)) 200.0 else 0.0) + (if (backProtected(p)) BACK_BALANCE_KEEP else 0.0)
        return (1 until list.size).minWithOrNull(compareBy<Int>({ keep(list[it]) }, { -it }))
    }

    /** 시간이 모자랄 때 더할 종목: 집중 부위 → 그날의 부위 라운드로빈. 겹치지 않는 동작 패턴 우선, 플랜에서 덜 쓴 운동 우선. */
    private fun chooseAddition(workoutType: String, current: List<PlannedExercise>, ctx: Context, planUse: Map<Long, Int>): PlannedExercise? {
        val inDay = current.map { it.exercise.id }.toSet()
        val patterns = current.mapNotNull { it.exercise.movementPattern }
        for (area in ctx.focus) {
            if (!area.fitsDay(workoutType)) continue
            // 한 날에 한 집중 부위로 도배하지 않는다(복근 운동만 여섯 개 같은 구성) — 부위당 하루 3개까지
            if (current.count { area.hits(it.exercise) } >= FOCUS_PER_DAY_CAP) continue
            val fit = focusPool(area, ctx).filter { it.id !in inDay && area.fitsExerciseOnDay(it, workoutType) }
            val pick = fit.minWithOrNull(compareBy<Exercise>({ planUse[it.id] ?: 0 }, { if (it.movementPattern in patterns) 1 else 0 }, { tierRank(it.recommendationTier) }, { -it.popularity }, { it.id }))
            if (pick != null && (ctx.repeatCap == null || (planUse[pick.id] ?: 0) < ctx.repeatCap)) return PlannedExercise(focusSource(pick), Origin.FOCUS)
        }
        val cap = ctx.repeatCap
        val used = planUse.filter { (_, n) -> cap != null && n >= cap }.keys
        // 1차: 주간 반복 상한을 지키는 후보. 2차: 후보가 바닥났으면(좁은 장비·부상) 반복을 허용하고서라도 요청한 시간을 채운다.
        // 각 단계에서 그날의 부위를 (난이도 상한 밖까지) 먼저 보고, 다른 부위는 그다음 — 하체 날에 푸시업을 더하지 않게(2026-12-21)
        val picked = listOf(inDay + used, inDay).firstNotNullOfOrNull { exclude ->
            listOf(false, true).firstNotNullOfOrNull { allowOffDay ->
                listOf(ctx.maxDifficulty, null).distinct().firstNotNullOfOrNull { maxDifficulty ->
                    pickRefill(
                        workoutType, ctx.injuries, exclude, 1, ctx.allowedEquipment, maxDifficulty, ctx.suitable, patterns,
                        allowOffDay = allowOffDay,
                    ).firstOrNull()
                }
            }
        } ?: return null
        return PlannedExercise(refillSource(picked), Origin.REFILL)
    }

    companion object {
        /** 등 위쪽 균형 운동을 시간 맞춤에서 늦게 빼는 가중치 — 보조·집중 종목보다 크고 복합운동(100+)과 비슷하다 */
        const val BACK_BALANCE_KEEP = 90.0
        const val MAX_UPPER_BACK_PER_DAY = 2
        /** 템플릿 하루 운동 수 목표. 부상·장비로 빠진 만큼 여기까지 채운다. */
        const val TARGET_EXERCISES_PER_DAY = 5
        const val MAX_EXERCISES_PER_DAY = 6
        private const val MAX_ADDS_PER_DAY = 10
        private const val COMFORT_SETS = 3
        private const val FOCUS_PER_DAY_CAP = 3

        /** 집중 부위의 주간 운동 수 목표 */
        fun focusTargetPerWeek(planDays: Int) = if (planDays >= 5) 4 else 3

        /** 세션 시간별 하루 종목 수 상한 */
        fun maxExercisesFor(minutes: Int): Int = when {
            minutes <= 45 -> MAX_EXERCISES_PER_DAY
            minutes <= 75 -> 7
            minutes <= 90 -> 8
            else -> 10
        }

        /** 보유 장비로 할 수 있는 종목인가. 장비 미지정·맨몸·기타는 항상 허용. */
        fun equipmentAllowed(ex: Exercise, allowedEquipment: Set<String>): Boolean {
            val eq = ex.equipment?.name ?: return true
            return allowedEquipment.isEmpty() || eq == "BODYWEIGHT" || eq == "OTHER" || eq in allowedEquipment
        }

        /** 그날 부위 후보가 바닥났을 때 마지막 수단으로 보는 부위 순서 */
        private val FALLBACK_CATEGORIES = listOf(
            ExerciseCategory.CORE, ExerciseCategory.CHEST, ExerciseCategory.BACK,
            ExerciseCategory.SHOULDERS, ExerciseCategory.ARMS, ExerciseCategory.LEGS,
        )

        /** 빈자리를 채울 때 그날의 부위로 보는 카테고리(앞쪽이 먼저). 전신·기타 날은 여섯 부위 전부가 그날의 부위다. */
        fun refillCategoriesFor(workoutType: String): List<ExerciseCategory> = when (workoutType.uppercase()) {
            "PUSH", "CHEST" -> listOf(ExerciseCategory.CHEST, ExerciseCategory.SHOULDERS, ExerciseCategory.ARMS)
            "PULL", "BACK" -> listOf(ExerciseCategory.BACK, ExerciseCategory.ARMS)
            "LEGS", "LOWER" -> listOf(ExerciseCategory.LEGS, ExerciseCategory.CORE)
            "UPPER" -> listOf(ExerciseCategory.CHEST, ExerciseCategory.BACK, ExerciseCategory.SHOULDERS, ExerciseCategory.ARMS)
            "SHOULDERS" -> listOf(ExerciseCategory.SHOULDERS, ExerciseCategory.ARMS)
            "ARMS" -> listOf(ExerciseCategory.ARMS, ExerciseCategory.SHOULDERS)
            "ABS", "CORE" -> listOf(ExerciseCategory.CORE)
            "CARDIO" -> listOf(ExerciseCategory.CARDIO, ExerciseCategory.LEGS)
            else -> listOf(
                ExerciseCategory.LEGS, ExerciseCategory.CHEST, ExerciseCategory.BACK, ExerciseCategory.CORE,
                ExerciseCategory.SHOULDERS, ExerciseCategory.ARMS,
            )
        }

        /** 경험 수준 → 채워 넣는 운동의 난이도 상한(1-100). 초보에게 바벨 벤치·데드리프트 변형 같은 40+ 동작을 알아서 채워 넣지 않는다. */
        fun maxDifficultyFor(experience: String?): Int? = when (experience?.trim()?.lowercase()) {
            "beginner", "novice" -> 40
            "intermediate" -> 60
            else -> null
        }

        /**
         * 같은 운동이 주 몇 회까지인가. 집·부상 사용자는 후보가 좁아 같은 운동이 반복되기 쉬워 주 2회로 제한한다.
         * 헬스장 이용자의 풀바디 템플릿은 같은 주력 운동을 반복하는 것이 정상이라 제한하지 않는다(null).
         */
        fun repeatCapFor(equipment: Set<String>, injuries: Set<String>): Int? {
            val gym = equipment.isEmpty() || equipment.any { it in setOf("BARBELL", "MACHINE", "CABLE") }
            return if (injuries.isNotEmpty() || !gym) 2 else null
        }

        internal fun slotOf(s: SourceExercise, maxSets: Int?, maxRest: Int?, withLimits: Boolean): SessionFit.Slot {
            val minRest = (s.restSeconds * 0.75).roundToInt().coerceAtLeast(30).coerceAtMost(s.restSeconds)
            val upRest = if (!withLimits) s.restSeconds else maxRest ?: maxRestFor(s)
            return SessionFit.Slot(
                sets = s.sets, reps = "${s.minReps}-${s.maxReps}", restSeconds = s.restSeconds,
                minRestSeconds = minRest, maxRestSeconds = upRest.coerceAtLeast(s.restSeconds), maxSets = (maxSets ?: 5).coerceAtLeast(s.sets),
            )
        }

        /** 늘려도 되는 휴식 상한 (RecoRules.maxRestFor) */
        private fun maxRestFor(s: SourceExercise): Int = RecoRules.maxRestFor(s.exercise, s.isCompound, s.minReps)
    }
}
