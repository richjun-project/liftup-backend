package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.workout.util.IdleSessionPolicy
import com.richjun.liftupai.domain.reco3.engine.CatchUpDismissal
import com.richjun.liftupai.domain.reco3.engine.Effort
import com.richjun.liftupai.domain.reco3.engine.EngineInput
import com.richjun.liftupai.domain.reco3.engine.Evidence
import com.richjun.liftupai.domain.reco3.engine.ExerciseRef
import com.richjun.liftupai.domain.reco3.engine.Goal
import com.richjun.liftupai.domain.reco3.engine.IssuedRx
import com.richjun.liftupai.domain.reco3.engine.Level
import com.richjun.liftupai.domain.reco3.engine.PerformedSet
import com.richjun.liftupai.domain.reco3.engine.PlanDay
import com.richjun.liftupai.domain.reco3.engine.PlanExercise
import com.richjun.liftupai.domain.reco3.engine.PlanSnapshot
import com.richjun.liftupai.domain.reco3.engine.ProfileSnapshot
import com.richjun.liftupai.domain.reco3.engine.ReasonCode
import com.richjun.liftupai.domain.reco3.engine.SetSource
import com.richjun.liftupai.domain.reco3.engine.Sex
import com.richjun.liftupai.domain.reco3.engine.TrainingContext
import com.richjun.liftupai.domain.reco3.engine.WorkingWeight
import com.richjun.liftupai.domain.user.entity.FitnessGoal
import com.richjun.liftupai.domain.user.entity.UserProfile
import com.richjun.liftupai.domain.user.entity.UserSettings
import com.richjun.liftupai.domain.user.repository.UserProfileRepository
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.workout.entity.Exercise
import com.richjun.liftupai.domain.workout.entity.PlanStatus
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.domain.workout.entity.UserWorkoutPlan
import com.richjun.liftupai.domain.workout.repository.ExerciseRepository
import com.richjun.liftupai.domain.workout.repository.ExerciseTranslationRepository
import com.richjun.liftupai.domain.workout.repository.UserPlanDayRepository
import com.richjun.liftupai.domain.workout.repository.UserWorkoutPlanRepository
import com.richjun.liftupai.domain.workout.service.ExerciseCatalogCache
import com.richjun.liftupai.domain.workout.service.InjuryFilterService
import com.richjun.liftupai.domain.workout.service.PlanDayNames
import com.richjun.liftupai.domain.workout.service.TemplatePlanAdapter
import com.richjun.liftupai.domain.workout.service.UserTrainingContextResolver
import com.richjun.liftupai.domain.workout.util.ExerciseRequirements
import com.richjun.liftupai.global.time.AppTime
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** 플랜 Day 한 줄(엔진 밖 표시용 값 포함). */
class Reco3PlanRow(
    val exerciseId: Long,
    val order: Int,
    val sets: Int,
    val minReps: Int,
    val maxReps: Int,
    val restSeconds: Int,
    val targetRpe: Double,
    val notes: String?,
)

class Reco3DayInfo(
    val dayNumber: Int,
    /** 사용자 언어 Day 이름 */
    val name: String,
    val workoutType: String,
    val totalCompletions: Int,
    val estimatedDurationMinutes: Int,
    val lastCompletedAt: LocalDateTime?,
    val rows: List<Reco3PlanRow>,
)

