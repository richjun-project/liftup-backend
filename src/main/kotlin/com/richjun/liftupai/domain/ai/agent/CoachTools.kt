package com.richjun.liftupai.domain.ai.agent

import com.fasterxml.jackson.databind.JsonNode
import com.richjun.liftupai.domain.ai.service.ChatSafetyService
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.nutrition.service.NutritionContextService
import com.richjun.liftupai.domain.reco3.facade.Reco3Loaded
import com.richjun.liftupai.domain.recovery.service.RecoveryService
import com.richjun.liftupai.domain.stats.service.StatsService
import com.richjun.liftupai.domain.user.dto.ProfileUpdateRequest
import com.richjun.liftupai.domain.user.service.UserService
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.domain.workout.entity.WorkoutSession
import com.richjun.liftupai.domain.workout.repository.ExerciseRepository
import com.richjun.liftupai.domain.workout.repository.ExerciseSetRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutExerciseRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutSessionRepository
import com.richjun.liftupai.domain.workout.search.ExerciseSearchIndexService
import com.richjun.liftupai.domain.workout.service.ExerciseCatalogLocalizationService
import com.richjun.liftupai.domain.workout.service.UserPlanService
import com.richjun.liftupai.global.time.AppTime
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/** 도구가 실행될 때 아는 것 — 누구의 대화인지, 어느 언어·시간대인지, 이번 메시지의 안전 판정. */
data class CoachToolContext(
    val user: User,
    val locale: String,
    val zoneId: ZoneId,
    val risk: ChatSafetyService.RiskProfile,
    /** 이번 답에서 search_exercises 를 부른 횟수 — 교체에서 검색만 반복하다 시간이 끝나던 것(실측 11-21)을 막는다 */
    val searchCalls: java.util.concurrent.atomic.AtomicInteger = java.util.concurrent.atomic.AtomicInteger(),
    /** 요청을 보낸 앱 버전("2.0.3+86"). 모르면 null — 새 화면이 필요한 일은 예전 앱으로 보고 안 한다 */
    val appVersion: String? = null,
)

/** 한 답에서 search_exercises 를 부를 수 있는 횟수 */
const val MAX_SEARCHES_PER_REPLY = 2

/** 모델이 지어내는 인자 이름(old_exercise_id 등 — 실측 11-21)도 받는다. 앞의 이름이 우선. */
internal fun JsonNode.firstPositiveLong(vararg names: String): Long? =
    names.asSequence().mapNotNull { n -> get(n)?.takeIf { !it.isNull }?.let { v -> if (v.isNumber) v.asLong() else v.asText().trim().toLongOrNull() } }
        .firstOrNull { it > 0 }

/**
 * AI PT 가 부를 수 있는 함수 하나. 결과는 모델에게 JSON 으로 돌려준다 — 숫자는 서버가 계산해 넣는다
 * (모델이 지어내지 않게). [mutating] 도구는 사용자의 앱 상태를 바꾼다(플랜·알림 시간·기억).
 */
interface CoachTool {
    val name: String
    val mutating: Boolean
    /** Gemini functionDeclarations 한 항목(name·description·parameters) */
    fun declaration(): Map<String, Any>
    fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?>

    /** 일부 사용자에게만 보이는 도구(추천 v3 전용 등). 사용자를 모르는 목록([CoachToolbox.declarations] 인자 없음)에서는 빠진다 */
    val conditional: Boolean get() = false

    /** [conditional] 도구를 이 사용자에게 보여 줄지. 예외 없이 답해야 한다 */
    fun availableFor(user: User): Boolean = true
}

/** 도구를 이름으로 찾아 실행한다. 모르는 이름·잘못된 인자·예외는 모델이 읽을 수 있는 실패 결과로 바꾼다. */
@Component
class CoachToolbox(
    tools: List<CoachTool>,
    /** 플랜·설정을 바꾸는 도구의 전·후를 "코치가 한 일"로 남긴다(2026-11-14). 없으면 기록하지 않는다 — 단위 테스트 */
    private val recorder: CoachActionRecorder? = null,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val byName = tools.associateBy { it.name }

    data class Outcome(val name: String, val ok: Boolean, val changed: Boolean, val result: Map<String, Any?>, val elapsedMs: Long)

    /** 모델에 알려 줄 도구. [user] 를 모르면 조건부 도구(추천 v3 전용 등)는 뺀다 */
    fun declarations(user: User? = null): List<Map<String, Any>> = byName.values
        .filter { !it.conditional || (user != null && available(it, user)) }
        .sortedBy { it.name }.map { it.declaration() }

    private fun available(tool: CoachTool, user: User): Boolean = runCatching { tool.availableFor(user) }.getOrDefault(false)

    fun execute(name: String, args: JsonNode, ctx: CoachToolContext): Outcome {
        val started = System.currentTimeMillis()
        val tool = byName[name]?.takeIf { !it.conditional || available(it, ctx.user) }
            ?: return Outcome(name, false, false, mapOf("ok" to false, "error" to "unknown_tool"), 0)
        // 되돌릴 수 있게 바꾸기 전 상태를 잡는다 — 잡지 못해도 도구는 그대로 실행한다(기록만 빠진다)
        val rec = recorder
        val before = if (tool.mutating && rec != null && name in CoachActionService.UNDOABLE_TOOLS) {
            runCatching { rec.capture(ctx.user.id) }
                .onFailure { log.warn("[AI-AGENT] capture before {} failed user={}: {}", name, ctx.user.id, it.message) }.getOrNull()
        } else null
        val poisonedBefore = rollbackOnly()
        return try {
            val result = tool.run(ctx, args)
            val ok = result["ok"] != false
            val changed = ok && result["changed"] == true
            // 플랜이 그대로인 변경(진행 중인 운동에만 넣음)은 되돌리기 기록에 남기지 않는다 — 사용자가 운동 화면에서 바로 지운다
            if (changed && before != null && result["plan_changed"] != false) {
                recordWhenCommitted(ctx, name, before, result)
            }
            Outcome(name, ok, changed, result, System.currentTimeMillis() - started)
        } catch (e: ToolArgumentException) {
            Outcome(name, false, false, mapOf("ok" to false, "error" to "bad_arguments", "detail" to e.message), System.currentTimeMillis() - started)
        } catch (e: Exception) {
            log.warn("[AI-AGENT] tool {} failed user={}: {}", name, ctx.user.id, e.message)
            Outcome(name, false, false, mapOf("ok" to false, "error" to "tool_failed", "detail" to (e.message ?: e.javaClass.simpleName).take(200)), System.currentTimeMillis() - started)
        }.also {
            // 도구가 잡은 예외라도 @Transactional 서비스 경계를 지나 던져졌으면 채팅 트랜잭션은 이미 rollback-only —
            // 커밋에서 UnexpectedRollbackException(500)이 나고 같은 요청의 변경이 모두 사라진다. 원인 도구를 바로 찾게 남긴다.
            if (!poisonedBefore && rollbackOnly()) {
                log.error("[AI-AGENT] tool {} left the chat transaction rollback-only user={} ok={} — this chat will fail; pre-check its failure path instead of throwing",
                    name, ctx.user.id, it.ok)
            }
        }
    }

    private fun rollbackOnly(): Boolean = try {
        org.springframework.transaction.interceptor.TransactionAspectSupport.currentTransactionStatus().isRollbackOnly
    } catch (_: org.springframework.transaction.NoTransactionException) { false }

    /**
     * 도구가 바깥 트랜잭션 안에서 돌았으면(채팅 AIAnalysisService.chat 은 클래스 전체가 @Transactional) 그 커밋 뒤에 기록한다.
     * 따로 커밋하는 기록이 커밋 전 변경을 못 봐 '바뀐 뒤' 플랜을 옛 플랜으로 적었다(2026-11-14 운영 스모크: 되돌리기 changed_since).
     * 커밋 뒤 콜백에서도 recorder(스프링 프록시)를 거쳐 불러야 REQUIRES_NEW 가 걸려 저장된다. 롤백되면 기록하지 않는다.
     */
    private fun recordWhenCommitted(ctx: CoachToolContext, name: String, before: CoachActionService.State, result: Map<String, Any?>) {
        val rec = recorder ?: return
        fun record() = runCatching { rec.record(ctx.user, name, before, result, ctx.locale) }
            .onFailure { log.warn("[AI-AGENT] coach action record failed user={} tool={}: {}", ctx.user.id, name, it.message) }
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                object : org.springframework.transaction.support.TransactionSynchronization {
                    override fun afterCommit() { record() }
                },
            )
        } else {
            record()
        }
    }
}

class ToolArgumentException(message: String) : RuntimeException(message)

// ── 공통 ────────────────────────────────────────────────────────────────────────────────────

private fun obj(properties: Map<String, Any>, required: List<String> = emptyList()): Map<String, Any> =
    buildMap {
        put("type", "OBJECT")
        put("properties", properties)
        if (required.isNotEmpty()) put("required", required)
    }

private fun prop(type: String, description: String, enum: List<String>? = null): Map<String, Any> =
    buildMap {
        put("type", type)
        put("description", description)
        if (enum != null) put("enum", enum)
    }

private fun arrProp(description: String, itemEnum: List<String>): Map<String, Any> =
    mapOf("type" to "ARRAY", "description" to description, "items" to mapOf("type" to "STRING", "enum" to itemEnum))

private fun JsonNode.intArg(name: String, default: Int, range: IntRange): Int {
    val v = get(name)
    if (v == null || v.isNull) return default
    val n = if (v.isNumber) v.asInt() else v.asText().trim().toIntOrNull() ?: throw ToolArgumentException("$name must be a number")
    return n.coerceIn(range)
}

private fun JsonNode.textArg(name: String, maxLength: Int = 200): String? =
    get(name)?.takeIf { !it.isNull }?.asText()?.trim()?.takeIf { it.isNotEmpty() }?.take(maxLength)

private fun JsonNode.requireText(name: String, maxLength: Int = 200): String =
    textArg(name, maxLength) ?: throw ToolArgumentException("$name is required")

internal fun kg(v: Double): String = com.richjun.liftupai.domain.reco3.engine.ReasonText.kgNumber(v)

/**
 * 추천 v3 처방 하나를 모델이 그대로 인용할 사실로(get_today_workout·explain_recommendation 공용).
 * 무게는 표기 단위 그대로 — PER_HAND 는 한 손 무게, ASSIST 는 보조 무게(클수록 쉬움).
 */
internal fun reco3ExerciseFacts(rx: com.richjun.liftupai.domain.reco3.engine.ExerciseRx, name: String): Map<String, Any?> = linkedMapOf(
    "exercise_id" to rx.exerciseId,
    "name" to name,
    "sets" to rx.sets,
    "reps" to "${rx.targetReps}",
    "rep_range" to "${rx.repLo}-${rx.repHi}",
    "target_seconds" to rx.targetSeconds,
    "suggested_kg" to rx.loadKg?.let { kg(it) },
    "load_unit" to rx.loadUnit.name,
    "weight_note" to when (rx.loadUnit) {
        com.richjun.liftupai.domain.reco3.engine.LoadUnit.PER_HAND -> "kg per hand (each dumbbell)"
        com.richjun.liftupai.domain.reco3.engine.LoadUnit.ASSIST -> "assistance kg (more = easier)"
        com.richjun.liftupai.domain.reco3.engine.LoadUnit.STACK -> "machine stack pin"
        else -> null
    },
    "rest_seconds" to rx.restSeconds,
    "warmup_sets" to rx.warmups.map { "${kg(it.loadKg)}kg x ${it.reps}" }.takeIf { it.isNotEmpty() },
    "why" to rx.reason.text,
    "catch_up" to rx.catchUp.takeIf { it },
).filterValues { it != null }

/** Epley 추정 1RM (1회면 그대로). 12회 넘는 세트는 추정이 틀어지므로 null */
internal fun estimatedOneRm(weight: Double, reps: Int): Double? = when {
    weight <= 0 || reps <= 0 -> null
    reps == 1 -> weight
    reps > 12 -> null
    else -> weight * (1 + reps / 30.0)
}

private fun dayLabel(date: java.time.LocalDate, locale: String): String =
    "$date (${date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.forLanguageTag(locale))})"

// ── 읽기 도구 ───────────────────────────────────────────────────────────────────────────────

