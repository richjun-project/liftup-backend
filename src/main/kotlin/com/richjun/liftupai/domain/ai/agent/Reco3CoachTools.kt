package com.richjun.liftupai.domain.ai.agent

import com.fasterxml.jackson.databind.JsonNode
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.reco3.engine.Reco3
import com.richjun.liftupai.domain.reco3.facade.Reco3Facade
import com.richjun.liftupai.domain.reco3.facade.Reco3Store
import com.richjun.liftupai.domain.reco3.facade.Reco3Switch
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

// 추천 v3 사용자에게만 보이는 채팅 도구(reco.engine=v3 또는 reco.v3.users). v2 사용자 목록에는 나오지 않고 실행도 막힌다.
// 둘 다 @Transactional 이 아니다 — 실패는 ok:false 로 돌려주고 예외를 채팅 트랜잭션 경계 밖으로 던지지 않는다.

private fun reco3Obj(properties: Map<String, Any>, required: List<String>): Map<String, Any> =
    mapOf("type" to "OBJECT", "properties" to properties, "required" to required)

private fun reco3Prop(type: String, description: String): Map<String, Any> = mapOf("type" to type, "description" to description)

private fun JsonNode.numberArgOf(vararg names: String): Double? =
    names.asSequence().mapNotNull { n -> get(n)?.takeIf { !it.isNull }?.let { v -> if (v.isNumber) v.asDouble() else v.asText().trim().replace(',', '.').toDoubleOrNull() } }
        .firstOrNull()

private fun JsonNode.intArgOf(vararg names: String): Int? =
    names.asSequence().mapNotNull { n -> get(n)?.takeIf { !it.isNull }?.let { v -> if (v.isNumber) v.asInt() else v.asText().trim().toIntOrNull() } }
        .firstOrNull()

@Component
class ExplainRecommendationTool(
    private val switch: Reco3Switch,
    private val facade: Reco3Facade,
    private val store: Reco3Store,
) : CoachTool {
    private val log = LoggerFactory.getLogger(javaClass)

    override val name = "explain_recommendation"
    override val mutating = false
    override val conditional = true
    override fun availableFor(user: User): Boolean = switch.isV3(user.id)

    override fun declaration() = mapOf(
        "name" to name,
        "description" to "Why the app prescribes this weight, reps and sets for one exercise today: the exact prescription, the server's reason sentence " +
            "and the weight the engine treats as the user's current strength (from their log or the weight they told you). " +
            "Use for 'why this weight?', 'why did it go up / down?', 'is this too light?'. Quote the numbers and the reason as given.",
        "parameters" to reco3Obj(mapOf("exercise_id" to reco3Prop("INTEGER", "exercise_id from get_today_workout or search_exercises")), listOf("exercise_id")),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val id = args.firstPositiveLong("exercise_id", "exerciseId", "id") ?: throw ToolArgumentException("exercise_id is required")
        if (!store.exerciseExists(id)) return mapOf("ok" to false, "error" to "unknown_exercise")
        return try {
            val loaded = facade.load(ctx.user.id, ctx.locale, listOf(id))
            // 오늘 Day 에 있는 종목이면 오늘 처방 그대로(get_today_workout·앱 하루 화면과 같은 세트·웜업·보충 표시), 아니면 종목 단독 처방
            val inToday = facade.effectiveDay(loaded)?.let { d -> facade.sessionOf(loaded, d).session.exercises.firstOrNull { it.exerciseId == id } }
            val rx = inToday ?: facade.exerciseOf(loaded, id)?.rx
                ?: return mapOf("ok" to false, "error" to "unknown_exercise")
            val strength = Reco3.strength(loaded.input).firstOrNull { it.exerciseId == id }
            mapOf(
                "ok" to true,
                "in_today_workout" to (inToday != null),
                "prescription" to reco3ExerciseFacts(rx, loaded.name(id)),
                "reason_code" to rx.reason.code.name,
                "asks_first_set_check" to rx.askFirstSet,
                "current_strength" to strength?.let {
                    mapOf(
                        "kg" to kg(it.loadKg), "reps" to it.reps, "load_unit" to it.loadUnit.name,
                        "source" to it.source.name, "last_performed" to it.lastPerformedAt?.toString(),
                        "needs_check" to it.isOutlier,
                    )
                },
            )
        } catch (e: Exception) {
            log.warn("[RECO3] explain_recommendation failed user={} exercise={}: {}", ctx.user.id, id, e.toString())
            mapOf("ok" to false, "error" to "engine_failed")
        }
    }
}

@Component
class SetWorkingWeightTool(
    private val switch: Reco3Switch,
    private val facade: Reco3Facade,
    private val store: Reco3Store,
) : CoachTool {
    private val log = LoggerFactory.getLogger(javaClass)

    override val name = "set_working_weight"
    override val mutating = true
    override val conditional = true
    override fun availableFor(user: User): Boolean = switch.isV3(user.id)

    override fun declaration() = mapOf(
        "name" to name,
        "description" to "Save the weight the user says they can lift for an exercise ('I bench 60kg for 8', 'my dumbbells are 14kg each for 10'). " +
            "It becomes the strongest evidence for their next prescriptions. Dumbbells: kg per hand. Assisted machines: the assistance kg. " +
            "Telling you IS the request — call it, then say the new prescription it returns.",
        "parameters" to reco3Obj(
            mapOf(
                "exercise_id" to reco3Prop("INTEGER", "exercise_id from get_today_workout or search_exercises"),
                "kg" to reco3Prop("NUMBER", "weight in kg (per hand for dumbbells)"),
                "reps" to reco3Prop("INTEGER", "reps they can do with that weight (1-50)"),
            ),
            listOf("exercise_id", "kg", "reps"),
        ),
    )

    override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> {
        val id = args.firstPositiveLong("exercise_id", "exerciseId", "id") ?: throw ToolArgumentException("exercise_id is required")
        val kgValue = args.numberArgOf("kg", "load_kg", "weight") ?: throw ToolArgumentException("kg is required")
        val reps = args.intArgOf("reps", "rep") ?: throw ToolArgumentException("reps is required")
        // 저장 전에 모두 검사한다 — 저장(트랜잭션 경계) 안에서 실패하면 채팅 트랜잭션이 rollback-only 가 된다
        store.checkWorkingWeight(id, kgValue, reps)?.let { code ->
            return mapOf("ok" to false, "error" to code, "detail" to when (code) {
                "unknown_exercise" -> "no such exercise"
                "no_load" -> "this exercise has no weight (bodyweight or timed)"
                "bad_load" -> "kg must be between 0 and 600"
                else -> "reps must be between 1 and 50"
            })
        }
        val saved = store.saveWorkingWeight(ctx.user.id, id, kgValue, reps)
        val next = try {
            facade.exercise(ctx.user.id, id, ctx.locale, record = false)?.let { reco3ExerciseFacts(it.rx, it.loaded.name(id)) }
        } catch (e: Exception) {
            log.warn("[RECO3] rx after set_working_weight failed user={} exercise={}: {}", ctx.user.id, id, e.toString())
            null
        }
        return mapOf(
            "ok" to true,
            "changed" to true,
            "exercise_id" to id,
            "saved_kg" to kg(saved.loadKg),
            "saved_reps" to saved.reps,
            "next_prescription" to next,
        )
    }
}