/** 엔진 입력과, 응답을 꾸밀 때 다시 DB 를 치지 않도록 같이 읽어 둔 값들. */
class Reco3Loaded(
    val userId: Long,
    val input: EngineInput,
    val zone: ZoneId,
    val locale: String,
    val ctx: UserTrainingContextResolver.Context,
    val plan: UserWorkoutPlan?,
    val days: List<Reco3DayInfo>,
    val exercises: Map<Long, Exercise>,
    /** 사용자 언어 종목 이름 */
    val names: Map<Long, String>,
    val completedSessionCount: Long,
    /** 진행 중 세션을 뺀, 완료 세트가 있는 가장 최근 세션의 시작 시각(UTC) */
    val lastSessionStart: LocalDateTime?,
    /** 종목 id → 그 종목이 부담을 주는 부상 부위 코드. 저장된 종목은 그대로 두고 화면에 주의 표시만 한다. */
    val injuryCautions: Map<Long, List<String>> = emptyMap(),
    /** 진행 중 세션의 종목에 이미 연결된 처방(종목 id → 처방). 운동 중 다시 조회해도 그 값을 답한다. */
    val runningRx: Map<Long, RecoPrescription> = emptyMap(),
) {
    fun day(dayNumber: Int): Reco3DayInfo? = days.firstOrNull { it.dayNumber == dayNumber }
    fun name(exerciseId: Long): String = names[exerciseId] ?: exercises[exerciseId]?.name ?: exerciseId.toString()
    fun planRow(exerciseId: Long, preferDay: Int?): Reco3PlanRow? =
        (preferDay?.let { day(it) }?.rows?.firstOrNull { it.exerciseId == exerciseId })
            ?: days.asSequence().flatMap { it.rows.asSequence() }.firstOrNull { it.exerciseId == exerciseId }
}

/**
 * DB 에서 엔진 입력(EngineInput)을 만든다. 요청마다 쿼리 수가 일정하다(기록 400일은 한 번에, 종목·번역도 한 번에).
 * - 읽기 전용. 바깥 트랜잭션이 있으면 거기에 참여해(채팅에서 방금 바꾼 플랜도 보인다) noRollbackFor 로 예외가
 *   바깥 트랜잭션을 rollback-only 로 만들지 않게 한다(채팅 500 의 원인이었다). 호출자가 예외를 잡아 v2 로 되돌린다.
 * - 예상되는 빈 상태(플랜 없음·기록 없음·설정 없음)는 예외가 아니라 빈 값으로 돌려준다.
 */