@Component
@org.springframework.transaction.annotation.Transactional(readOnly = true)
class RecentWorkoutsTool(
    private val sessionRepository: WorkoutSessionRepository,
    private val workoutExerciseRepository: WorkoutExerciseRepository,
    private val setRepository: ExerciseSetRepository,
    private val localization: ExerciseCatalogLocalizationService,
) : CoachTool {
    override val name = "get_recent_workouts"
    override val mutating = false
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "The user's recent workout sessions with every exercise and the sets they actually completed (weight x reps). " +
            "Includes the workout running now and workouts left without pressing finish — see each session's status. " +
            "Use for questions about what they did, how a session went, consistency, 'my record disappeared', or before giving feedback on their training.",
        "parameters" to obj(mapOf(
            "days" to prop("INTEGER", "How many days back to look (1-90). Default 14."),
            "limit" to prop("INTEGER", "Max sessions to return (1-10). Default 6."),
        )),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val days = args.intArg("days", 14, 1..90)
        val limit = args.intArg("limit", 6, 1..10)
        // 끝내기를 안 누른 운동도 한 세트라도 했으면 보여 준다. 완료한 것만 보던 때는 10세트를 하고 새로 시작하게 된 사람이 "기록이 사라졌다"고
        // 하자 저장된 기록을 두고 "기록이 없다, 완료 버튼을 안 누른 것 같다"고 답했다(2026-12-17 유료 사용자 524)
        val candidates = sessionRepository.findByUserAndStartTimeAfter(ctx.user, AppTime.utcNow().minusDays(days.toLong()))
            .filter { it.status == SessionStatus.COMPLETED || it.status == SessionStatus.ABANDONED || it.status == SessionStatus.IN_PROGRESS }
            .sortedByDescending { it.startTime }
            .take(limit * 3)
        val exercises = if (candidates.isEmpty()) emptyList() else workoutExerciseRepository.findBySessionIdInWithExercise(candidates.map { it.id })
        val sets = if (exercises.isEmpty()) emptyMap() else setRepository.findByWorkoutExerciseIdIn(exercises.map { it.id }).groupBy { it.workoutExercise.id }
        val bySession = exercises.groupBy { it.session.id }
        fun doneSets(s: WorkoutSession) = bySession[s.id].orEmpty().flatMap { sets[it.id].orEmpty() }.filter { it.completed }
        val sessions = candidates.filter { it.status == SessionStatus.COMPLETED || doneSets(it).isNotEmpty() }.take(limit)
        if (sessions.isEmpty()) return mapOf("ok" to true, "days" to days, "sessions" to emptyList<Any>(), "note" to "no workouts in this period")
        val names = localization.translationMap(exercises.map { it.exercise }.distinctBy { it.id }, ctx.locale)
        val unfinished = sessions.any { it.status == SessionStatus.ABANDONED }
        return listOfNotNull(
            "ok" to true,
            "days" to days,
            "unit" to "kg",
            if (unfinished) "note" to "Sets of a session left unfinished ARE saved and are used for their next weights. If they say a record disappeared, check these first and " +
                "tell them exactly which sets are saved. The screen starts empty when a new workout is started over a running one. Never say nothing was recorded." else null,
            "sessions" to sessions.map { s ->
                val date = AppTime.toUserLocalDate(s.startTime, ctx.zoneId)
                mapOf(
                    "date" to dayLabel(date, ctx.locale),
                    "status" to when (s.status) {
                        SessionStatus.COMPLETED -> "finished"
                        SessionStatus.IN_PROGRESS -> "running now"
                        else -> "left unfinished (sets are saved)"
                    },
                    "days_ago" to java.time.temporal.ChronoUnit.DAYS.between(date, AppTime.toUserLocalDate(AppTime.utcNow(), ctx.zoneId)),
                    "minutes" to s.duration,
                    "total_volume_kg" to (s.totalVolume ?: doneSets(s).takeIf { s.status != SessionStatus.COMPLETED }?.sumOf { it.weight * it.reps })?.roundToInt(),
                    "exercises" to bySession[s.id].orEmpty().sortedBy { it.orderInSession }.mapNotNull { we ->
                        val done = sets[we.id].orEmpty().filter { it.completed }.sortedBy { it.setNumber }
                        if (done.isEmpty()) return@mapNotNull null
                        mapOf(
                            "name" to localization.displayName(we.exercise, ctx.locale, names),
                            "sets" to done.take(8).joinToString(", ") { if (it.weight > 0) "${kg(it.weight)}x${it.reps}" else "${it.reps} reps" },
                        )
                    },
                )
            },
        ).toMap()
    }
}

@Component
@org.springframework.transaction.annotation.Transactional(readOnly = true)
class ExerciseHistoryTool(
    private val searchIndex: ExerciseSearchIndexService,
    private val exerciseRepository: ExerciseRepository,
    private val workoutExerciseRepository: WorkoutExerciseRepository,
    private val setRepository: ExerciseSetRepository,
    private val localization: ExerciseCatalogLocalizationService,
) : CoachTool {
    override val name = "get_exercise_history"
    override val mutating = false
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "History of ONE exercise for this user over the last 6 months: per session the best set and estimated 1RM, plus their best ever. " +
            "Use for 'how is my bench going', 'what weight should I do for squats next', plateau or PR questions.",
        "parameters" to obj(mapOf(
            "exercise" to prop("STRING", "Exercise name in any language, e.g. 'bench press', '스쿼트', 'デッドリフト'."),
        ), listOf("exercise")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val query = args.requireText("exercise", 80)
        val candidates = searchIndex.engine().search(query, locale = ctx.locale).take(8).map { it.doc.id }
        if (candidates.isEmpty()) return mapOf("ok" to true, "found" to false, "note" to "no exercise matches '$query'")
        // 이름이 비슷한 후보 중 실제로 해 본 운동을 고른다(검색 1위가 처음 보는 변형일 수 있다)
        val performed = workoutExerciseRepository.findRecentExerciseIds(ctx.user.id, org.springframework.data.domain.PageRequest.of(0, 200)).toSet()
        val exerciseId = candidates.firstOrNull { it in performed } ?: candidates.first()
        val exercise = exerciseRepository.findById(exerciseId).orElse(null)
            ?: return mapOf("ok" to true, "found" to false)
        val names = localization.translationMap(listOf(exercise), ctx.locale)
        val display = localization.displayName(exercise, ctx.locale, names)
        val sets = setRepository.findCompletedSetsByUserAndExercise(ctx.user.id, exerciseId, AppTime.utcNow().minusDays(180))
        if (sets.isEmpty()) return mapOf("ok" to true, "found" to true, "exercise" to display, "sessions" to emptyList<Any>(), "note" to "they have no completed sets of this exercise in the last 6 months")
        val bySession = sets.groupBy { it.workoutExercise.session }
            .entries.sortedByDescending { it.key.startTime }
        val sessions = bySession.take(8).map { (session, s) ->
            val best = s.maxWith(compareBy({ it.weight }, { it.reps }))
            mapOf(
                "date" to dayLabel(AppTime.toUserLocalDate(session.startTime, ctx.zoneId), ctx.locale),
                "sets_done" to s.size,
                "best_set" to if (best.weight > 0) "${kg(best.weight)}kg x ${best.reps}" else "${best.reps} reps",
                "est_1rm_kg" to estimatedOneRm(best.weight, best.reps)?.let { kg((it * 2).roundToInt() / 2.0) },
            )
        }
        val top = sets.maxWith(compareBy({ it.weight }, { it.reps }))
        val bestE1rm = sets.mapNotNull { estimatedOneRm(it.weight, it.reps) }.maxOrNull()
        return mapOf(
            "ok" to true,
            "found" to true,
            "exercise" to display,
            "exercise_id" to exerciseId,
            "sessions_in_6_months" to bySession.size,
            "recent_sessions" to sessions,
            "heaviest_set" to "${kg(top.weight)}kg x ${top.reps} (${AppTime.toUserLocalDate(top.workoutExercise.session.startTime, ctx.zoneId)})",
            "best_est_1rm_kg" to bestE1rm?.let { kg((it * 2).roundToInt() / 2.0) },
        )
    }
}

@Component
@org.springframework.transaction.annotation.Transactional(readOnly = true)
class TodayWorkoutTool(
    private val userPlanService: UserPlanService,
    private val exerciseRepository: ExerciseRepository,
    private val localization: ExerciseCatalogLocalizationService,
    private val trainingContext: com.richjun.liftupai.domain.workout.service.UserTrainingContextResolver,
    /** 추천 v3 사용자는 엔진 처방을 그대로(앱 하루 화면과 같은 숫자 + 이유). 없으면 v2 */
    private val reco3Switch: com.richjun.liftupai.domain.reco3.facade.Reco3Switch? = null,
    private val reco3Facade: com.richjun.liftupai.domain.reco3.facade.Reco3Facade? = null,
    /** 오늘(현지) 이미 끝낸 운동이 있으면 아래 Day 는 '다음 운동'이라고 알린다(12-14 524 "DAY2は明日でしょ") */
    private val sessionRepository: WorkoutSessionRepository? = null,
    /** 지금 하고 있는 운동이 있으면 알린다 — 새로 시작하라고 하지 않게 */
    private val workoutSessionService: com.richjun.liftupai.domain.workout.service.WorkoutSessionService? = null,
) : CoachTool {
    override val name = "get_today_workout"
    override val mutating = false
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "Today's session from the user's active plan: each exercise with sets, rep range, suggested weight and rest. " +
            "Bodyweight exercises also carry harder_variant / easier_variant (the next step of the progression they can do with their equipment). " +
            "Use when they ask what to do today or want changes to today's session. " +
            "If already_trained_today is true they finished a workout today and this is their NEXT session, for their next training day. " +
            "If workout_running_now is present they are in the middle of a workout.",
        "parameters" to obj(emptyMap()),
    )

    /** 오늘(현지) 이미 끝낸 운동 — 플랜 Day 는 끝나는 순간 다음으로 넘어가 '오늘 운동'이 사실은 다음 운동이 된다 */
    private fun withTrainedToday(ctx: CoachToolContext, result: Map<String, Any?>): Map<String, Any?> {
        workoutSessionService?.runningDoneSets(ctx.user.id)?.let { done ->
            return result + mapOf(
                "workout_running_now" to mapOf("sets_done" to done),
                "note" to "They are in the middle of a workout. To go on they open Home → Continue; starting a workout again would begin a new empty one, so never tell them to start it.",
            )
        }
        val repo = sessionRepository ?: return result
        val done = runCatching { com.richjun.liftupai.domain.ai.service.TrainedToday.latest(repo, ctx.user, ctx.zoneId) }
            .onFailure { LoggerFactory.getLogger(javaClass).warn("[AI-AGENT] trained-today check failed user={}: {}", ctx.user.id, it.message) }
            .getOrNull() ?: return result
        return result + mapOf(
            "already_trained_today" to true,
            "finished_today" to mapOf("minutes" to done.duration, "total_volume_kg" to done.totalVolume?.roundToInt()),
            "note" to "They already finished a workout today. The exercises below are their NEXT session (Day ${result["day"]}) for their next " +
                "training day — do not tell them to do it today unless they ask to train again; today is for recovery.",
        )
    }

    /** 맨몸 변형 사다리의 한 단계 위·아래(그 사람의 도구로 할 수 있는 것만). 사다리에 없는 운동이면 빈 맵 */
    private fun ladderHints(exerciseIds: List<Long>, ctx: CoachToolContext, loaded: Reco3Loaded? = null): Map<Long, Map<String, Any?>> {
        val today = if (loaded == null) exerciseRepository.findAllById(exerciseIds) else exerciseIds.mapNotNull(loaded.exercises::get)
        val exercises = today.filter { com.richjun.liftupai.domain.workout.util.BodyweightLadder.ladderOf(it.slug) != null }
        if (exercises.isEmpty()) return emptyMap()
        val equipment = loaded?.ctx?.equipment ?: runCatching { trainingContext.resolve(ctx.user.id).equipment }.getOrDefault(emptySet())
        val blocked = loaded?.input?.blockedExerciseIds.orEmpty()
        val bySlug = HashMap<String, com.richjun.liftupai.domain.workout.entity.Exercise?>()
        loaded?.exercises?.values?.associateByTo(bySlug) { it.slug }
        fun load(slug: String) = if (loaded != null) bySlug[slug] else bySlug.getOrPut(slug) { exerciseRepository.findBySlug(slug) }
        fun canDo(slug: String): Boolean {
            val ex = load(slug) ?: return false
            return ex.id !in blocked && ex.isPlanEligible && com.richjun.liftupai.domain.workout.util.ExerciseRequirements.allows(ex, equipment)
        }
        val variants = exercises.associate { ex ->
            ex.id to listOf(
                "harder_variant" to com.richjun.liftupai.domain.workout.util.BodyweightLadder.harder(ex.slug, ::canDo)?.let(::load),
                "easier_variant" to com.richjun.liftupai.domain.workout.util.BodyweightLadder.easier(ex.slug, ::canDo)?.let(::load),
            )
        }
        val names = localization.translationMap(variants.values.flatMap { v -> v.mapNotNull { it.second } }, ctx.locale)
        return variants.mapValues { (_, v) ->
            v.filter { it.second != null }.associate { (key, ex) -> key to mapOf("exercise_id" to ex!!.id, "name" to localization.displayName(ex, ctx.locale, names)) }
        }
    }

    /**
     * 추천 v3: 앱 하루 화면과 같은 엔진 처방(오늘 Day = 회전 순서 또는 사용자가 고른 Day). 숫자는 엔진 값 그대로, 이유 문장 포함.
     * 무엇이든 실패하면 null(ERROR 로그) → v2 로 답한다. 예외를 밖으로 던지지 않는다(채팅 트랜잭션 보호).
     */
    private fun reco3Today(ctx: CoachToolContext, planName: String, facade: com.richjun.liftupai.domain.reco3.facade.Reco3Facade): Map<String, Any?>? = try {
        val loaded = facade.load(ctx.user.id, ctx.locale)
        val dayNumber = facade.effectiveDay(loaded)
        val day = dayNumber?.let { loaded.day(it) }
        if (day == null) null else {
            val r = facade.sessionOf(loaded, day.dayNumber)
            val ladder = runCatching { ladderHints(r.session.exercises.map { it.exerciseId }, ctx, r.loaded) }.getOrDefault(emptyMap())
            mapOf(
                "ok" to true,
                "has_plan" to true,
                "plan" to planName,
                "day" to day.dayNumber,
                "day_name" to day.name,
                "why_this_day" to r.session.dayReason.text,
                "estimated_minutes" to r.session.estimatedMinutes,
                "deload_week" to false,
                "engine" to "v3",
                "exercises" to r.session.exercises.map { rx -> reco3ExerciseFacts(rx, r.loaded.name(rx.exerciseId)) + ladder[rx.exerciseId].orEmpty() },
            )
        }
    } catch (e: Exception) {
        LoggerFactory.getLogger(javaClass).error("[RECO3] get_today_workout failed → v2 user={}", ctx.user.id, e)
        null
    }

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val plan = userPlanService.getActivePlan(ctx.user.id)
            ?: return mapOf("ok" to true, "has_plan" to false, "note" to "no active plan — suggest choosing one (OPEN_PLAN)")
        if (reco3Switch?.isV3(ctx.user.id) == true && reco3Facade != null) {
            reco3Today(ctx, plan.planName, reco3Facade)?.let { return withTrainedToday(ctx, it) }
        }
        // v2(또는 v3 실패): 저장된 플랜 + 예전 추천
        val day = userPlanService.getDayWorkoutV2(ctx.user.id, plan.currentDay, locale = ctx.locale)
        val ladder = runCatching { ladderHints(day.exercises.map { it.exerciseId }, ctx) }
            .onFailure { LoggerFactory.getLogger(javaClass).warn("[AI-AGENT] ladder hints failed user={}: {}", ctx.user.id, it.message) }
            .getOrDefault(emptyMap())
        return withTrainedToday(ctx, mapOf(
            "ok" to true,
            "has_plan" to true,
            "plan" to plan.planName,
            "day" to day.dayNumber,
            "day_name" to day.dayName,
            "estimated_minutes" to day.estimatedDuration,
            "deload_week" to day.isDeloadWeek,
            "exercises" to day.exercises.map { e ->
                mapOf(
                    "exercise_id" to e.exerciseId,
                    "name" to e.exerciseName,
                    "sets" to e.sets,
                    "reps" to if (e.minReps == e.maxReps) "${e.minReps}" else "${e.minReps}-${e.maxReps}",
                    "suggested_kg" to e.suggestedWeight?.takeIf { it > 0 }?.let { kg(it) },
                    "rest_seconds" to e.restSeconds,
                ) + ladder[e.exerciseId].orEmpty()
            },
        ))
    }
}

@Component
@org.springframework.transaction.annotation.Transactional(readOnly = true)
class PlanOverviewTool(private val userPlanService: UserPlanService) : CoachTool {
    override val name = "get_plan_overview"
    override val mutating = false
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "The user's whole active workout plan: name, split, every day and how many times each day was completed.",
        "parameters" to obj(emptyMap()),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        if (userPlanService.getActivePlan(ctx.user.id) == null) return mapOf("ok" to true, "has_plan" to false)
        val d = userPlanService.getPlanDashboard(ctx.user.id, ctx.locale)
        return mapOf(
            "ok" to true,
            "has_plan" to true,
            "plan" to d.planName,
            "split" to d.splitType,
            "current_day" to d.currentDay,
            "total_days" to d.totalDays,
            "workouts_completed_in_plan" to d.totalWorkoutsCompleted,
            "days" to d.days.map { mapOf("day" to it.dayNumber, "name" to it.dayName, "minutes" to it.estimatedDuration) },
        )
    }
}

@Component
@org.springframework.transaction.annotation.Transactional(readOnly = true)
class RecoveryTool(private val recoveryService: RecoveryService) : CoachTool {
    override val name = "get_recovery_status"
    override val mutating = false
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "Estimated recovery % of each muscle group from their recent training. Use for 'can I train legs today', soreness, or which muscles are fresh.",
        "parameters" to obj(emptyMap()),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val status = recoveryService.getRecoveryStatus(ctx.user.id, ctx.locale)
        return mapOf(
            "ok" to true,
            "muscles" to status.muscles.sortedBy { it.recoveryPercentage }.map {
                mapOf("muscle" to it.name, "recovery_pct" to it.recoveryPercentage, "last_worked" to it.lastWorked, "status" to it.status)
            },
        )
    }
}

@Component
@org.springframework.transaction.annotation.Transactional(readOnly = true)
class NutritionTodayTool(private val nutritionContextService: NutritionContextService) : CoachTool {
    override val name = "get_nutrition_today"
    override val mutating = false
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "What the user logged eating today (meals, each with its meal_log_id for delete_meal_log) and, when appropriate, " +
            "calories and macros vs their targets.",
        "parameters" to obj(emptyMap()),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val c = nutritionContextService.buildTodayContext(ctx.user)
        val meals = c.mealsByType.mapKeys { it.key.name.lowercase() }
            .mapValues { (_, logs) -> logs.joinToString(" / ") { it.foods.take(80) } }
            .filterValues { it.isNotBlank() }
        // 지난 대화의 log_meal 결과(id)는 다음 요청에 안 남는다 — 오늘 기록마다 id 를 줘야 "아까 그거 지워"를 맞게 지운다(2026-11-23 대표 테스트:
        // 모델이 id 를 지어내 delete_meal_log 가 실패했다)
        val logs = c.mealsByType.entries.flatMap { (type, list) -> list.map { type to it } }.sortedBy { it.second.timestamp }.take(12)
        fun entries(withKcal: Boolean) = logs.map { (type, m) ->
            buildMap {
                put("meal_log_id", m.id); put("meal_type", type.name.lowercase()); put("foods", m.foods.take(60))
                if (withKcal) put("kcal", m.calories)
            }
        }
        // 취약 사용자(미성년·저체중·섭식장애 신호)에게는 목표·섭취 칼로리 숫자를 주지 않는다 — 단발 경로와 같은 규칙
        if (ctx.risk.noIntakeNumbers) return mapOf("ok" to true, "meals_logged" to meals, "meal_logs" to entries(false), "numbers" to "withheld for safety")
        return mapOf(
            "ok" to true,
            "meals_logged" to meals,
            "meal_logs" to entries(true),
            "consumed_kcal" to c.consumedKcal,
            "target_kcal" to c.targetKcal,
            "remaining_kcal" to c.remainingKcal,
            "protein_g" to "${c.consumedMacros.protein}/${c.targetMacros.protein}",
            "carbs_g" to "${c.consumedMacros.carbs}/${c.targetMacros.carbs}",
            "fat_g" to "${c.consumedMacros.fat}/${c.targetMacros.fat}",
            "workout_burned_kcal" to c.workoutBurnedKcal,
        )
    }
}

@Component
@org.springframework.transaction.annotation.Transactional(readOnly = true)
class ProgressStatsTool(private val statsService: StatsService) : CoachTool {
    override val name = "get_progress_stats"
    override val mutating = false
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "Training totals for the last week or month (workouts, minutes, volume, current streak) and their personal records.",
        "parameters" to obj(mapOf(
            "period" to prop("STRING", "week or month. Default week.", listOf("week", "month")),
        )),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val period = args.textArg("period")?.lowercase()?.takeIf { it in setOf("week", "month") } ?: "week"
        val o = statsService.getOverview(ctx.user.id, period)
        val prs = statsService.getPersonalRecords(ctx.user.id).records.take(8)
        return mapOf(
            "ok" to true,
            "period" to period,
            "workouts" to o.totalWorkouts,
            "total_minutes" to o.totalDuration,
            "total_volume_kg" to o.totalVolume.roundToInt(),
            "streak_days" to o.streak,
            "personal_records" to prs.map { "${it.exerciseName}: ${kg(it.weight)}kg x ${it.reps} (${it.date.take(10)})" },
        )
    }
}

@Component
@org.springframework.transaction.annotation.Transactional(readOnly = true)
class SearchExercisesTool(
    private val searchIndex: ExerciseSearchIndexService,
) : CoachTool {
    override val name = "search_exercises"
    override val mutating = false
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "Search the exercise catalog (any language, names or intents like 'knee-friendly leg exercise', 'dumbbell chest'). " +
            "Returns exercise_id values — use one with swap_exercise_in_plan or add_exercise_to_workout.",
        "parameters" to obj(mapOf(
            "query" to prop("STRING", "What to look for."),
        ), listOf("query")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        if (ctx.searchCalls.incrementAndGet() > MAX_SEARCHES_PER_REPLY) {
            return mapOf(
                "ok" to false, "error" to "search_limit",
                "detail" to "You already searched $MAX_SEARCHES_PER_REPLY times in this reply. Do not search again. Pick the best fitting exercise " +
                    "from the earlier results and call swap_exercise_in_plan or add_exercise_to_workout, or name 2-3 of those options to the user and ask which one they want.",
            )
        }
        val query = args.requireText("query", 80)
        val hits = searchIndex.engine().search(query, locale = ctx.locale).take(6)
        return mapOf(
            "ok" to true,
            "results" to hits.map { h ->
                val d = h.doc
                mapOf(
                    "exercise_id" to d.id,
                    "name" to (d.names[ctx.locale] ?: d.names["en"] ?: d.slug),
                    "equipment" to d.equipment?.name?.lowercase(),
                    "muscles" to d.muscleGroups.map { it.name.lowercase() },
                )
            },
        )
    }
}

// ── 행동 도구 ───────────────────────────────────────────────────────────────────────────────