@Component
class Reco3InputLoader(
    private val userSettingsRepository: UserSettingsRepository,
    private val userProfileRepository: UserProfileRepository,
    private val userWorkoutPlanRepository: UserWorkoutPlanRepository,
    private val userPlanDayRepository: UserPlanDayRepository,
    private val exerciseRepository: ExerciseRepository,
    private val exerciseTranslationRepository: ExerciseTranslationRepository,
    private val catalogCache: ExerciseCatalogCache,
    private val prescriptionRepository: RecoPrescriptionRepository,
    private val workingWeightRepository: RecoWorkingWeightRepository,
    private val dismissalRepository: RecoCatchUpDismissalRepository,
    private val reco3Catalog: Reco3Catalog,
    /** 부상으로 막힌 종목(보충·맨몸 단계 이동에서 뺀다). 없으면 막지 않는다. */
    private val injuryFilterService: InjuryFilterService? = null,
) {
    @PersistenceContext
    private lateinit var em: EntityManager

    @Transactional(readOnly = true, noRollbackFor = [Exception::class])
    fun load(userId: Long, requestedLocale: String? = null, extraExerciseIds: Collection<Long> = emptyList()): Reco3Loaded {
        val settings = userSettingsRepository.findByUser_Id(userId).orElse(null)
        val profile = userProfileRepository.findByUser_Id(userId).orElse(null)
        val ctx = UserTrainingContextResolver.of(settings, profile)
        val zone = AppTime.resolveZoneId(settings?.timeZone)
        val today = AppTime.currentUserDate(zone)
        val locale = engineLocale(requestedLocale, settings)

        // 플랜과 Day 줄(모든 Day 한 번에)
        val plan = userWorkoutPlanRepository.findFirstByUserIdAndStatusOrderByCreatedAtDesc(userId, PlanStatus.ACTIVE)
        val dayEntities = plan?.let { userPlanDayRepository.findByPlanIdOrderByDayNumber(it.id) }.orEmpty()
        val rowsByDay: Map<Int, List<Reco3PlanRow>> = if (plan == null) emptyMap() else planRows(plan.id)

        // 기록: 최근 400일(+여유 하루)의 세트, 품질 표시된 세션 제외 — 쿼리 1개.
        // 완료하지 않은 세트도 읽는다: 엔진은 근력 근거로는 완료 세트만 쓰고, 미완료 세트는 "그 무게는 안 됐다"(13장 6-2),
        // "피드백만 남긴 날도 그 계열을 했다"·"이미 낮춘 처방을 냈다"(13장 6-6)에만 쓴다. 예전에는 여기서 걸러져 세 규칙이 운영에서 돌지 않았다.
        val fromUtc = AppTime.toUtc(today.minusDays(HISTORY_DAYS + 1).atStartOfDay(), zone)
        val historyRows = historyRows(userId, fromUtc)
        // 진행 중인 세션이 둘 이상이면 모두 근거에서 뺀다(가장 최근 것만 빼면 앞의 것이 학습됐다).
        val running = activeSessionIds(userId).filter { id -> isRunning(historyRows.filter { it.sessionId == id }) }
        val activeSessionId = running.firstOrNull()
        val otherRunning = running.drop(1).toSet()
        val rxIds = historyRows.mapNotNull { it.prescriptionId }.toSet()
        val issued = if (rxIds.isEmpty()) emptyMap() else prescriptionRepository.findIssuedByIds(rxIds).associateBy { it.id }
        val daySets = mutableMapOf<Long, Int>()
        val history = historyRows.filter { it.sessionId !in otherRunning }.map { r ->
            val rx = issued[r.prescriptionId]?.takeIf {
                it.userId == userId && it.exerciseId == r.exerciseId && (it.sessionId == null || it.sessionId == r.sessionId)
            }
            // 같은 날의 처방에 공통으로 남긴 총량을 세션마다 한 번만 읽는다. 다른 플랜·개별 추가 처방은 제외.
            if (r.sessionId !in daySets && rx != null && plan != null && rx.planId == plan.id && r.planId == plan.id &&
                rx.planDayNumber != null && rx.planDayNumber == r.planDayNumber) {
                Reco3PrescriptionLog.daySetsOf(rx)?.let { daySets[r.sessionId] = it }
            }
            r.toPerformedSet(zone, rx)
        }
        // '운동한 세션'은 완료 세트가 있는 세션이다(열기만 한 세션은 홈에서 고른 Day 를 바꾸지 않는다)
        // 시작 시각이 미래인 기록(기기 시계가 틀린 저장)은 세지 않는다 — 홈에서 고른 Day 를 계속 무효로 만든다.
        val latestAllowed = AppTime.utcNow().plusHours(FUTURE_SKEW_HOURS)
        val lastSessionStart = historyRows.filter { it.completed && it.sessionId !in running && !it.sessionStart.isAfter(latestAllowed) }
            .maxOfOrNull { it.sessionStart }

        val workingWeights = workingWeightRepository.findByUserIdAndSetDateGreaterThanEqual(userId, today.minusDays(HISTORY_DAYS))
            .map { WorkingWeight(it.exerciseId, it.loadKg, it.reps, it.setDate, savedAtEpochSec = it.createdAt.toEpochSecond(ZoneOffset.UTC)) }
        val dismissals = dismissalRepository.findByUserIdAndDismissedDateGreaterThanEqual(userId, today.minusDays(DISMISSAL_DAYS))
            .map { CatchUpDismissal(it.exerciseId, it.dismissedDate) }
        val completedSessions = em.createQuery(
            "select count(s) from WorkoutSession s where s.user.id = :uid and s.status = :st", java.lang.Long::class.java,
        ).setParameter("uid", userId).setParameter("st", SessionStatus.COMPLETED).singleResult.toLong()

        // 종목: 플랜 ∪ 기록 ∪ 내 무게 ∪ 뺀 보충 ∪ 물어본 종목 ∪ 맨몸 단계 종목 — 메모리 카탈로그에서, 없으면 한 번에 조회
        val snapshot = catalogCache.get()
        val wanted = LinkedHashSet<Long>()
        rowsByDay.values.forEach { rows -> rows.forEach { wanted += it.exerciseId } }
        history.forEach { wanted += it.exerciseId }
        workingWeights.forEach { wanted += it.exerciseId }
        dismissals.forEach { wanted += it.exerciseId }
        wanted += extraExerciseIds
        val bwSlugs = reco3Catalog.bodyweightStepSlugs
        val exercises = LinkedHashMap<Long, Exercise>()
        snapshot.all.forEach { if (it.slug in bwSlugs) exercises[it.id] = it }
        val missing = ArrayList<Long>()
        for (id in wanted) {
            val ex = snapshot.byId[id]
            if (ex != null) exercises[id] = ex else missing += id
        }
        if (missing.isNotEmpty()) exerciseRepository.findAllById(missing).forEach { exercises[it.id] = it }

        val names = translatedNames(exercises.values, locale)
        val refs = exercises.values.associate { ex -> ex.id to ex.toRef(names[ex.id] ?: ex.name) }

        val days = dayEntities.map { d ->
            Reco3DayInfo(
                dayNumber = d.dayNumber,
                name = PlanDayNames.of(
                    plan!!, d.dayNumber, d.dayName, locale,
                    rowsByDay[d.dayNumber].orEmpty().mapNotNull { exercises[it.exerciseId]?.slug },
                ),
                workoutType = d.workoutType.name,
                totalCompletions = d.totalCompletions,
                estimatedDurationMinutes = d.estimatedDurationMinutes,
                lastCompletedAt = d.lastCompletedAt,
                // 카탈로그에서 사라진 종목은 엔진에 넘기지 않는다(엔진은 모르는 종목에 예외를 던진다)
                rows = rowsByDay[d.dayNumber].orEmpty().filter { it.exerciseId in refs },
            )
        }
        val planSnapshot = plan?.let {
            PlanSnapshot(planId = it.id, days = days.map { d ->
                PlanDay(d.dayNumber, d.name, d.workoutType, d.rows.map { r -> PlanExercise(r.exerciseId, r.order, sets = r.sets) })
            })
        }

        val input = EngineInput(
            today = today,
            profile = profileSnapshot(profile, ctx, locale),
            context = TrainingContext(
                weeklyDays = (settings?.weeklyWorkoutDays ?: profile?.weeklyWorkoutDays ?: 3).coerceIn(1, 7),
                sessionMinutes = ctx.sessionMinutes ?: UserTrainingContextResolver.DEFAULT_SESSION_MINUTES,
                equipment = ctx.equipment,
                injuries = ctx.injuries,
            ),
            plan = planSnapshot,
            // 카탈로그에 없는 종목의 기록은 엔진에 넘기지 않는다
            history = history.filter { it.exerciseId in refs },
            catalog = reco3Catalog.catalog,
            exercises = refs,
            workingWeights = workingWeights.filter { it.exerciseId in refs },
            catchUpDismissals = dismissals,
            activeSessionId = activeSessionId,
            blockedExerciseIds = blockedBy(ctx, exercises.values),
            prescribedDaySets = daySets,
        )
        val runningRx = historyRows.filter { it.sessionId == activeSessionId }.mapNotNull { r ->
            issued[r.prescriptionId]?.takeIf { it.userId == userId && it.exerciseId == r.exerciseId && (it.sessionId == null || it.sessionId == r.sessionId) }
        }.associateBy { it.exerciseId }
            // 처방이 나간 뒤 '내 무게'를 고쳤으면 새로 계산한다.
            .filterNot { (id, rx) -> workingWeights.any { it.exerciseId == id && (it.savedAtEpochSec ?: 0L) >= rx.issuedAt.toEpochSecond(ZoneOffset.UTC) } }

        return Reco3Loaded(
            userId = userId, input = input, zone = zone, locale = locale, ctx = ctx, plan = plan, days = days,
            exercises = exercises, names = names, completedSessionCount = completedSessions, lastSessionStart = lastSessionStart,
            injuryCautions = injuryCautions(ctx.injuries, exercises.values),
            runningRx = runningRx,
        )
    }

    // ── 쿼리 ──────────────────────────────────────────────────────────

    private fun planRows(planId: Long): Map<Int, List<Reco3PlanRow>> = em.createQuery(
        "select d.dayNumber, pde.exercise.id, pde.orderInDay, pde.sets, pde.minReps, pde.maxReps, pde.restSeconds, pde.targetRPE, pde.notes " +
            "from UserPlanDayExercise pde join pde.planDay d where d.plan.id = :pid order by d.dayNumber, pde.orderInDay, pde.id",
        Array<Any?>::class.java,
    ).setParameter("pid", planId).resultList.groupBy({ (it[0] as Number).toInt() }) { r ->
        Reco3PlanRow(
            exerciseId = (r[1] as Number).toLong(), order = (r[2] as Number).toInt(), sets = (r[3] as Number).toInt(),
            minReps = (r[4] as Number).toInt(), maxReps = (r[5] as Number).toInt(), restSeconds = (r[6] as Number).toInt(),
            targetRpe = (r[7] as Number).toDouble(), notes = r[8] as String?,
        )
    }

    private class HistoryRow(
        val sessionId: Long,
        val exerciseId: Long,
        val setNumber: Int,
        val weight: Double,
        val reps: Int,
        val completedAt: LocalDateTime?,
        val sessionStart: LocalDateTime,
        val notes: String?,
        val prescriptionId: Long?,
        val effort: Int?,
        val firstSetEffort: Int?,
        val planDayNumber: Int?,
        val completed: Boolean,
        val planId: Long?,
    ) {
        fun toPerformedSet(zone: ZoneId, rx: RecoPrescription?): PerformedSet = PerformedSet(
            sessionId = sessionId,
            exerciseId = exerciseId,
            date = AppTime.toUserLocalDate(sessionStart, zone),
            setNumber = setNumber,
            loadKg = weight,
            reps = reps,
            completed = completed,
            completedAtEpochSec = completedAt?.toEpochSecond(ZoneOffset.UTC),
            sessionStartEpochSec = sessionStart.toEpochSecond(ZoneOffset.UTC),
            source = if (notes?.trim() == CHAT_LOG_NOTE) SetSource.CHAT_LOG else SetSource.APP,
            planDayNumber = planDayNumber,
            planId = planId,
            rx = rx?.toIssued(),
            effort = effortOf(effort),
            firstSetEffort = effortOf(firstSetEffort),
        )
    }

    private fun historyRows(userId: Long, fromUtc: LocalDateTime): List<HistoryRow> = em.createQuery(
        "select s.id, we.exercise.id, st.setNumber, st.weight, st.reps, st.completedAt, s.startTime, s.notes, " +
            "we.prescriptionId, we.effort, we.firstSetEffort, s.planDayNumber, st.completed, s.planId " +
            "from ExerciseSet st join st.workoutExercise we join we.session s " +
            "where s.user.id = :uid and s.startTime >= :from and s.dataQuality is null " +
            "order by s.startTime, s.id, we.orderInSession, st.setNumber",
        Array<Any?>::class.java,
    ).setParameter("uid", userId).setParameter("from", fromUtc).resultList.map { r ->
        HistoryRow(
            sessionId = (r[0] as Number).toLong(), exerciseId = (r[1] as Number).toLong(), setNumber = (r[2] as Number).toInt(),
            weight = (r[3] as Number?)?.toDouble() ?: Double.NaN, reps = (r[4] as Number).toInt(), completedAt = r[5] as LocalDateTime?,
            sessionStart = r[6] as LocalDateTime, notes = r[7] as String?, prescriptionId = (r[8] as Number?)?.toLong(),
            effort = (r[9] as Number?)?.toInt(), firstSetEffort = (r[10] as Number?)?.toInt(), planDayNumber = (r[11] as Number?)?.toInt(),
            completed = r[12] as Boolean? ?: false, planId = (r[13] as Number?)?.toLong(),
        )
    }

    /** 저장된 플랜과 맨몸 단계도 현재 부상·보유 장비(철봉 등 보조 도구 포함)로 다시 확인한다. */
    private fun blockedBy(ctx: UserTrainingContextResolver.Context, exercises: Collection<Exercise>): Set<Long> {
        if (ctx.injuries.isEmpty() && ctx.equipment.isEmpty()) return emptySet()
        val restricted = if (ctx.injuries.isEmpty()) null else injuryFilterService?.restrictionChecker(ctx.injuries)
        return exercises.filter {
            restricted?.invoke(it) == true || !TemplatePlanAdapter.equipmentAllowed(it, ctx.equipment) ||
                !ExerciseRequirements.allows(it, ctx.equipment)
        }.mapTo(mutableSetOf()) { it.id }
    }

    /** [blockedBy] 와 같은 부상 기준을 부위별로 나눠 본다(장비는 보지 않는다). */
    private fun injuryCautions(injuries: Set<String>, exercises: Collection<Exercise>): Map<Long, List<String>> {
        val service = injuryFilterService?.takeIf { injuries.isNotEmpty() } ?: return emptyMap()
        val checks = injuries.map { injuryPart(it) to service.restrictionChecker(setOf(it)) }.sortedBy { it.first }
        return exercises.mapNotNull { ex ->
            checks.filter { (_, restricted) -> restricted(ex) }.map { it.first }.distinct().takeIf { it.isNotEmpty() }?.let { ex.id to it }
        }.toMap()
    }

    private fun activeSessionIds(userId: Long): List<Long> = em.createQuery(
        "select s.id from WorkoutSession s where s.user.id = :uid and s.status = :st order by s.startTime desc, s.id desc",
        java.lang.Long::class.java,
    ).setParameter("uid", userId).setParameter("st", SessionStatus.IN_PROGRESS).resultList.map { it.toLong() }

    /**
     * 진행 중으로 남은 세션이 지금도 운동 중인가. 시작한 지 24시간이 넘었거나(runningSession 과 같은 기준) 마지막 완료 세트 뒤
     * [IdleSessionPolicy.IDLE_HOURS] 시간이 지났으면 끝난 것으로 보고 완료 세트를 근거로 센다 — '운동 완료'를 안 누른 어제 운동이
     * 정리될 때까지 오늘 처방에 안 보이던 것.
     */
    private fun isRunning(rows: List<HistoryRow>): Boolean {
        val first = rows.firstOrNull() ?: return true // 세트가 없으면 근거도 없다
        val now = AppTime.utcNow()
        if (!first.sessionStart.isAfter(now.minusHours(RUNNING_HOURS))) return false
        val lastDone = rows.filter { it.completed }.mapNotNull { it.completedAt }.maxOrNull() ?: return true
        return lastDone.isAfter(now.minusHours(IdleSessionPolicy.IDLE_HOURS))
    }

    private fun translatedNames(exercises: Collection<Exercise>, locale: String): Map<Long, String> {
        if (locale == "en" || exercises.isEmpty()) return emptyMap()
        return exerciseTranslationRepository.findByExerciseIdInAndLocale(exercises.map { it.id }, locale)
            .associate { it.exercise.id to it.displayName }
    }

    companion object {
        /** 엔진이 읽는 기간과 같다(쉰 기간 감량표 224일 이상 구간까지). */
        const val HISTORY_DAYS = Evidence.HISTORY_DAYS
        /** 진행 중 세션으로 보는 최대 시간(WorkoutSessionService.runningSession 과 같다) */
        const val RUNNING_HOURS = 24L
        /** 서버·기기 시계 차이로 봐주는 미래 시각 */
        const val FUTURE_SKEW_HOURS = 1L
        /** 보충 빼기는 4주 안의 것만 본다(엔진의 차단 규칙 창) */
        const val DISMISSAL_DAYS = 28L
        /** 채팅으로 적어 넣은 세션의 표시(CoachTools.LogWorkoutTool) */
        const val CHAT_LOG_NOTE = "logged by AI PT chat"

        /** 부상 부위 코드(RecoRules.normalizeInjuries 를 거친 값). 허리의 예전 표기(back·lowerback)만 앱이 아는 lower_back 으로 맞춘다. */
        fun injuryPart(injury: String): String = if (injury == "back" || injury == "lowerback") "lower_back" else injury

        fun effortOf(v: Int?): Effort? = when (v) { 1 -> Effort.EASY; 2 -> Effort.OK; 3 -> Effort.HARD; else -> null }
        fun effortCode(e: Effort): Int = when (e) { Effort.EASY -> 1; Effort.OK -> 2; Effort.HARD -> 3 }

        /** 이유 문장 언어: 요청(앱 ?locale=, Accept-Language) → 설정 언어. ko / ja / en */
        fun engineLocale(requested: String?, settings: UserSettings?): String =
            UserTrainingContextResolver.normalizeLanguage(requested?.takeIf { it.isNotBlank() } ?: settings?.language)

        fun sexOf(raw: String?): Sex = when (raw?.trim()?.lowercase()) {
            "male", "m", "man", "남", "남성", "男", "男性" -> Sex.MALE
            "female", "f", "woman", "여", "여성", "女", "女性" -> Sex.FEMALE
            else -> Sex.OTHER
        }

        fun goalOf(goals: Collection<FitnessGoal>): Goal = when {
            FitnessGoal.MUSCLE_GAIN in goals -> Goal.MUSCLE
            FitnessGoal.STRENGTH in goals -> Goal.STRENGTH
            FitnessGoal.WEIGHT_LOSS in goals -> Goal.FAT_LOSS
            FitnessGoal.ENDURANCE in goals -> Goal.ENDURANCE
            else -> Goal.GENERAL
        }

        fun levelOf(raw: String?): Level =
            raw?.trim()?.uppercase()?.let { v -> Level.values().firstOrNull { it.name == v } } ?: Level.BEGINNER

        fun profileSnapshot(profile: UserProfile?, ctx: UserTrainingContextResolver.Context, locale: String) = ProfileSnapshot(
            sex = sexOf(ctx.gender),
            age = ctx.age?.takeIf { it in 10..100 },
            weightKg = ctx.weightKg?.takeIf { it in 25.0..300.0 },
            heightCm = profile?.bodyInfo?.height?.takeIf { it in 100.0..250.0 },
            level = levelOf(ctx.experience),
            goal = goalOf(profile?.goals.orEmpty()),
            locale = locale,
            // 온보딩의 맨몸 최대 횟수는 지금 저장하지 않는다(user 도메인 변경 필요 — 보고서)
            pushupMax = null,
            squatMax = null,
        )

        fun Exercise.toRef(displayName: String) = ExerciseRef(
            id = id,
            slug = slug,
            name = displayName,
            equipment = equipment?.name ?: "BODYWEIGHT",
            movementPattern = movementPattern?.takeIf { it.isNotBlank() } ?: "OTHER",
            category = category.name,
        )

        fun RecoPrescription.toIssued(): IssuedRx? {
            val code = ReasonCode.values().firstOrNull { it.name == reasonCode } ?: return null
            return IssuedRx(
                loadKg = loadKg, targetReps = targetReps, repLo = repLo, repHi = repHi, reasonCode = code,
                baseLoadKg = baseLoadKg, tempo = tempo, targetSeconds = targetSeconds,
            )
        }
    }
}