@Component
class SwapExerciseTool(
    private val userPlanService: UserPlanService,
    private val exerciseRepository: ExerciseRepository,
    private val localization: ExerciseCatalogLocalizationService,
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private val workoutSessionService: com.richjun.liftupai.domain.workout.service.WorkoutSessionService? = null,
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private val reco3Switch: com.richjun.liftupai.domain.reco3.facade.Reco3Switch? = null,
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private val reco3Facade: com.richjun.liftupai.domain.reco3.facade.Reco3Facade? = null,
) : CoachTool {
    private val log = LoggerFactory.getLogger(javaClass)

    override val name = "swap_exercise_in_plan"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "CHANGES THE USER'S PLAN: replaces one exercise of their active plan with another (every day it appears). " +
            "Only when the user asked for this swap or agreed to your proposal. Get from_exercise_id from get_today_workout or " +
            "get_plan_overview and to_exercise_id from search_exercises. The server refuses swaps that clash with their injuries, equipment or level.",
        "parameters" to obj(mapOf(
            "from_exercise_id" to prop("INTEGER", "exercise_id currently in the plan"),
            "to_exercise_id" to prop("INTEGER", "exercise_id to put in its place"),
        ), listOf("from_exercise_id", "to_exercise_id")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val from = args.firstPositiveLong("from_exercise_id", "old_exercise_id", "current_exercise_id", "exercise_id", "from")
            ?: throw ToolArgumentException("from_exercise_id is required")
        val to = args.firstPositiveLong("to_exercise_id", "new_exercise_id", "replacement_exercise_id", "target_exercise_id", "to")
            ?: throw ToolArgumentException("to_exercise_id is required")
        val exercises = exerciseRepository.findAllById(listOf(from, to)).associateBy { it.id }
        val names = localization.translationMap(exercises.values, ctx.locale)
        fun nameOf(id: Long) = exercises[id]?.let { localization.displayName(it, ctx.locale, names) } ?: "#$id"
        // 같은 날에 대체 운동이 이미 있으면 서비스는 그날을 건너뛴다 — 오늘 세션이 실제로 바뀌었는지 따로 알려 준다
        fun todayIds(): Set<Long> = try {
            userPlanService.getActivePlan(ctx.user.id)?.let { plan ->
                userPlanService.getDayWorkout(ctx.user.id, plan.currentDay, locale = ctx.locale).exercises.map { it.exerciseId }.toSet()
            }.orEmpty()
        } catch (e: Exception) { emptySet() }
        // 모델이 보는 id 는 화면의 종목이다 — 플랜에는 원래 종목이 들어 있거나(엔진이 바꿔 보여 줌), 하던 운동에만 있을 수 있다
        val planFrom = userPlanService.planExerciseFor(ctx.user.id, from)
        val running = workoutSessionService?.runningSession(ctx.user.id)?.takeIf { workoutSessionService.sessionHasExercise(it.id, from) }
        if (planFrom == null && running != null) {
            val target = exercises[to] ?: return mapOf("ok" to false, "error" to "unknown_exercise", "detail" to "no such to_exercise_id; use one from search_exercises")
            userPlanService.additionRefusal(ctx.user.id, target)?.let { return mapOf("ok" to false, "error" to "refused", "detail" to it) }
            val swapped = swapRunning(ctx, running, from, target, nameOf(from), nameOf(to))
            return mapOf("ok" to (swapped["running_workout_changed"] == true), "changed" to (swapped["running_workout_changed"] == true),
                "plan_changed" to false, "from" to nameOf(from), "to" to nameOf(to)) + swapped
        }
        // 거절될 교체는 서비스에 넘기기 전에 거른다 — 트랜잭션 메서드가 던지면 잡아도 채팅 전체가 500(2026-11-23 운영)
        userPlanService.substitutionRefusal(ctx.user.id, planFrom ?: from, to)?.let { refusal ->
            return if (refusal.noActivePlan) mapOf("ok" to false, "error" to "no_active_plan")
            else mapOf("ok" to false, "error" to "refused", "detail" to refusal.reason)
        }
        val before = todayIds()
        return try {
            val replaced = userPlanService.substituteExerciseInActivePlan(ctx.user.id, planFrom ?: from, to)
            val after = todayIds()
            val todayChanged = from in before && from !in after && to in after
            buildMap {
                put("ok", true); put("changed", true); put("replaced_rows", replaced)
                put("from", nameOf(from)); put("to", nameOf(to)); put("today_session_changed", todayChanged)
                if (from in before && !todayChanged) put("note", "today's session already had ${nameOf(to)}, so today's session was left as is; other days were changed")
                put("to_revert", "If they want the old exercise back, call undo_last_coach_change. Swapping back would also change days that already had ${nameOf(to)}.")
                exercises[to]?.takeIf { running != null }?.let { putAll(swapRunning(ctx, running!!, from, it, nameOf(from), nameOf(to))) }
            }
        } catch (e: com.richjun.liftupai.global.exception.BadRequestException) {
            mapOf("ok" to false, "error" to "refused", "detail" to e.message)
        } catch (e: com.richjun.liftupai.global.exception.ResourceNotFoundException) {
            mapOf("ok" to false, "error" to "no_active_plan")
        }
    }

    /**
     * 플랜과 별개로, 지금 하고 있는 운동의 그 자리도 바꾼다. 앱은 휴대폰에 저장한 목록으로 이어가므로 플랜만 바꾸면 화면엔 예전 종목이 남는다.
     * 2026-12-17 유료 사용자(524)는 "바꿨다"는 답을 듣고 돌아갔다가 예전 종목을 보고, 직접 바꾸려다 막혀 새로 시작했고 10세트가 화면에서 사라졌다.
     */
    internal fun swapRunning(
        ctx: CoachToolContext, session: WorkoutSession, from: Long,
        to: com.richjun.liftupai.domain.workout.entity.Exercise, fromName: String, toName: String,
    ): Map<String, Any?> {
        val service = workoutSessionService ?: return emptyMap()
        if (!service.canSwapInSession(session.id, from, to.id)) {
            return mapOf("running_workout_changed" to false,
                "running_note" to "The workout running now keeps $fromName: they already did a set of it, or $toName is already in this workout.")
        }
        if (!com.richjun.liftupai.domain.ai.dto.ToolUseCompat.continuesRunningWorkout(ctx.appVersion)) {
            return mapOf("running_workout_changed" to false,
                "running_note" to "IMPORTANT: a workout is running and this app version still shows $fromName on the workout screen. Say so in one short sentence: go back with Home → Continue " +
                    "(not a new start), tap the swap icon on $fromName and choose \"$toName\".")
        }
        // 화면이 종목을 받은 뒤 채우는 처방(GET /reco/exercises/{id}/rx)과 같은 엔진 값 — 말한 숫자와 화면이 어긋나지 않게
        val rx = if (reco3Switch?.isV3(ctx.user.id) == true) runCatching { reco3Facade?.exercise(ctx.user.id, to.id, ctx.locale, record = false)?.rx }
            .onFailure { log.warn("[AI-AGENT] rx for swapped exercise failed user={} exercise={}: {}", ctx.user.id, to.id, it.toString()) }.getOrNull() else null
        val swapped = service.swapCoachExercise(session, from, to, rx?.sets ?: 3, rx?.targetSeconds ?: rx?.targetReps ?: 10, rx?.loadKg ?: 0.0) != null
        return mapOf("running_workout_changed" to swapped,
            "running_note" to if (swapped) "The workout screen shows $toName in the same place when they go back (Home → Continue)." else "The workout running now keeps $fromName.")
    }
}

/**
 * 종목을 오늘 운동에 넣는다 — 운동 중이면 진행 중인 세션에, 아니면 플랜의 오늘 Day 에.
 * 2026-12-15: 첫 유료 사용자(524)가 트레이너가 권한 바이시클 크런치를 "それワークアウトメニューに追加してよ"라고 했는데
 * 넣는 도구가 없어 '화면의 [종목 추가]에서 직접 넣으라'고만 했다. 그는 목록을 2분 넘게 뒤져 찾았다.
 */
@Component
class AddExerciseTool(
    private val userPlanService: UserPlanService,
    private val workoutSessionService: com.richjun.liftupai.domain.workout.service.WorkoutSessionService,
    private val exerciseRepository: ExerciseRepository,
    private val localization: ExerciseCatalogLocalizationService,
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private val reco3Switch: com.richjun.liftupai.domain.reco3.facade.Reco3Switch? = null,
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private val reco3Facade: com.richjun.liftupai.domain.reco3.facade.Reco3Facade? = null,
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private val userProfileRepository: com.richjun.liftupai.domain.user.repository.UserProfileRepository? = null,
) : CoachTool {
    private val log = LoggerFactory.getLogger(javaClass)

    override val name = "add_exercise_to_workout"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "CHANGES THE USER'S WORKOUT: adds one exercise. If a workout is running it goes into that running workout (this session only); " +
            "otherwise it is added to today's day of their plan and stays in the plan. When the user names another day of their plan " +
            "(\"put it in Day 4\", \"add it when Day 4 comes\", Day 4에 넣어줘, DAY4になったら追加して), pass plan_day: it is added to that day of the plan now " +
            "and stays there (also while a workout is running) — you can do this yourself, never send them to the plan screen for it. " +
            "Use when the user asks to add or include an exercise, or agrees to add the one you suggested. " +
            "Get exercise_id from search_exercises. The server refuses exercises that clash with their injuries, equipment or level.",
        "parameters" to obj(mapOf(
            "exercise_id" to prop("INTEGER", "exercise_id to add"),
            "sets" to prop("INTEGER", "Only if the user or you already named a number of sets (1-5)."),
            "reps" to prop("INTEGER", "Only if the user or you already named reps per set (1-30). For left-right exercises pass the number you told the user."),
            "also_in_plan" to prop("BOOLEAN", "true only when a workout is running AND the user wants it in their plan from now on."),
            "plan_day" to prop("INTEGER", "Only when the user names a specific day of their plan: that day's number (from get_plan_overview)."),
        ), listOf("exercise_id")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val id = args.firstPositiveLong("exercise_id", "exerciseId", "id", "to_exercise_id") ?: throw ToolArgumentException("exercise_id is required")
        val exercise = exerciseRepository.findById(id).orElse(null)
            ?: return mapOf("ok" to false, "error" to "unknown_exercise", "detail" to "no such exercise_id; use one from search_exercises")
        val label = localization.displayName(exercise, ctx.locale, localization.translationMap(listOf(exercise), ctx.locale))
        val sets = args.optionalInt("sets", 1..MAX_SETS)
        // 미성년·60세 이상의 복합 종목은 8회 아래로 넣지 않는다(엔진과 같은 규칙)
        val age = userProfileRepository?.findByUser_Id(ctx.user.id)?.orElse(null)?.age
        val minReps = if (com.richjun.liftupai.domain.reco3.engine.Rules.isCautiousAge(age) && com.richjun.liftupai.domain.workout.service.new.RecoRules.isCompound(exercise))
            com.richjun.liftupai.domain.reco3.engine.Progression.COMPOUND_MIN_REPS else 1
        val reps = args.optionalInt("reps", 1..MAX_REPS)?.coerceAtLeast(minReps)
        userPlanService.additionRefusal(ctx.user.id, exercise)?.let { return mapOf("ok" to false, "error" to "refused", "exercise" to label, "detail" to it) }

        // 사용자가 Day 를 말했으면 그 Day 에 — 운동 중이어도(2026-12-29 524: 다리 운동 중 "アブローラー DAY4 に入れてくれ" → 도구가 오늘·하던 운동에만
        // 넣을 수 있어 '플랜 설정에서 직접'이라 하고, "DAY4になったら追加して" 엔 지킬 장치 없이 '그때 꼭 넣겠다'고 약속했다)
        val planDay = args.firstPositiveLong("plan_day", "day", "day_number")?.toInt()
        val running = workoutSessionService.runningSession(ctx.user.id)
        if (planDay != null && (running == null || running.planDayNumber != planDay)) return addToPlanDay(ctx, exercise, label, sets, reps, planDay)
        return if (running != null) addToRunning(ctx, running, exercise, label, sets, reps, planDay != null || args.get("also_in_plan")?.asBoolean(false) == true)
        else addToPlanDay(ctx, exercise, label, sets, reps, null)
    }

    private fun addToRunning(
        ctx: CoachToolContext, session: com.richjun.liftupai.domain.workout.entity.WorkoutSession,
        exercise: com.richjun.liftupai.domain.workout.entity.Exercise, label: String, sets: Int?, reps: Int?, alsoInPlan: Boolean,
    ): Map<String, Any?> {
        if (workoutSessionService.sessionHasExercise(session.id, exercise.id)) {
            return mapOf("ok" to false, "error" to "already_in_workout", "exercise" to label,
                "detail" to "It is already in the running workout. For more sets they tap add set on that exercise.")
        }
        if (!com.richjun.liftupai.domain.ai.dto.ToolUseCompat.showsCoachAddedExercise(ctx.appVersion)) {
            return mapOf("ok" to false, "error" to "app_update_needed", "exercise" to label,
                "detail" to "A workout is running and this app version cannot receive exercises from chat. Tell them in one short sentence: on the workout screen tap add exercise, " +
                    "search for exactly \"$label\", and do ${sets ?: 2} sets. (Updating the app makes this work from chat.)")
        }
        // 화면이 종목을 받은 뒤 채우는 처방(GET /reco/exercises/{id}/rx)과 같은 엔진 값 — 말한 숫자와 화면이 어긋나지 않게
        val rx = if (reco3Switch?.isV3(ctx.user.id) == true) runCatching { reco3Facade?.exercise(ctx.user.id, exercise.id, ctx.locale, record = false)?.rx }
            .onFailure { log.warn("[AI-AGENT] rx for added exercise failed user={} exercise={}: {}", ctx.user.id, exercise.id, it.toString()) }.getOrNull() else null
        val timed = rx?.targetSeconds != null
        val n = sets ?: rx?.sets ?: 3
        val r = (if (timed) null else reps) ?: rx?.targetSeconds ?: rx?.targetReps ?: 10
        val load = loadFor(rx, r)
        workoutSessionService.addCoachExercise(session, exercise, n, r, load ?: 0.0)
        val inPlan = alsoInPlan && userPlanService.getActivePlan(ctx.user.id)
            ?.let { userPlanService.addExerciseToPlanDay(ctx.user.id, session.planDayNumber ?: it.currentDay, exercise, sets, reps.takeIf { !timed }) } == true
        return buildMap {
            put("ok", true); put("changed", true); put("plan_changed", inPlan)
            put("exercise", label); put("added_to", if (inPlan) "running workout and plan" else "running workout")
            put("sets", n); put(if (timed) "seconds" else "reps", r)
            load?.let { put("suggested_kg", kg(it)) }
            put("note", "It shows at the end of the list when they go back to the workout screen. If they change their mind they remove it there; undo_last_coach_change does not cover this.")
        }
    }

    /**
     * 엔진 무게는 [rx] 의 목표 횟수용이다. 더 많은 횟수를 넣으면 그만큼 낮춘다(Epley 로 환산해 아래 칸). 적은 횟수는 그대로(가벼운 쪽).
     * 보조 머신은 무게가 클수록 쉬워 그대로 둔다.
     */
    private fun loadFor(rx: com.richjun.liftupai.domain.reco3.engine.ExerciseRx?, reps: Int): Double? {
        val base = rx?.loadKg ?: return null
        if (rx.targetSeconds != null || reps <= rx.targetReps || rx.loadUnit == com.richjun.liftupai.domain.reco3.engine.LoadUnit.ASSIST) return base
        val wanted = base * (30 + rx.targetReps) / (30 + reps)
        return rx.loadSteps.lastOrNull { it <= wanted + 0.001 } ?: (kotlin.math.floor(wanted * 2) / 2)
    }

    /** 플랜의 [requested] Day(없으면 앱 홈이 보여 주는 오늘 Day) 끝에 넣는다 */
    private fun addToPlanDay(
        ctx: CoachToolContext, exercise: com.richjun.liftupai.domain.workout.entity.Exercise, label: String, sets: Int?, reps: Int?, requested: Int?,
    ): Map<String, Any?> {
        val plan = userPlanService.getActivePlan(ctx.user.id)
            ?: return mapOf("ok" to false, "error" to "no_active_plan", "exercise" to label, "detail" to "no plan and no running workout; suggest choosing a plan (OPEN_PLAN)")
        if (requested != null && requested !in 1..plan.totalDays) {
            return mapOf("ok" to false, "error" to "unknown_day", "exercise" to label,
                "detail" to "Their plan has Day 1-${plan.totalDays}. Check the day number with get_plan_overview.")
        }
        val shown = shownToday(ctx, plan.currentDay)
        val day = requested ?: shown
        if (!userPlanService.addExerciseToPlanDay(ctx.user.id, day, exercise, sets, reps)) {
            return mapOf("ok" to false, "error" to "already_in_workout", "exercise" to label, "detail" to "Day $day of their plan already has it.")
        }
        val after = userPlanService.getDayWorkout(ctx.user.id, day, locale = ctx.locale)
        val row = after.exercises.firstOrNull { it.exerciseId == exercise.id }
        return buildMap {
            put("ok", true); put("changed", true); put("exercise", label)
            put("added_to", "plan"); put("day", after.dayNumber); put("day_name", after.dayName)
            put("is_today", day == shown)
            if (row != null) { put("sets", row.sets); put("reps", if (row.minReps == row.maxReps) "${row.minReps}" else "${row.minReps}-${row.maxReps}"); put("exercises_that_day", after.exercises.map { it.exerciseName }) }
            // 첫 운동은 4종목·30분으로 줄여 보여 준다(FirstSessionRule) — 저장은 됐지만 오늘 화면엔 안 보일 수 있다
            else put("note", "Saved in the plan. Their very first session is kept short, so it appears from the next time they do Day ${after.dayNumber}.")
            if (day != shown) put("when", "It is in Day ${after.dayNumber} of the plan from now on, so it shows up whenever they do that day — nothing left to remember or promise.")
        }
    }

    /** 앱 홈이 보여 주는 오늘 Day — v3 면 엔진의 오늘 Day(저장값과 다를 수 있다, 12-23 524), 아니거나 실패하면 저장값 */
    private fun shownToday(ctx: CoachToolContext, stored: Int): Int {
        val facade = reco3Facade ?: return stored
        if (reco3Switch?.isV3(ctx.user.id) != true) return stored
        return runCatching { facade.effectiveDay(facade.load(ctx.user.id, ctx.locale)) }.getOrNull() ?: stored
    }

    private fun JsonNode.optionalInt(name: String, range: IntRange): Int? {
        val v = get(name)?.takeIf { !it.isNull } ?: return null
        val n = if (v.isNumber) v.asInt() else v.asText().trim().toIntOrNull() ?: return null
        return n.takeIf { it > 0 }?.coerceIn(range)
    }

    companion object {
        const val MAX_SETS = 5
        const val MAX_REPS = 30
    }
}

/**
 * 오늘 할 플랜 Day 를 바꾼다(앱의 PUT /plans/active/current-day 와 같은 동작 — 저장된 플랜 내용은 그대로).
 * 2026-11-13: 일본 상급 사용자(296)가 "오늘 풀 데이"라고 두 번 말했는데 트레이너가 "오늘은 푸시"라며 반박하고
 * '플랜 설정에서 바꾸라'고만 했다 — 순서는 사용자가 정하는 것이고, 말하면 바뀌어야 한다.
 */
@Component
class SetTodayWorkoutDayTool(
    private val userPlanService: UserPlanService,
    /**
     * 추천 v3 사용자는 앱 홈의 오늘 Day 가 저장된 current_day 와 다를 수 있다(회전 순서·48시간 회복). 2026-12-23 524:
     * 홈은 Day 5, 저장값은 이미 4 → "DAY4にしましょう" 에 도구가 '이미 오늘'이라며 아무것도 안 바꿨고, 코치는 홈에서 직접 누르라고 했다.
     */
    private val reco3Switch: com.richjun.liftupai.domain.reco3.facade.Reco3Switch? = null,
    private val reco3Facade: com.richjun.liftupai.domain.reco3.facade.Reco3Facade? = null,
) : CoachTool {
    override val name = "set_today_workout_day"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "CHANGES THE USER'S PLAN PROGRESS: makes another day of their active plan today's workout (e.g. Pull instead of Push). " +
            "The plan's content is not changed; after they finish it the plan continues from that day. " +
            "Use when the user says they want to (or will) train a different day of their plan today. Get day numbers from get_plan_overview.",
        "parameters" to obj(mapOf(
            "day" to prop("INTEGER", "day number from get_plan_overview"),
        ), listOf("day")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val plan = userPlanService.getActivePlan(ctx.user.id)
            ?: return mapOf("ok" to false, "error" to "no_active_plan", "detail" to "suggest choosing a plan (OPEN_PLAN)")
        val day = args.intArg("day", 0, 0..plan.totalDays.coerceAtLeast(1) + 1)
        if (day !in 1..plan.totalDays) throw ToolArgumentException("day must be between 1 and ${plan.totalDays}")
        val stored = plan.currentDay
        // 비교 기준은 사용자가 지금 앱에서 보는 오늘 Day. 저장값과 같아도 보이는 Day 가 다르면 앱의 Day 고르기와 똑같이 저장한다
        // (고른 시각이 남아야 v3 가 그 Day 를 오늘로 본다)
        val previous = shownToday(ctx, stored)
        if (day != previous || day != stored) {
            userPlanService.setCurrentDay(ctx.user.id, com.richjun.liftupai.domain.workout.dto.request.SetCurrentDayRequest(day))
        }
        val today = userPlanService.getDayWorkout(ctx.user.id, day, locale = ctx.locale)
        return buildMap {
            put("ok", true)
            put("changed", day != previous)
            put("previous_day", previous)
            put("day", today.dayNumber)
            put("day_name", today.dayName)
            put("estimated_minutes", today.estimatedDuration)
            put("exercises", today.exercises.map { it.exerciseName })
            if (day == previous) put("note", "that day was already today's workout")
        }
    }

    /** 앱 홈이 보여 주는 오늘 Day — v3 면 엔진의 오늘 Day, 아니거나 실패하면 저장값 */
    private fun shownToday(ctx: CoachToolContext, stored: Int): Int {
        val facade = reco3Facade ?: return stored
        if (reco3Switch?.isV3(ctx.user.id) != true) return stored
        return runCatching { facade.effectiveDay(facade.load(ctx.user.id, ctx.locale)) }.getOrNull() ?: stored
    }
}

/**
 * 보유 장비를 바꾸고 활성 플랜을 그 장비에 맞춘다(이제 없는 장비가 필요한 종목만 같은 부위의 할 수 있는 종목으로).
 * 앱 프로필의 장비 저장과 같은 경로(updateProfileV4) + UserPlanService.refitActivePlanToEquipment.
 * 2026-11-13: 일본 실가입 304 가 "器具はありません"이라고 했는데 트레이너가 '플랜 설정에서 새 플랜을 받으라'고만 했고,
 * 프로필에서 장비를 바꿔도 플랜(덤벨·머신·케이블)은 그대로였다.
 */
@Component
class SetEquipmentTool(
    private val userService: UserService,
    private val userPlanService: UserPlanService,
    private val equipmentPlanFit: com.richjun.liftupai.domain.workout.service.EquipmentPlanFitService,
) : CoachTool {
    override val name = "set_available_equipment"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "CHANGES THE USER'S SETTINGS AND PLAN: saves the equipment they can actually use and fits their active plan to it — " +
            "exercises that need equipment they no longer have are replaced with ones they can do (same body part); the plan and its days stay. " +
            "Use when the user tells you what they can train with (\"I have no equipment\", \"only dumbbells at home\", \"I joined a gym\"). " +
            "Pass the FULL list they can use now. BODYWEIGHT means no equipment. A full gym = all items.",
        "parameters" to obj(mapOf(
            "equipment" to arrProp(
                "Everything they can use now. OTHER = pull-up bar. No equipment at all = [\"BODYWEIGHT\"].",
                EQUIPMENT_VALUES,
            ),
        ), listOf("equipment")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val node = args.get("equipment")
        val raw = when {
            node == null || node.isNull -> emptyList()
            node.isArray -> node.map { it.asText() }
            else -> node.asText().split(',', ' ')
        }
        val requested = raw.map { it.trim().uppercase() }.filter { it.isNotEmpty() }
        val unknown = requested.filter { it !in EQUIPMENT_VALUES }
        if (unknown.isNotEmpty()) throw ToolArgumentException("unknown equipment: ${unknown.joinToString()} (use ${EQUIPMENT_VALUES.joinToString()})")
        // 맨몸은 언제나 할 수 있다 — 목록이 비면 서버가 '제한 없음'으로 읽으므로 항상 넣어 둔다
        val equipment = (requested + "BODYWEIGHT").distinct()
        val before = userPlanService.currentEquipment(ctx.user.id)
        userService.updateProfileV4(ctx.user.id, ProfileUpdateRequest(availableEquipment = equipment))
        val after = userPlanService.currentEquipment(ctx.user.id)
        val fit = equipmentPlanFit.fitToCurrentEquipment(ctx.user, ctx.locale)
        return buildMap {
            put("ok", true)
            put("changed", before != after || fit.planChanged)
            put("equipment", equipment)
            if (fit.mode == com.richjun.liftupai.domain.workout.service.EquipmentPlanFitService.Mode.NO_PLAN) {
                put("plan", "no active plan")
            } else {
                when (fit.mode) {
                    com.richjun.liftupai.domain.workout.service.EquipmentPlanFitService.Mode.NEW_TEMPLATE ->
                        put("plan", "most of their old plan needed equipment they don't have, so it was replaced by a plan built for this equipment (starts at day 1)")
                    com.richjun.liftupai.domain.workout.service.EquipmentPlanFitService.Mode.REFIT -> {
                        put("plan", "exercises that need equipment they don't have were replaced; same plan and day")
                        put("plan_days_changed", fit.daysChanged)
                    }
                    else -> put("plan", "their plan already fits this equipment — nothing in it had to change")
                }
                put("exercises_replaced", fit.exercisesReplaced)
                val plan = userPlanService.getActivePlan(ctx.user.id)
                if (plan != null) {
                    put("plan_name", plan.planName)
                    runCatching { userPlanService.getDayWorkout(ctx.user.id, plan.currentDay, locale = ctx.locale) }.getOrNull()?.let { today ->
                        put("today", mapOf(
                            "day" to today.dayNumber, "day_name" to today.dayName,
                            "estimated_minutes" to today.estimatedDuration,
                            "exercises" to today.exercises.map { it.exerciseName },
                        ))
                    }
                }
            }
        }
    }

    companion object {
        val EQUIPMENT_VALUES = com.richjun.liftupai.domain.workout.entity.Equipment.values().map { it.name }
    }
}

/**
 * 트레이너가 먼저 보내는 메시지(PT 체크인·식사 체크·주간 리뷰 같은 AI_MESSAGE 푸시)를 끄고 켠다(2026-11-14).
 * 하루 한 번 운동 알림은 꺼도 보통 문구로 계속 간다(PTMessageScheduler, 2026-12-26 — 예전엔 같이 꺼졌다).
 * 앱에는 알림 설정 화면이 없어 끄는 방법이 OS 알림 전체 끄기뿐이었다 — 그러면 운동 알림까지 사라진다.
 * PT 스케줄러가 읽는 NotificationSettings.aiMessages 를 기존 설정 서비스로 바꾼다(UserSettings 쪽이 아니다).
 */
@Component
class CoachMessagesTool(private val notificationService: com.richjun.liftupai.domain.notification.service.NotificationService) : CoachTool {
    override val name = "set_coach_messages"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "CHANGES THE USER'S SETTINGS: turns the trainer's own check-in messages (push check-ins you send first: meal check-ins, your daily coaching note, the weekly review) off or on. " +
            "The once-a-day workout reminder push keeps coming as a plain reminder. Only when they ask you to stop or resume messaging them.",
        "parameters" to obj(mapOf(
            "enabled" to prop("BOOLEAN", "false to stop the trainer's check-in messages, true to resume them"),
        ), listOf("enabled")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val node = args.get("enabled") ?: throw ToolArgumentException("enabled is required")
        if (!node.isBoolean) throw ToolArgumentException("enabled must be true or false")
        val enabled = node.asBoolean()
        val before = notificationService.getNotificationSettings(ctx.user.id).aiMessages
        if (before != enabled) {
            notificationService.updateNotificationSettings(
                ctx.user.id,
                com.richjun.liftupai.domain.notification.dto.UpdateNotificationSettingsRequest(aiMessages = enabled),
            )
        }
        return mapOf("ok" to true, "changed" to (before != enabled), "coach_messages" to if (enabled) "on" else "off", "daily_workout_reminder" to "on (plain reminder)")
    }
}

@Component
class WorkoutTimeTool(private val userService: UserService) : CoachTool {
    override val name = "set_workout_time"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "CHANGES THE USER'S SETTINGS: sets the time of day they usually train (local time). Their workout reminder moves to 30 minutes before. " +
            "Only when they ask to change their workout/reminder time.",
        "parameters" to obj(mapOf(
            "time" to prop("STRING", "24-hour local time HH:mm, e.g. 07:30 or 19:00"),
        ), listOf("time")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val raw = args.requireText("time", 10)
        val m = Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(raw) ?: throw ToolArgumentException("time must be HH:mm")
        val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
        if (h !in 0..23 || min !in 0..59) throw ToolArgumentException("time out of range")
        val time = "%02d:%02d".format(h, min)
        userService.updateProfileV4(ctx.user.id, ProfileUpdateRequest(preferredWorkoutTime = time))
        val reminder = java.time.LocalTime.of(h, min).minusMinutes(30)
        return mapOf("ok" to true, "changed" to true, "workout_time" to time, "reminder_at" to reminder.format(DateTimeFormatter.ofPattern("HH:mm")))
    }
}

@Component
class RememberTool(private val memoryRepository: CoachMemoryRepository) : CoachTool {
    override val name = "remember"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "Save one durable fact about the user for future conversations (schedule, home equipment, preferences, injury/health history, life context, goal details). " +
            "Short third-person note in the user's language. Not for one-off moods, today's workout details, or anything about other people.",
        "parameters" to obj(mapOf(
            "fact" to prop("STRING", "The fact, max 150 characters, e.g. '주말에는 운동할 시간이 없다'"),
            "category" to prop("STRING", "Kind of fact", CoachMemory.CATEGORIES.toList()),
        ), listOf("fact", "category")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val fact = args.requireText("fact", 150)
        val category = args.textArg("category")?.lowercase()?.takeIf { it in CoachMemory.CATEGORIES } ?: "other"
        val existing = memoryRepository.findByUserIdOrderByUpdatedAtDesc(ctx.user.id)
        existing.firstOrNull { it.content.equals(fact, ignoreCase = true) }?.let {
            it.updatedAt = AppTime.utcNow()
            memoryRepository.save(it)
            return mapOf("ok" to true, "changed" to false, "memory_id" to it.id, "note" to "already remembered")
        }
        // 오래된 것부터 덜어 상한을 지킨다
        existing.drop(CoachMemory.MAX_PER_USER - 1).forEach { memoryRepository.delete(it) }
        val saved = memoryRepository.save(CoachMemory(userId = ctx.user.id, category = category, content = fact, createdAt = AppTime.utcNow(), updatedAt = AppTime.utcNow()))
        return mapOf("ok" to true, "changed" to true, "memory_id" to saved.id)
    }
}

@Component
class ForgetTool(private val memoryRepository: CoachMemoryRepository) : CoachTool {
    override val name = "forget"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "Delete one remembered fact (by memory_id from WHAT YOU REMEMBER) when the user says it is wrong, outdated, or asks you to forget it.",
        "parameters" to obj(mapOf(
            "memory_id" to prop("INTEGER", "id of the remembered fact"),
        ), listOf("memory_id")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val id = args.get("memory_id")?.asLong()?.takeIf { it > 0 } ?: throw ToolArgumentException("memory_id is required")
        val memory = memoryRepository.findByIdAndUserId(id, ctx.user.id)
            ?: return mapOf("ok" to false, "error" to "not_found")
        memoryRepository.delete(memory)
        return mapOf("ok" to true, "changed" to true, "forgotten" to memory.content)
    }
}

// ── 채팅으로 다 되게(2026-11-21 대표 "우리 기능은 챗으로 안 되는 게 없게, 에이전트 서비스답게") ─────────────────────
// 기능 목록과 도구 대응표: growth/coach/FEATURES.md. 새 행동 도구는 앱 refreshAfterCoachChanges·칩 라벨도 같이 바꾼다.

private fun todayNutrition(nutritionContextService: NutritionContextService, ctx: CoachToolContext): Map<String, Any?> =
    runCatching { NutritionTodayTool(nutritionContextService).run(ctx, com.fasterxml.jackson.databind.node.NullNode.instance) }
        .getOrElse { mapOf("ok" to false) }.filterKeys { it != "ok" }

@Component
class LogMealTool(
    private val nutritionService: com.richjun.liftupai.domain.nutrition.service.NutritionService,
    private val nutritionContextService: NutritionContextService,
) : CoachTool {
    override val name = "log_meal"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "SAVES A MEAL to the user's food log from what they told you they ate (\"점심에 김치찌개랑 밥 한 공기\", \"I had two eggs and toast\", " +
            "\"お昼はラーメン\"). Telling you what they ate IS the request — do not send them to the meal screen. Not for food they only plan to eat. " +
            "One call per meal. For a meal photo they sent in this chat: once they ask to record it, call this with the foods and amounts from your analysis, " +
            "adjusted by what they changed since. Food they are eating right now counts. " +
            "Pass your own estimate for a typical portion in calories_kcal, protein_g, carbs_g and fat_g — the server saves it right away; " +
            "leave them out only if you cannot estimate (the server then estimates, which is slower). " +
            "Food from an earlier day (어제 / 昨日 / yesterday / last night) goes in with day=yesterday — one call per meal, each with its meal_type.",
        "parameters" to obj(mapOf(
            "description" to prop("STRING", "What they ate, with amounts in their own words."),
            "meal_type" to prop("STRING", "Leave out to use the time of day. Always pass it for day=yesterday.", listOf("breakfast", "lunch", "dinner", "snack")),
            "day" to prop("STRING", "Their local day the food was eaten. yesterday = saved in yesterday's diary, today's totals stay as they are. Leave out for today.",
                listOf("today", "yesterday")),
            "calories_kcal" to prop("INTEGER", "Your estimate for the whole meal."),
            "protein_g" to prop("NUMBER", "Your estimate in grams."),
            "carbs_g" to prop("NUMBER", "Your estimate in grams."),
            "fat_g" to prop("NUMBER", "Your estimate in grams."),
        ), listOf("description")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val description = args.requireText("description", 400)
        val type = args.get("meal_type")?.asText()?.trim()?.takeIf { it.isNotEmpty() }
        val daysAgo = mealDaysAgo(args)
        // 모델이 이미 어림한 값이 말이 되면 바로 저장한다 — 분석용 AI 호출 한 번(5~8초)을 아낀다(11-28 "채팅이 오래 걸린다").
        // 말이 안 되면(빠졌거나 칼로리와 매크로가 크게 어긋나면) 예전처럼 서버가 어림한다.
        val estimate = MealEstimate.from(args)
        val before = if (daysAgo > 0) emptyMap()
        else runCatching { nutritionContextService.buildTodayContext(ctx.user).mealsByType }.getOrDefault(emptyMap())
        val meal = (estimate?.let { nutritionService.logMealWithEstimate(ctx.user.id, description, type, it.kcal, it.protein, it.carbs, it.fat, daysAgo) }
            ?: nutritionService.logMealFromText(ctx.user.id, description, type, daysAgo))
            ?: return mapOf("ok" to false, "error" to "could_not_estimate", "detail" to "Could not estimate this meal. Ask what and how much they ate.")
        val saved = mapOf(
            "ok" to true, "changed" to true, "meal_log_id" to meal.mealLogId, "meal_type" to meal.mealType.lowercase(),
            "meal" to meal.name, "items" to meal.items, "portion" to meal.portion,
            "calories_kcal" to meal.calories, "protein_g" to meal.protein.roundToInt(), "carbs_g" to meal.carbs.roundToInt(), "fat_g" to meal.fat.roundToInt(),
            "today" to todayNutrition(nutritionContextService, ctx),
        )
        if (daysAgo > 0) {
            // 어제 끼니는 오늘 합계에 안 들어간다 — 모델이 'today' 를 보고 오늘 먹은 양으로 말하지 않게 날짜를 박아 준다.
            val day = AppTime.currentUserDate(ctx.zoneId).minusDays(daysAgo.toLong())
            val earlier = runCatching { nutritionService.mealsOnDay(ctx.user.id, daysAgo) }.getOrDefault(emptyList())
                .filter { it.mealType.name.equals(meal.mealType, true) && it.id != meal.mealLogId }
            return saved + mapOf(
                "logged_for_day" to "yesterday (${day.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)} $day)",
                "note" to "SAVED in their food log for YESTERDAY ($day), not today. The 'today' totals do not include it — never tell them they already ate it today. " +
                    "Numbers are estimates. If they correct the amount, call delete_meal_log with this meal_log_id, then log_meal again with day=yesterday.",
            ) + alreadyLoggedHint(earlier.sortedBy { it.timestamp }.takeLast(3), ctx.risk.noIntakeNumbers,
                "These were already in yesterday's log for the same meal. If what you just saved is the same food told again, " +
                    "call delete_meal_log for the old entry NOW, before you answer. If it is additional food, keep both.")
        }
        return saved + mapOf(
            "note" to "SAVED in their food log. Numbers are estimates. If they correct the amount, call delete_meal_log with this meal_log_id, then log_meal again.",
        ) + sameMealEarlier(before, meal.mealType, AppTime.utcNow(), ctx.risk.noIntakeNumbers)
    }
}

/** log_meal 의 day — yesterday 면 1, 그 밖(빠짐·today·모르는 값)은 0(오늘). 이틀 전 이상은 받지 않는다(기억이 흐린 기록이 하루 합계를 흔든다). */
internal fun mealDaysAgo(args: JsonNode): Int =
    if (args.get("day")?.asText()?.trim()?.lowercase() == "yesterday") 1 else 0

private fun alreadyLoggedHint(
    earlier: List<com.richjun.liftupai.domain.nutrition.entity.MealLog>, hideNumbers: Boolean, note: String,
): Map<String, Any?> {
    if (earlier.isEmpty()) return emptyMap()
    return mapOf(
        "already_logged_for_this_meal" to earlier.map { m ->
            buildMap { put("meal_log_id", m.id); put("foods", m.foods.take(80)); if (!hideNumbers) put("kcal", m.calories) }
        },
        "already_logged_note" to note,
    )
}

/**
 * 같은 끼니로 [SAME_MEAL_HOURS] 시간 안에 먼저 남은 기록 — 고쳐서 다시 말한 식사가 두 번 세지지 않게 모델에게 알려 준다.
 * 2026-12-16 524: 저녁(약 1,000kcal)이 이미 저장된 줄 모르고 같은 저녁을 두 번 더 남겨 하루 합계가 1,956kcal 로 부풀었다.
 * 따로 먹은 것(샐러드 + 본식)일 수도 있어 서버가 지우지는 않는다.
 */
internal fun sameMealEarlier(
    before: Map<com.richjun.liftupai.domain.nutrition.entity.MealType, List<com.richjun.liftupai.domain.nutrition.entity.MealLog>>,
    mealType: String, now: java.time.LocalDateTime, hideNumbers: Boolean,
): Map<String, Any?> {
    val earlier = before.entries.firstOrNull { it.key.name.equals(mealType, true) }?.value.orEmpty()
        .filter { it.timestamp.isAfter(now.minusHours(SAME_MEAL_HOURS)) }.sortedBy { it.timestamp }.takeLast(3)
    return alreadyLoggedHint(earlier, hideNumbers,
        "These were logged for the same meal a short while ago. If what you just saved is the same food corrected or sent again, " +
            "call delete_meal_log for the old entry NOW, before you answer. If it is additional food, keep both.")
}

private const val SAME_MEAL_HOURS = 3L

/** log_meal 의 모델 어림값 — 칼로리 30~3000, 매크로 합 > 0, 4P+4C+9F 가 칼로리의 ±40% 안일 때만 믿는다 */
internal data class MealEstimate(val kcal: Int, val protein: Double, val carbs: Double, val fat: Double) {
    companion object {
        fun from(args: JsonNode): MealEstimate? {
            fun num(k: String) = args.get(k)?.takeIf { it.isNumber || it.isTextual }?.asText()?.toDoubleOrNull()
            val kcal = num("calories_kcal")?.roundToInt() ?: return null
            val p = num("protein_g") ?: return null
            val c = num("carbs_g") ?: return null
            val f = num("fat_g") ?: return null
            if (kcal !in 30..3000 || p < 0 || c < 0 || f < 0 || p + c + f <= 0) return null
            val fromMacros = 4 * p + 4 * c + 9 * f
            if (fromMacros < kcal * 0.6 || fromMacros > kcal * 1.4) return null
            return MealEstimate(kcal, p, c, f)
        }
    }
}

@Component
class DeleteMealLogTool(
    private val nutritionService: com.richjun.liftupai.domain.nutrition.service.NutritionService,
    private val nutritionContextService: NutritionContextService,
) : CoachTool {
    override val name = "delete_meal_log"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "REMOVES ONE MEAL from the user's food log — to fix a wrong entry or when they say they did not eat it. " +
            "Pass meal_log_id from log_meal; leave it out to remove their most recent meal.",
        "parameters" to obj(mapOf("meal_log_id" to prop("INTEGER", "meal_log_id to remove (optional)."))),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val id = args.firstPositiveLong("meal_log_id", "id") ?: nutritionService.latestMealLogId(ctx.user.id)
            ?: return mapOf("ok" to false, "error" to "no_meal", "detail" to "There is no meal in their log.")
        // 없는 id 는 서비스에 넘기기 전에 거른다 — 트랜잭션 메서드가 던지면 잡아도 채팅 전체가 500(2026-11-23 운영)
        if (nutritionService.ownedMealLogId(ctx.user.id, id) == null) {
            return mapOf("ok" to false, "error" to "not_found", "detail" to "That meal is not in their log. Call get_nutrition_today for the current meal_log_ids.")
        }
        return try {
            nutritionService.deleteMealLog(ctx.user.id, id)
            mapOf("ok" to true, "changed" to true, "removed_meal_log_id" to id, "today" to todayNutrition(nutritionContextService, ctx))
        } catch (e: com.richjun.liftupai.global.exception.ResourceNotFoundException) {
            mapOf("ok" to false, "error" to "not_found", "detail" to "That meal is not in their log.")
        }
    }
}

@Component
class UpdateProfileTool(
    private val userService: UserService,
    private val userPlanService: UserPlanService,
) : CoachTool {
    override val name = "update_my_profile"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "CHANGES THE USER'S PROFILE: body weight, height, age, goals, experience level, training days per week, minutes per session, " +
            "injuries (the FULL current list — [] when none; their plan swaps out exercises that load a new injury), or your trainer persona. " +
            "Use when they tell you any of these facts (\"I weigh 72 kg now\", \"무릎을 다쳤어\", \"I can only train 3 days\", \"말투를 바꿔줘\"). " +
            "Send only the fields that changed.",
        "parameters" to obj(mapOf(
            "weight_kg" to prop("NUMBER", "Body weight in kg."),
            "height_cm" to prop("NUMBER", "Height in cm."),
            "age" to prop("INTEGER", "Age in years."),
            "goals" to arrProp("Their goals now (full list).", GOAL_VALUES),
            "experience_level" to prop("STRING", "Training experience.", LEVEL_VALUES),
            "weekly_workout_days" to prop("INTEGER", "Training days per week (1-7)."),
            "session_minutes" to prop("INTEGER", "Minutes per session (10-180)."),
            "injuries" to arrProp("FULL list of current injuries; [] = none.", INJURY_VALUES),
            "trainer_style" to prop("STRING", "Your persona/voice.", PT_STYLE_VALUES),
        )),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        fun num(n: String) = args.get(n)?.takeIf { !it.isNull }?.let { if (it.isNumber) it.asDouble() else it.asText().trim().toDoubleOrNull() }
        fun list(n: String): List<String>? = args.get(n)?.takeIf { !it.isNull }?.let { v -> if (v.isArray) v.map { it.asText() } else v.asText().split(',') }
            ?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }
        fun inRange(n: String, v: Double?, lo: Double, hi: Double) = v?.also { if (it < lo || it > hi) throw ToolArgumentException("$n must be between $lo and $hi") }
        val weight = inRange("weight_kg", num("weight_kg"), 25.0, 300.0)
        val height = inRange("height_cm", num("height_cm"), 100.0, 250.0)
        val age = inRange("age", num("age"), 13.0, 100.0)?.toInt()
        val days = inRange("weekly_workout_days", num("weekly_workout_days"), 1.0, 7.0)?.toInt()
        val minutes = inRange("session_minutes", num("session_minutes"), 10.0, 180.0)?.toInt()
        val goals = list("goals")?.onEach { if (it !in GOAL_VALUES) throw ToolArgumentException("unknown goal $it (use ${GOAL_VALUES.joinToString()})") }
        val injuries = list("injuries")?.onEach { if (it !in INJURY_VALUES) throw ToolArgumentException("unknown injury $it (use ${INJURY_VALUES.joinToString()})") }
        val level = args.get("experience_level")?.asText()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?.also { if (it !in LEVEL_VALUES) throw ToolArgumentException("unknown experience_level $it") }
        val style = args.get("trainer_style")?.asText()?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
            ?.also { if (it !in PT_STYLE_VALUES) throw ToolArgumentException("unknown trainer_style $it") }
        val changedFields = listOfNotNull(
            weight?.let { "weight_kg" }, height?.let { "height_cm" }, age?.let { "age" }, goals?.let { "goals" }, level?.let { "experience_level" },
            days?.let { "weekly_workout_days" }, minutes?.let { "session_minutes" }, injuries?.let { "injuries" }, style?.let { "trainer_style" },
        )
        if (changedFields.isEmpty()) throw ToolArgumentException("send at least one field to change")
        val injuriesBefore = if (injuries != null) userService.getProfileV4(ctx.user.id).let { p -> runCatching { p.injuries.toSet() }.getOrDefault(emptySet()) } else null
        userService.updateProfileV4(ctx.user.id, ProfileUpdateRequest(
            weight = weight, height = height, age = age, goals = goals, experienceLevel = level,
            weeklyWorkoutDays = days, workoutDuration = minutes, injuries = injuries, ptStyle = style,
        ))
        // 새 부상이 생기면 그 부위에 부담인 운동을 플랜에서 바꾼다(장비 맞춤과 같은 경로, 부상 기준 포함)
        val refit = if (injuries != null && injuries.toSet() != injuriesBefore) {
            runCatching { userPlanService.refitActivePlanToEquipment(ctx.user.id, includeInjuries = true) }.getOrNull()
        } else null
        return buildMap {
            put("ok", true); put("changed", true); put("updated", changedFields)
            if (refit != null) put("plan_days_changed", refit.daysChanged.size).also { put("exercises_replaced_for_injury_or_equipment", refit.removed) }
            if (days != null) put("note", "If their plan has a different number of days, offer get_plan_options / change_plan — do not change the plan unless they agree.")
            if (style != null) put("note_style", "Your persona changes from the next message.")
        }
    }

    companion object {
        val GOAL_VALUES = listOf("muscle_gain", "weight_loss", "strength", "endurance", "general_fitness", "athletic_performance")
        val LEVEL_VALUES = listOf("beginner", "novice", "intermediate", "advanced", "expert")
        val INJURY_VALUES = listOf("shoulder", "knee", "lower_back", "hip", "wrist", "elbow")
        val PT_STYLE_VALUES = com.richjun.liftupai.domain.user.entity.PTStyle.values().map { it.name }
    }
}

@Component
@org.springframework.transaction.annotation.Transactional(readOnly = true)
class PlanOptionsTool(
    private val templateRecommendationService: com.richjun.liftupai.domain.workout.service.TemplateRecommendationService,
    private val templateService: com.richjun.liftupai.domain.workout.service.TemplateService,
    private val userPlanService: UserPlanService,
) : CoachTool {
    override val name = "get_plan_options"
    override val mutating = false
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "Lists the plans that fit this user best right now (recommended first) with template_code, name, days per week and level, " +
            "and marks their current plan. Use before change_plan, or when they ask for a different / easier / shorter plan.",
        "parameters" to obj(emptyMap()),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val rec = templateRecommendationService.recommend(ctx.user, com.richjun.liftupai.domain.workout.dto.request.RecommendTemplateRequest(locale = ctx.locale), ctx.locale)
        val current = userPlanService.getActivePlan(ctx.user.id)?.sourceId
        val codes = (listOf(rec.templateCode) + rec.alternatives).distinct().take(4)
        return mapOf(
            "ok" to true, "current_template_code" to current, "why_first" to rec.reason,
            "options" to codes.mapNotNull { code ->
                runCatching { templateService.getTemplateDetail(code, ctx.locale) }.getOrNull()?.let { t ->
                    mapOf("template_code" to t.code, "name" to t.name, "days_per_week" to t.totalDays, "level" to t.targetExperience,
                        "goal" to t.targetGoal, "is_current" to (t.code == current))
                }
            },
        )
    }
}

@Component
class ChangePlanTool(private val userPlanService: UserPlanService) : CoachTool {
    override val name = "change_plan"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "REPLACES THE USER'S ACTIVE PLAN with another plan (template_code from get_plan_options). Only after they agree to that plan. " +
            "Their workout history stays; today's session becomes Day 1 of the new plan.",
        "parameters" to obj(mapOf("template_code" to prop("STRING", "template_code from get_plan_options")), listOf("template_code")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val code = args.requireText("template_code", 80)
        if (!userPlanService.templateExists(code)) {
            return mapOf("ok" to false, "error" to "unknown_template", "detail" to "No plan with that template_code. Call get_plan_options.")
        }
        val dash = try { userPlanService.applyTemplate(ctx.user, code, null, ctx.locale) }
        catch (e: com.richjun.liftupai.global.exception.ResourceNotFoundException) {
            return mapOf("ok" to false, "error" to "unknown_template", "detail" to "No plan with that template_code. Call get_plan_options.")
        }
        val plan = userPlanService.getActivePlan(ctx.user.id)
        return mapOf("ok" to true, "changed" to true, "template_code" to code, "plan_name" to plan?.planName, "days_per_week" to plan?.totalDays,
            "today_day" to plan?.currentDay, "dashboard_ok" to (dash != null))
    }
}

@Component
class PausePlanTool(private val userPlanService: UserPlanService) : CoachTool {
    override val name = "pause_or_resume_plan"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "PAUSES or RESUMES the user's plan (travel, illness, a busy week). Paused plans keep their place; reminders for it stop until resumed.",
        "parameters" to obj(mapOf("paused" to prop("BOOLEAN", "true = pause, false = resume")), listOf("paused")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val paused = args.get("paused")?.takeIf { !it.isNull }?.let { if (it.isBoolean) it.asBoolean() else it.asText().trim().lowercase() in setOf("true", "1", "yes") }
            ?: throw ToolArgumentException("paused is required")
        // 쉬는 중인 플랜은 getActivePlan 에 안 잡힌다 — 없으면 서비스에 넘기기 전에 사실대로 돌려준다
        // (서비스가 던지면 잡아도 채팅 트랜잭션이 rollback-only 가 되어 500, 2026-11-23)
        val exists = if (paused) userPlanService.getActivePlan(ctx.user.id) != null else userPlanService.hasPausedPlan(ctx.user.id)
        if (!exists) {
            return mapOf("ok" to false, "error" to if (paused) "no_active_plan" else "no_paused_plan",
                "detail" to if (paused) "They have no active plan to pause." else "Their plan is not paused.")
        }
        return try {
            if (paused) userPlanService.pausePlan(ctx.user.id) else userPlanService.resumePlan(ctx.user.id)
            mapOf("ok" to true, "changed" to true, "paused" to paused)
        } catch (e: com.richjun.liftupai.global.exception.ResourceNotFoundException) {
            mapOf("ok" to false, "error" to if (paused) "no_active_plan" else "no_paused_plan",
                "detail" to if (paused) "They have no active plan to pause." else "Their plan is not paused.")
        }
    }
}

@Component
class LogWorkoutTool(
    private val workoutSessionService: com.richjun.liftupai.domain.workout.service.WorkoutSessionService,
    private val workoutSessionRepository: WorkoutSessionRepository,
    private val exerciseRepository: ExerciseRepository,
    private val userProfileRepository: com.richjun.liftupai.domain.user.repository.UserProfileRepository,
    private val reco3Catalog: com.richjun.liftupai.domain.reco3.facade.Reco3Catalog,
) : CoachTool {
    override val name = "log_completed_workout"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "SAVES A WORKOUT the user already did TODAY outside the app (\"오늘 헬스장에서 스쿼트 100kg 5회 5세트 했어\") into their history, " +
            "so stats, PRs and recovery count it. Get exercise_id values from search_exercises or get_today_workout. Today only.",
        "parameters" to obj(mapOf(
            "exercises" to mapOf("type" to "ARRAY", "description" to "Exercises done, in order.", "items" to obj(mapOf(
                "exercise_id" to prop("INTEGER", "exercise_id"),
                "sets" to mapOf("type" to "ARRAY", "description" to "Each set done.", "items" to obj(mapOf(
                    "weight_kg" to prop("NUMBER", "0 for bodyweight. Assisted machine: the assistance weight (required, 0 = no assistance); ask if they did not say."),
                    "reps" to prop("INTEGER", "reps"),
                ), listOf("reps"))),
            ), listOf("exercise_id", "sets"))),
            "duration_minutes" to prop("INTEGER", "How long the workout took."),
        ), listOf("exercises", "duration_minutes")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val items = args.get("exercises")?.takeIf { it.isArray && it.size() > 0 } ?: throw ToolArgumentException("exercises is required")
        if (items.size() > 15) throw ToolArgumentException("at most 15 exercises")
        val minutes = args.firstPositiveLong("duration_minutes")?.toInt()?.coerceIn(5, 300) ?: throw ToolArgumentException("duration_minutes is required")
        val done = items.map { e ->
            val id = e.firstPositiveLong("exercise_id") ?: throw ToolArgumentException("exercise_id is required")
            val sets = e.get("sets")?.takeIf { it.isArray && it.size() in 1..20 } ?: throw ToolArgumentException("1-20 sets per exercise")
            com.richjun.liftupai.domain.workout.dto.CompletedExerciseV2(id, sets.map { s ->
                val reps = s.firstPositiveLong("reps")?.toInt()?.takeIf { it <= 100 } ?: throw ToolArgumentException("reps must be 1-100")
                val w = s.get("weight_kg")?.takeIf { !it.isNull }?.asDouble() ?: 0.0
                if (w < 0 || w > 500) throw ToolArgumentException("weight_kg must be 0-500")
                com.richjun.liftupai.domain.workout.dto.ExerciseSetV2(weight = w, reps = reps)
            })
        }
        val found = exerciseRepository.findAllById(done.map { it.exerciseId })
        val known = found.map { it.id }.toSet()
        val unknown = done.map { it.exerciseId }.filter { it !in known }
        if (unknown.isNotEmpty()) throw ToolArgumentException("unknown exercise_id ${unknown.joinToString()} — use search_exercises")
        assistRefusal(ctx, items, found.filter { isAssisted(it.slug) }.map { it.id }.toSet())?.let { return it }
        if (workoutSessionRepository.findFirstByUserAndStatusOrderByStartTimeDesc(ctx.user, SessionStatus.IN_PROGRESS).isPresent) {
            return mapOf("ok" to false, "error" to "workout_open", "detail" to "They have a workout open in the app. Ask them to finish or close it there first.")
        }
        val started = workoutSessionService.startNewWorkout(ctx.user.id, com.richjun.liftupai.domain.workout.dto.StartWorkoutRequestV2(workoutType = "empty"))
        // 이미 끝난 운동이다 — 시작 시각을 말한 시간만큼 앞으로. 시작·완료가 같은 순간이면 '사람이 할 수 없는 속도'로 표시됐다
        // 세트 시각도 그 시간에 고르게 편다 — 모두 같은 순간이면 추천 엔진이 '연타'로 보고 근거에서 뺀다(10초 안에 3세트)
        val setCount = done.sumOf { it.sets.size }
        val seconds = maxOf(minutes * 60L, setCount * SECONDS_PER_LOGGED_SET)
        val now = com.richjun.liftupai.global.time.AppTime.utcNow()
        val start = now.minusSeconds(seconds)
        workoutSessionRepository.findById(started.sessionId).ifPresent {
            it.startTime = start
            workoutSessionRepository.save(it)
        }
        var n = 0
        val timed = done.map { e ->
            e.copy(sets = e.sets.map { it.copy(completedAt = com.richjun.liftupai.global.time.AppTime.formatUtcRequired(start.plusSeconds(seconds * ++n / setCount))) })
        }
        val result = workoutSessionService.completeWorkout(ctx.user.id, started.sessionId,
            com.richjun.liftupai.domain.workout.dto.CompleteWorkoutRequestV2(exercises = timed, duration = minutes, notes = "logged by AI PT chat"))
        return mapOf("ok" to true, "changed" to true, "session_id" to started.sessionId,
            "total_sets" to result.summary.totalSets, "total_volume_kg" to result.summary.totalVolume.roundToInt(), "exercises" to result.summary.exerciseCount)
    }

    private fun isAssisted(slug: String): Boolean =
        reco3Catalog.catalog.explicit(slug)?.let { it.loadUnit == com.richjun.liftupai.domain.reco3.engine.LoadUnit.ASSIST }
            ?: (slug.contains("assisted") && listOf("pull-up", "chin", "dip").any { it in slug })

    /** 보조 머신의 무게는 '보조량'이다 — 안 말했으면 0(=무보조)으로 저장하지 않는다. 0 ≤ 보조량 < 체중 */
    private fun assistRefusal(ctx: CoachToolContext, items: JsonNode, assisted: Set<Long>): Map<String, Any?>? {
        if (assisted.isEmpty()) return null
        val bodyWeight = userProfileRepository.findByUser_Id(ctx.user.id).orElse(null)?.bodyInfo?.weight
        items.filter { it.firstPositiveLong("exercise_id") in assisted }.forEach { e ->
            e.get("sets").forEach { s ->
                val w = s.get("weight_kg")?.takeIf { !it.isNull }?.asDouble()
                    ?: return mapOf("ok" to false, "error" to "assist_weight_needed",
                        "detail" to "Ask how much assistance weight they set on the assisted machine (0 if none), then log it. Nothing was saved.")
                if (bodyWeight != null && bodyWeight > 0 && w >= bodyWeight) return mapOf("ok" to false, "error" to "assist_weight_invalid",
                    "detail" to "Assistance must be less than their body weight ($bodyWeight kg). Ask again. Nothing was saved.")
            }
        }
        return null
    }

    private companion object {
        const val SECONDS_PER_LOGGED_SET = 20L
    }
}

@Component
class UndoCoachChangeTool(
    private val coachActionService: CoachActionService,
    private val coachActionRepository: CoachActionRepository,
    private val swapTool: SwapExerciseTool,
    private val workoutSessionService: com.richjun.liftupai.domain.workout.service.WorkoutSessionService,
    private val userPlanService: UserPlanService,
    private val exerciseRepository: ExerciseRepository,
    private val localization: ExerciseCatalogLocalizationService,
) : CoachTool {
    override val name = "undo_last_coach_change"
    override val mutating = true
    override fun declaration() = mapOf(
        "name" to name,
        "description" to "UNDOES the most recent change you (the coach) made to their plan or settings (swap, today's day, equipment, workout time, " +
            "check-in messages, an exercise added to the plan), when they ask to put it back. Only the latest change, within its time window. " +
            "It does NOT cover an exercise you added to a running workout — for that, tell them to remove it on the workout screen and do not call this.",
        "parameters" to obj(emptyMap()),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val latest = coachActionRepository.findFirstByUserIdOrderByIdDesc(ctx.user.id)
            ?: return mapOf("ok" to false, "error" to "nothing_to_undo", "detail" to "You have not changed anything for them yet.")
        val r = coachActionService.undo(ctx.user.id, latest.id, ctx.locale)
            ?: return mapOf("ok" to false, "error" to "nothing_to_undo")
        val base = mapOf("ok" to r.ok, "changed" to r.ok, "undone" to latest.summary, "code" to r.code, "message" to r.message)
        return if (r.ok && latest.tool == "swap_exercise_in_plan") base + restoreRunning(ctx) else base
    }

    /** 교체를 되돌리면 하던 운동의 그 자리도 원래 종목으로 — 플랜만 돌아오고 화면엔 바꾼 종목이 남지 않게 */
    private fun restoreRunning(ctx: CoachToolContext): Map<String, Any?> {
        val session = workoutSessionService.runningSession(ctx.user.id) ?: return emptyMap()
        val (now, original) = workoutSessionService.lastCoachSwap(session.id) ?: return emptyMap()
        if (userPlanService.planExerciseFor(ctx.user.id, original) == null) return emptyMap()
        val exercises = exerciseRepository.findAllById(listOf(now, original)).associateBy { it.id }
        val names = localization.translationMap(exercises.values, ctx.locale)
        fun nameOf(id: Long) = exercises[id]?.let { localization.displayName(it, ctx.locale, names) } ?: "#$id"
        return exercises[original]?.let { swapTool.swapRunning(ctx, session, now, it, nameOf(now), nameOf(original)) }.orEmpty()
    }
}
