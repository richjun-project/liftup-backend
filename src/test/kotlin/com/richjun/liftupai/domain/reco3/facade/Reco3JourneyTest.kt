package com.richjun.liftupai.domain.reco3.facade

import com.fasterxml.jackson.databind.JsonNode
import com.richjun.liftupai.domain.ai.agent.CoachToolContext
import com.richjun.liftupai.domain.ai.agent.CoachToolbox
import com.richjun.liftupai.domain.ai.service.ChatSafetyService
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.reco3.engine.Evidence
import com.richjun.liftupai.domain.reco3.engine.Family
import com.richjun.liftupai.domain.reco3.engine.Kit
import com.richjun.liftupai.domain.reco3.engine.Level
import com.richjun.liftupai.domain.reco3.engine.LoadUnit
import com.richjun.liftupai.domain.reco3.engine.Progression
import com.richjun.liftupai.domain.reco3.engine.RECO3_ENGINE_VERSION
import com.richjun.liftupai.domain.user.service.OnboardingInjuryGuard
import com.richjun.liftupai.domain.reco3.engine.Role
import com.richjun.liftupai.domain.reco3.engine.Rules
import com.richjun.liftupai.domain.reco3.engine.Sex
import com.richjun.liftupai.domain.workout.entity.Exercise
import com.richjun.liftupai.domain.workout.entity.SessionStatus
import com.richjun.liftupai.global.time.AppTime
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs

/**
 * Flutter의 온보딩 → 플랜 → Day → start/new → 피드백·update → complete → Day 완료를 반복한다.
 * 시계만 옮긴다. 세션·처방·피드백은 직접 만들거나 날짜를 고치지 않는다. 세트 간격 3분.
 * 로그인과 카탈로그만 Reco3TestSupport로 준비하며 각 호출은 실제 트랜잭션(연결은 커밋 후)이다.
 */
class Reco3JourneyTest : Reco3TestSupport() {
    @Autowired private lateinit var facade: Reco3Facade
    @Autowired private lateinit var tools: CoachToolbox
    @Autowired private lateinit var onboardingInjuryGuard: OnboardingInjuryGuard
    private var now = LocalDateTime.of(2026, 3, 2, 0, 0)
    private lateinit var user: User
    private val zone = ZoneId.of("Asia/Seoul")

    @BeforeEach
    fun startClock() {
        mockkObject(AppTime)
        every { AppTime.utcNow() } answers { now }
    }

    @AfterEach
    fun stopClock() = unmockkObject(AppTime)

    private fun onboard(
        id: String, age: Int = 29, sex: String = "male", weight: Double = 69.0, level: String = "beginner",
        goal: String = "muscle_gain", equipment: List<String> = listOf("gym"), injuries: List<String> = emptyList(),
        sync: Boolean = true,
    ) {
        user = newUser(id)
        loginAs(user)
        switch.override("v2", user.id.toString())
        val info = mapOf("gender" to sex, "age" to age, "height" to 172.0, "weight" to weight)
        val prefs = mapOf(
            "nickname" to id, "experience_level" to level, "goals" to listOf(goal),
            "weekly_workout_days" to 3, "workout_split" to "auto", "workout_duration" to 60,
            "available_equipment" to equipment, "injuries" to injuries, "notification_enabled" to false,
        )
        ok(postJson("/api/users/onboarding?locale=ko", mapper.writeValueAsString(prefs + ("body_info" to info))))
        if (sync) ok(putJson("/api/users/profile", mapper.writeValueAsString(prefs + info)))
        val p = facade.load(user.id).input.profile
        assertEquals(age, p.age, "첫 처방의 나이")
        assertEquals(Sex.valueOf(sex.uppercase()), p.sex)
        assertEquals(weight, p.weightKg)
        assertEquals(Level.valueOf(level.uppercase()), p.level)
    }

    private fun createPlan(vararg days: List<Exercise>, sets: Int = 3, types: List<String> = emptyList()): Long {
        val request = mapOf("plan_name" to "운동 플랜", "days" to days.mapIndexed { i, day ->
            mapOf("day_name" to "Day ${i + 1}", "workout_type" to (types.getOrNull(i) ?: "FULL_BODY"), "exercises" to day.map {
                mapOf("exercise_id" to it.id, "sets" to sets, "min_reps" to 8, "max_reps" to 12, "rest_seconds" to 90)
            })
        })
        return ok(postJson("/api/v2/plans/custom", mapper.writeValueAsString(request))).path("plan_id").asLong().also { assertTrue(it > 0) }
    }

    private fun dashboard() = ok(call(get("/api/v2/plans/active").param("locale", "ko")))
    private fun tool(name: String, args: String = "{}"): JsonNode {
        val ctx = CoachToolContext(user, "ko", zone, ChatSafetyService.RiskProfile(locale = "ko"))
        val result = tools.execute(name, mapper.readTree(args), ctx)
        assertTrue(result.ok, "$name ${result.result}")
        return mapper.valueToTree(result.result)
    }

    private val JsonNode.id get() = path("exercise_id").asLong()
    private val JsonNode.kg get() = path("suggested_weight").asDouble()
    private val JsonNode.target get() = path("target_seconds").takeIf { it.isInt }?.asInt() ?: path("target_reps").asInt()
    private val JsonNode.rxId get() = path("prescription_id").asLong()
    private val JsonNode.moves get() = path("exercises").toList()

    private fun checkChat(e: JsonNode, chat: JsonNode) {
        assertEquals(e.id, chat.id)
        assertEquals(e["exercise_name"], chat["name"])
        assertEquals(e.kg, chat.path("suggested_kg").asDouble(0.0), "채팅 한 손/전체 무게 ${e.id}")
        assertEquals(e["target_reps"].asInt(), chat["reps"].asInt())
        assertEquals("${e["rep_lo"]}-${e["rep_hi"]}", chat["rep_range"].asText())
        assertEquals(e["target_seconds"].asInt(), chat.path("target_seconds").asInt())
        assertEquals(e["sets"], chat["sets"])
        assertEquals(e["rest_seconds"], chat["rest_seconds"])
        assertEquals(e["load_unit"], chat["load_unit"])
        assertEquals(e["reason"]["text"], chat["why"])
        assertEquals(e["catch_up"].asBoolean(), chat.path("catch_up").asBoolean())
        assertEquals(e["warmup_sets"].map { it["weight"].asDouble() to it["reps"].asInt() },
            chat.path("warmup_sets").map { val w = it.asText().split("kg x "); w[0].toDouble() to w[1].toInt() })
    }

    /** Day를 실제로 읽은 다음 /rx도 연다. 읽는 순서에 따라 연결되는 처방이 달라지면 안 된다. */
    private fun today(): JsonNode {
        val home = dashboard()
        val n = home["current_day"].asInt()
        val day = ok(dayApi(n))
        assertEquals(RECO3_ENGINE_VERSION, day.path("engine_version").asText(), "v2 폴백 $now")
        assertEquals(n, day["day_number"].asInt())
        assertTrue(day.moves.isNotEmpty())
        val chat = tool("get_today_workout")
        assertEquals("v3", chat.path("engine").asText())
        assertEquals(n, chat["day"].asInt())
        assertEquals(day.moves.map { it.id }, chat.moves.map { it.id })
        val result = facade.session(user.id, n, "ko")
        val input = result.loaded.input
        val ev = Evidence(input)
        val p = input.profile
        assertEquals(day.moves.map { it.id }, result.session.exercises.map { it.exerciseId })
        // 저장된 Day 의 종목은 사용자가 고른 것이라 제한 검사에서 뺀다(빼지 않고 injury_caution 으로 표시만, 12-17 대표 결정). 엔진이 넣은 보충·교체만 본다.
        val saved = input.plan?.days?.firstOrNull { it.dayNumber == n }?.exercises?.map { it.exerciseId }.orEmpty().toSet()
        for ((i, e) in day.moves.withIndex()) {
            val x = result.session.exercises[i]
            Kit.assertFeasible(x)
            val label = "$now Day $n ${x.slug} ${x.reason}"
            assertTrue(e.rxId > 0, label)
            assertTrue(e["target_reps"].isIntegralNumber && e["sets"].isIntegralNumber, label)
            assertEquals(x.targetSeconds ?: x.targetReps, e.target, label)
            assertEquals(x.loadKg ?: 0.0, e.kg, label)
            if (e.id !in saved) {
                assertTrue(e.id !in input.blockedExerciseIds, "부상 또는 장비 제한 $label")
                if (input.context.equipment.isNotEmpty()) {
                    assertTrue(e["equipment"].asText() in input.context.equipment + "BODYWEIGHT", label)
                }
            }
            x.rirTarget?.let { assertTrue(e["target_rpe"].asDouble() <= 10.0 - it, "목표 강도 $label") }
            if (x.isCompound && (Rules.isCautiousAge(p.age) || Rules.isBeginnerish(p.level))) assertTrue(e.target >= 8, label)
            if (x.loadKg != null) {
                val profile = ev.profileOf(e.id)!!
                val ladder = ev.ladder(profile)
                val space = ev.space(profile)
                val load = space.toEff(e.kg)
                val all = ev.accepted(e.id)
                val prev = all.lastOrNull()
                val lower = p.level == Level.BEGINNER && x.role == Role.MAIN &&
                    x.family in setOf(Family.SQUAT, Family.HINGE) && all.count { !it.workingWeight } < 4
                assertTrue(ladder.contains(load), label)
                assertEquals(e["load_steps"].map { it.asDouble() }, x.loadSteps)
                for (kg in x.loadSteps + x.warmups.map { it.loadKg } + listOfNotNull(x.adjust?.easyKg, x.adjust?.hardKg)) {
                    assertTrue(ladder.contains(space.toEff(kg)), "$kg / $label")
                }
                val minRir = 2 + (if (lower) 1 else 0) + (if (Rules.isCautiousAge(p.age)) 1 else 0)
                assertTrue(x.rirTarget!! >= minRir, "여유 ${minRir}회 $label")
                val lo = Rules.repLo(x.role, p)
                val table = Rules.tableE1rm(x.family, p) * Rules.onboardingMultiplier(p, x.family.lower) * profile.ratio!!
                val prior = table / (1 + (lo + 4) / 30.0)
                x.adjust?.hardKg?.let { assertTrue(space.toEff(it) >= load * 0.75 - 0.005, label) }
                x.adjust?.easyKg?.let {
                    // 13장 6-1, 7-1. 표보다 한참 낮을 때만 표까지(최대 두 배), 그 외에는 35% 또는 한 칸.
                    val ceiling = if (load < prior * 0.8) minOf(load * 2, prior) else load * 1.35
                    val max = if (lower) load * 1.15 else maxOf(ceiling, ladder.up(load) ?: load)
                    assertTrue(space.toEff(it) <= max + 0.005, "첫 세트 인상 $label")
                }
                if (prev == null && !x.belowLadder) {
                    val cap = table * 1.3 / (1 + (lo + 2) / 30.0)
                    assertTrue(load <= cap + 0.005, "첫 처방 상한 $cap / $label")
                }
                if (prev != null) {
                    if (load < prev.load * 0.9 - 0.005) {
                        assertTrue(e["reason"]["code"].asText() in setOf("RETURN_AFTER_BREAK", "TOO_HEAVY_DOWN", "STALL_RESET", "USER_SET"), label)
                    }
                    assertTrue(load >= prev.load * 0.75 - 0.005, label)
                    val up = ladder.up(prev.load) ?: prev.load
                    val max = when {
                        lower -> prev.load * 1.15
                        x.reason.code.name == "RETURN_UP" -> prev.rxBase ?: prev.load
                        x.reason.code.name == "EASY_UP" -> {
                            val limit = when {
                                prev.reduced -> minOf(prev.rxBase!!, prev.load * 1.25)
                                prev.load < prior * 0.8 -> minOf(prev.load * 2, prior)
                                Progression.easySignals(all.filterNot { it.workingWeight }, prev) >= 2 -> prev.load * 1.35
                                else -> prev.load * 1.10
                            }
                            maxOf(limit, up)
                        }
                        else -> maxOf(prev.load * 1.10, up)
                    }
                    assertTrue(load <= max + 0.005, "증량 상한 $max / $label")
                }
            }
            checkChat(e, chat.moves[i])
            val why = tool("explain_recommendation", """{"exercise_id":${e.id}}""")
            assertTrue(why["in_today_workout"].asBoolean())
            checkChat(e, why["prescription"])
            val rx = ok(rxApi(e.id))
            for (key in listOf("exercise_id", "exercise_name", "sets", "target_reps", "target_seconds", "rep_lo", "rep_hi", "suggested_weight",
                    "rest_seconds", "load_unit", "load_steps", "step_down_kg", "step_up_kg", "warmup_sets", "adjust", "ask_first_set",
                    "reason", "prescription_id", "confidence", "catch_up", "below_ladder", "quiet_check", "tempo", "swap", "swapped_from_exercise_id")) {
                assertEquals(e[key], rx[key], "Day와 rx의 $key / $label")
            }
        }
        return day
    }

    private fun start(moves: List<JsonNode>): Long {
        now = now.plusMinutes(1)
        val request = mapOf("workout_type" to "CUSTOM", "exercises" to moves.mapIndexed { i, e ->
            mapOf("exercise_id" to e.id, "order_index" to i, "sets" to e["sets"].asInt(), "target_reps" to e.target, "weight" to e.kg)
        })
        val r = postJson("/api/v2/workouts/start/new", mapper.writeValueAsString(request))
        assertEquals(201, r.status, r.contentAsString.take(300))
        val data = body(r)["data"]
        assertEquals(RECO3_ENGINE_VERSION, data["engine_version"].asText())
        return data["session_id"].asLong()
    }

    private fun feedback(sid: Long, e: JsonNode, stage: String, effort: String): JsonNode {
        val payload = mapOf("exercise_id" to e.id, "session_id" to sid, "prescription_id" to e.rxId, "stage" to stage, "effort" to effort)
        return ok(postJson("/api/v2/reco/feedback", mapper.writeValueAsString(payload)))
    }

    private data class SetLog(val kg: Double, val reps: Int, val doneAt: String? = null)

    private fun save(sid: Long, sets: Map<Long, List<SetLog>>, complete: Boolean): JsonNode =
        saveRows(sid, sets.toList(), complete)

    private fun saveRows(sid: Long, sets: List<Pair<Long, List<SetLog>>>, complete: Boolean): JsonNode {
        val rows = sets.mapIndexed { index, (id, logs) ->
            val row = mutableMapOf<String, Any>("exercise_id" to id)
            if (!complete) row["order_index"] = index
            row["sets"] = logs.mapIndexed { n, s ->
                mapOf("weight" to s.kg, "reps" to s.reps, "completed" to (s.doneAt != null), "completed_at" to s.doneAt,
                    if (complete) "rest_taken" to 90 else "set_number" to n + 1)
            }
            row
        }
        val extra = if (complete) "duration" to 45 else "last_updated" to AppTime.formatUtc(now)
        val request = mapOf("exercises" to rows, extra)
        val action = if (complete) "complete" else "update"
        return ok(putJson("/api/v2/workouts/$sid/$action", mapper.writeValueAsString(request)))
    }

    private fun finish(
        day: JsonNode, effort: String? = "OK", edit: (JsonNode) -> Double = { it.kg },
    ): Long {
        val planId = dashboard()["plan_id"].asLong()
        val moves = day.moves
        val sid = start(moves)
        val sets = moves.associate { e -> e.id to MutableList(e["sets"].asInt()) { SetLog(edit(e), e.target) } }
        for ((i, e) in moves.withIndex()) {
            val row = sets.getValue(e.id)
            for (j in row.indices) {
                now = now.plusMinutes(3)
                row[j] = row[j].copy(doneAt = AppTime.formatUtc(now))
                if (j == 0 && e["ask_first_set"].asBoolean() && effort != null) {
                    assertTrue(feedback(sid, e, "FIRST_SET", effort)["applied"].asBoolean())
                    val adjusted = e["adjust"].path("${effort.lowercase()}_kg")
                    if (adjusted.isNumber) for (k in 1..row.lastIndex) {
                        if (row[k].kg == e.kg) row[k] = row[k].copy(kg = adjusted.asDouble())
                    }
                }
                if (i == 0 && j == 0) save(sid, sets, complete = false)
            }
            if (i > 0 && effort != null) feedback(sid, e, "EXERCISE", effort)
        }
        save(sid, sets, complete = false)
        now = now.plusMinutes(2)
        val summary = save(sid, sets, complete = true)["summary"]
        assertEquals(sets.values.sumOf { it.size }, summary["total_sets"].asInt())
        if (effort != null) feedback(sid, moves.first(), "EXERCISE", effort)
        val saved = sessionRepository.findById(sid).orElseThrow()
        assertNull(saved.dataQuality)
        assertEquals(SessionStatus.COMPLETED, saved.status)
        assertEquals(planId, saved.planId, "Day를 본 뒤 rx도 조회한 세션")
        val n = day["day_number"].asInt()
        assertEquals(n, saved.planDayNumber)
        val wes = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sid)
        assertEquals(moves.map { it.id }, wes.map { it.exercise.id })
        for ((e, we) in moves.zip(wes)) {
            assertEquals(e.rxId, we.prescriptionId, "사용자가 본 처방 ${e.id}")
            assertEquals(sid, prescriptionRepository.findById(e.rxId).orElseThrow().sessionId, "피드백이 먼저 붙은 처방 ${e.id}")
            assertEquals(effort, Reco3InputLoader.effortOf(we.effort)?.name)
            assertEquals(effort.takeIf { e["ask_first_set"].asBoolean() }, Reco3InputLoader.effortOf(we.firstSetEffort)?.name)
            val actual = setRepository.findByWorkoutExerciseId(we.id).sortedBy { it.setNumber }
            assertEquals(sets.getValue(e.id).size, actual.size)
            for ((s, expected) in actual.zip(sets.getValue(e.id))) {
                assertTrue(s.completed)
                assertEquals(expected.reps, s.reps)
                assertEquals(expected.kg, s.weight)
                assertEquals(e.target, s.prescribedReps)
                assertEquals(abs(expected.kg - e.kg) > 0.005, s.edited)
            }
        }
        val strength = ok(strengthApi())["items"].associateBy { it.id }
        for (e in moves.filter { it.kg > 0 }) {
            val item = strength.getValue(e.id)
            assertEquals(sets.getValue(e.id).last().kg, item["load_kg"].asDouble())
            assertEquals(e.target, item["reps"].asInt())
            assertEquals(e["load_unit"], item["load_unit"])
            assertEquals("HISTORY", item["source"].asText())
        }
        ok(putJson("/api/v2/plans/active/days/$n/complete", "{}"))
        return sid
    }

    /** 실제로 채운 기록이 같은 종목의 다음 목표로 이어지는지 종목별로 비교한다. */
    private fun train(times: Int = 7, effort: String? = "OK", edit: (Int, JsonNode) -> Double = { _, e -> e.kg }): List<JsonNode> {
        val days = List(times) { i ->
            val day = today()
            finish(day, effort) { edit(i, it) }
            now = now.plusDays(3)
            day
        }
        for ((id, rows) in days.flatMap { it.moves }.groupBy { it.id }.filterValues { it.size >= 3 }) {
            val first = rows.first()
            assertTrue(rows.drop(1).any { it.kg > first.kg || it.target > first.target || it["tempo"].asBoolean() },
                "꾸준히 완료했는데 정체 $id ${rows.map { it.kg to it.target }}")
        }
        return days
    }

    private fun goblet() = exerciseRepository.findBySlug("dumbbell-goblet-squat")!!
    private fun pushup() = exerciseRepository.findBySlug("knee-push-up")!!

    @Test
    fun `onboarding alone supplies age and sex to the first recommendation`() {
        onboard("j-sync", age = 14, sex = "female", weight = 46.0, sync = false)
        createPlan(listOf(dumbbellBench()))
        today()
    }

    @Test
    fun `beginner follows a two day split for four weeks`() {
        onboard("j-new")
        createPlan(listOf(bench(), curl(), plank()), listOf(squat(), deadlift()))
        val days = train(times = 10)
        assertEquals(List(10) { it % 2 + 1 }, days.map { it["day_number"].asInt() })
        assertEquals(2, days.first().moves.first()["sets"].asInt())
        assertEquals(3, days.last().moves.first()["sets"].asInt())
    }

    @Test
    fun `51kg novice gets an available substitute for an empty bar and progresses on it`() {
        onboard("j-woman", sex = "female", weight = 51.0, level = "novice")
        dumbbellBench()
        createPlan(listOf(bench(), curl()))
        val days = train()
        assertEquals(bench().id, days.first().moves.first()["swapped_from_exercise_id"].asLong())
        assertFalse(days.first().moves.first()["below_ladder"].asBoolean())
    }

    @Test
    fun `a move the engine swapped in can itself be replaced from the screen`() {
        onboard("j-woman-swap", sex = "female", weight = 51.0, level = "novice")
        dumbbellBench()
        createPlan(listOf(bench(), curl()))
        val shown = today().moves.first()
        assertEquals(bench().id, shown["swapped_from_exercise_id"].asLong())
        // 화면엔 바뀐 종목이 보이는데 플랜엔 벤치프레스가 들어 있다 — 예전엔 "플랜에 없는 종목"이라며 400
        val r = postJson("/api/v2/programs/enrollment/override", """{"original_exercise_id":${shown.id},"substitute_exercise_id":${pushup().id}}""")
        assertEquals(200, r.status, r.contentAsString.take(300))
        val ids = today().moves.map { it.id }
        assertTrue(pushup().id in ids && shown.id !in ids && bench().id !in ids, "$ids")
    }

    @Test
    fun `14 year old strength trainee always gets at least eight compound reps`() {
        onboard("j-14", age = 14, weight = 47.0, level = "intermediate", goal = "strength")
        createPlan(listOf(dumbbellBench(), goblet()))
        train()
    }

    @Test
    fun `65 year old strength trainee keeps an extra rep in reserve`() {
        onboard("j-65", age = 65, level = "intermediate", goal = "strength")
        createPlan(listOf(dumbbellBench(), curl()))
        train()
    }

    @Test
    fun `quiet lifter progresses past two raises without pressing a chip`() {
        onboard("j-quiet", level = "intermediate")
        createPlan(listOf(bench()))
        ok(putWorkingWeight(bench().id, """{"load_kg":60,"reps":10}"""))
        now = now.plusMinutes(1)
        val rows = train(times = 14, effort = null).map { it.moves.single() }
        assertTrue(rows.any { it["quiet_check"].asBoolean() })
        assertTrue(rows.last().kg >= 67.5, "${rows.map { it.kg to it.target }}")
    }

    @Test
    // 대표 결정(12-17): 저장된 종목은 빼지 않고, 어느 부상에 부담이 가는지 표시만 한다 — 할지 말지는 사용자가 정한다.
    fun `a later knee injury keeps the exercises the user saved and only marks them`() {
        onboard("j-knee")
        createPlan(listOf(squat(), bench(), curl()))
        assertTrue(today().moves.all { it["injury_caution"].isArray && it["injury_caution"].isEmpty }, "부상이 없으면 표시도 없다")
        val before = today().moves.associate { it.id to listOf(it["sets"], it["target_reps"], it["suggested_weight"]) }
        ok(putJson("/api/users/profile", """{"injuries":["knee:severe","shoulder"]}"""))
        val moves = today().moves
        assertEquals(before, moves.associate { it.id to listOf(it["sets"], it["target_reps"], it["suggested_weight"]) }, "표시가 처방을 바꾸지 않는다")
        fun caution(node: JsonNode) = node["injury_caution"].map { it.asText() }
        assertEquals(listOf("knee"), caution(moves.single { it.id == squat().id }))
        assertEquals(listOf("shoulder"), caution(moves.single { it.id == bench().id }))
        assertEquals(emptyList<String>(), caution(moves.single { it.id == curl().id }))
        assertEquals(listOf("knee"), caution(ok(rxApi(squat().id))), "종목 하나를 물어도 같다")
        // 온보딩 직후 10분은 앱이 보내는 빈 부상 목록을 무시한다(OnboardingInjuryGuard) — 그 뒤에 지운 경우를 본다
        onboardingInjuryGuard.clock = { System.currentTimeMillis() + OnboardingInjuryGuard.WINDOW_MS + 1 }
        try {
            ok(putJson("/api/users/profile", """{"injuries":[]}"""))
        } finally {
            onboardingInjuryGuard.clock = System::currentTimeMillis
        }
        assertTrue(today().moves.all { it["injury_caution"].isEmpty }, "부상을 지우면 표시도 사라진다")
    }

    @Test
    fun `home training with only dumbbells and bodyweight progresses in kg reps and seconds`() {
        onboard("j-home", equipment = listOf("bodyweight", "dumbbell"))
        createPlan(listOf(dumbbellBench(), pushup(), plank()))
        val days = train(times = 9)
        assertTrue(days.last().moves.any { it["tempo"].asBoolean() })
    }

    @Test
    fun `six weeks away reduces once and restores the demonstrated weight`() {
        onboard("j-return", level = "intermediate")
        createPlan(listOf(bench(), curl()))
        ok(putWorkingWeight(bench().id, """{"load_kg":60,"reps":8}"""))
        now = now.plusMinutes(1)
        val last = train(6).last().moves.first()
        now = now.plusDays(39)
        val back = train(6).map { it.moves.first() }
        assertEquals("RETURN_AFTER_BREAK", back.first()["reason"]["code"].asText())
        assertTrue(back.first().kg / last.kg in 0.85..0.95)
        assertTrue(back.take(4).any { it.kg >= last.kg })
    }

    @Test
    fun `changing plans preserves the lift and matches the old day by exercises`() {
        onboard("j-plan")
        val old = createPlan(listOf(bench(), curl()), listOf(plank(), goblet()))
        train(5)
        val new = createPlan(listOf(goblet(), plank()), listOf(curl(), bench()))
        assertNotEquals(old, new)
        assertEquals(1, dashboard()["current_day"].asInt())
        assertEquals(1, train(6).first()["day_number"].asInt())
    }

    @Test
    fun `two sessions on one calendar day have independent prescriptions and feedback`() {
        onboard("j-twice", level = "intermediate")
        createPlan(listOf(bench()))
        val morning = today()
        finish(morning, "HARD")
        now = now.plusHours(8)
        val evening = today()
        assertNotEquals(morning.moves.single().rxId, evening.moves.single().rxId)
        finish(evening, "OK")
        now = now.plusDays(3)
        train()
    }

    @Test
    fun `edits teach quarter kg steps without rounding in chat`() {
        onboard("j-edits")
        createPlan(listOf(dumbbellBench(), plank()))
        val days = train { i, e -> if (e.id == dumbbellBench().id) 6.25 + i * 0.5 else e.kg }
        assertEquals(6.25, days[1].moves.first().kg)
    }

    @Test
    fun `unfinished heavier attempt survives complete without counting as a success`() {
        onboard("j-fail", level = "intermediate")
        createPlan(listOf(bench()))
        val e = ok(dayApi(1)).moves.single()
        val sid = start(listOf(e))
        now = now.plusMinutes(3)
        val heavier = e.kg + 10
        val sets = mapOf(e.id to listOf(SetLog(e.kg, e.target, AppTime.formatUtc(now)), SetLog(heavier, 2)))
        feedback(sid, e, "FIRST_SET", "EASY")
        save(sid, sets, complete = false)
        now = now.plusMinutes(4)
        val summary = save(sid, sets, complete = true)["summary"]
        assertEquals(1, summary["total_sets"].asInt())
        assertEquals(e.kg * e.target, summary["total_volume"].asDouble())
        val detail = ok(call(get("/api/v2/workouts/$sid")))
        assertEquals(1, detail.moves.single()["sets"].size(), "기록 화면에는 완료한 한 세트")
        val stats = ok(call(get("/api/v2/stats/workout-completion").param("sessionId", sid.toString())))
        assertEquals(1, stats["session"]["total_sets"].asInt())
        assertEquals(1, workoutExerciseRepository.countSetsByUserAndExercise(user.id, e.id))
        assertEquals(e.kg, workoutExerciseRepository.calculateAverageWeight(user.id, e.id))
        val history = facade.load(user.id).input.history
        assertEquals(1, history.count { !it.completed && it.loadKg == heavier && it.reps == 2 })
        assertEquals(e.kg, ok(strengthApi())["items"].single()["load_kg"].asDouble())
        now = now.plusDays(3)
        val next = ok(dayApi(1)).moves.single()
        assertTrue(next.kg > e.kg && next.kg < heavier, "성공 ${e.kg} / 실패 $heavier / 다음 ${next.kg}")
    }

    @Test
    fun `a stale feedback prescription never belongs to two sessions`() {
        onboard("j-stale")
        createPlan(listOf(bench()))
        val e = ok(dayApi(1)).moves.single()
        val am = start(listOf(e))
        now = now.plusMinutes(3)
        val sets = mapOf(e.id to listOf(SetLog(e.kg, e.target, AppTime.formatUtc(now))))
        save(am, sets, complete = true)
        now = now.plusHours(8)
        val newer = ok(dayApi(1)).moves.single()
        val pm = start(listOf(newer))
        feedback(pm, e, "FIRST_SET", "HARD")
        now = now.plusMinutes(3)
        save(pm, mapOf(e.id to listOf(SetLog(newer.kg, newer.target, AppTime.formatUtc(now)))), complete = true)
        assertEquals(newer.rxId, workoutExerciseRepository.findBySessionIdOrderByOrderInSession(pm).single().prescriptionId)
        assertEquals(am, prescriptionRepository.findById(e.rxId).orElseThrow().sessionId)
        assertEquals(pm, prescriptionRepository.findById(newer.rxId).orElseThrow().sessionId)
    }

    @Test
    fun `cardio seconds from Flutter are not truncated to a hundred reps`() {
        onboard("j-time")
        val treadmill = exerciseRepository.findBySlug("treadmill-walking")!!
        createPlan(listOf(treadmill), sets = 1)
        val e = today().moves.single()
        assertEquals(600, e.target)
        val sid = start(listOf(e))
        now = now.plusMinutes(10)
        val sets = mapOf(e.id to listOf(SetLog(0.0, e.target, AppTime.formatUtc(now))))
        save(sid, sets, complete = false)
        save(sid, sets, complete = true)
        val saved = setRepository.findByWorkoutExerciseId(workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sid).single().id).single()
        assertEquals(600, saved.reps)
        assertEquals(600, saved.prescribedReps)
        assertEquals(600, facade.load(user.id).input.history.single().reps)
    }

    @Test
    fun `reopening a day after changing working weight twice links the last shown value`() {
        onboard("j-reopen")
        createPlan(listOf(bench()))
        fun choose(kg: Int): JsonNode {
            now = now.plusMinutes(1)
            ok(putWorkingWeight(bench().id, """{"load_kg":$kg,"reps":10}"""))
            return ok(dayApi(1)).moves.single()
        }
        choose(40)
        choose(50)
        val chosen = choose(40)
        val sid = start(listOf(chosen))
        now = now.plusMinutes(3)
        save(sid, mapOf(chosen.id to listOf(SetLog(40.0, 10, AppTime.formatUtc(now)))), complete = true)
        val we = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sid).single()
        assertEquals(chosen.rxId, we.prescriptionId, "40 → 50 → 40")
        assertEquals(false, setRepository.findByWorkoutExerciseId(we.id).single().edited)
    }

    @Test
    fun `quarter kg working weight is identical in all three views`() {
        onboard("j-kg")
        createPlan(listOf(dumbbellBench()))
        ok(putWorkingWeight(dumbbellBench().id, """{"load_kg":6.25,"reps":10}"""))
        assertEquals(6.25, today().moves.single().kg)
    }

    @Test
    fun `new equipment limits also apply to recommendations on the existing plan`() {
        onboard("j-gear")
        createPlan(listOf(bench(), dumbbellBench(), curl()))
        ok(putJson("/api/users/profile", """{"available_equipment":["bodyweight","dumbbell"]}"""))
        assertTrue(today().moves.none { it["equipment"].asText() == "BARBELL" })
    }

    @Test
    fun `rotation counts the issued sets instead of five sets from the plan editor`() {
        onboard("j-split")
        createPlan(listOf(dumbbellBench()), listOf(goblet()), sets = 5)
        val day = today()
        assertEquals(2, day.moves.single()["sets"].asInt())
        finish(day)
        now = now.plusDays(3)
        assertEquals(2, dashboard()["current_day"].asInt(), "첫날의 두 세트를 전부 채웠다")
        assertEquals(2, today()["day_number"].asInt())
    }

    @Test
    fun `two sets out of six issued sets are not a finished day`() {
        onboard("j-short")
        createPlan(listOf(bench(), curl(), plank()), listOf(goblet()), sets = 1)
        val day = today()
        val sid = start(day.moves)
        now = now.plusMinutes(3)
        val rows = day.moves.associate { e ->
            e.id to List(e["sets"].asInt()) {
                now = now.plusMinutes(3)
                SetLog(e.kg, e.target, if (e == day.moves.first()) AppTime.formatUtc(now) else null)
            }
        }
        save(sid, rows, complete = true)
        now = now.plusDays(3)
        assertEquals(1, dashboard()["current_day"].asInt())
    }

    @Test
    fun `the final Flutter list supersedes an exercise removed after sync`() {
        onboard("j-delete")
        createPlan(listOf(bench(), curl()))
        val day = today()
        val sid = start(day.moves)
        val first = day.moves.first()
        val last = day.moves.last()
        now = now.plusMinutes(3)
        save(sid, mapOf(first.id to listOf(SetLog(first.kg, first.target, AppTime.formatUtc(now)))), complete = false)
        now = now.plusMinutes(3)
        val rows = mapOf(last.id to listOf(SetLog(last.kg, last.target, AppTime.formatUtc(now))))
        save(sid, rows, complete = false)
        val summary = save(sid, rows, complete = true)["summary"]
        assertEquals(1, summary["total_sets"].asInt())
        assertEquals(listOf(last.id), facade.load(user.id).input.history.map { it.exerciseId })
        assertEquals(listOf(last.id), ok(strengthApi())["items"].map { it.id })
    }

    @Test
    fun `an easy first set uses the offered step and respects manual edits`() {
        onboard("j-easy", level = "intermediate")
        createPlan(listOf(dumbbellBench(), curl()))
        val day = today()
        assertTrue(day.moves.first()["adjust"]["easy_kg"].isNumber)
        finish(day, "EASY") { if (it.id == curl().id) 8.25 else it.kg }
        now = now.plusDays(3)
        val next = today()
        assertTrue(next.moves.first().kg >= day.moves.first()["adjust"]["easy_kg"].asDouble())
        assertTrue(next.moves.last().kg >= 8.25)
        finish(next, "OK")
    }

    @Test
    fun `an assisted pullup at zero is still an explicit weight in chat`() {
        onboard("j-assist", level = "intermediate")
        val assisted = exerciseRepository.findBySlug("assisted-pull-up")!!
        createPlan(listOf(assisted))
        ok(putWorkingWeight(assisted.id, """{"load_kg":0,"reps":10}"""))
        val move = today().moves.single()
        assertEquals("ASSIST", move["load_unit"].asText())
        assertEquals(0.0, move.kg)
        assertEquals("0", tool("get_today_workout").moves.single().path("suggested_kg").asText())
    }

    @Test
    fun `the onboarding template works for a light beginner without equipment`() {
        onboard("j-preset", age = 17, sex = "female", weight = 43.0, equipment = listOf("bodyweight"))
        val body = """{"experience_level":"beginner","goals":["muscle_gain"],"gender":"female","age":17,
            "weekly_days":3,"session_duration":45,"equipment":["bodyweight"],"injuries":[],"locale":"ko"}"""
        val code = ok(postJson("/api/v2/templates/recommend", body))["template_code"].asText()
        assertTrue(code.isNotBlank())
        val dashboard = ok(postJson("/api/v2/templates/$code/apply?locale=ko", """{"equipment":["bodyweight"]}"""))
        assertTrue(dashboard["plan_id"].asLong() > 0)
        val visits = train(9, effort = null)
        assertTrue(visits.first().moves.size <= 4)
        assertTrue(visits.flatMap { it.moves }.all { it["equipment"].asText() == "BODYWEIGHT" })
        assertTrue(visits.flatMap { it.moves }.groupBy { it.id }.any { it.value.size >= 3 })
    }

    @Test
    fun `the last shown day wins even after an older unclaimed preview`() {
        onboard("j-older")
        createPlan(listOf(bench()))
        val before = ok(dayApi(1)).moves.single()
        now = now.plusMinutes(2)
        ok(putWorkingWeight(before.id, """{"load_kg":65,"reps":10}"""))
        val chosen = today()
        finish(chosen, null)
        assertNull(prescriptionRepository.findById(before.rxId).orElseThrow().sessionId)
        now = now.plusHours(6)
        val sid = start(listOf(chosen.moves.first()))
        now = now.plusMinutes(3)
        save(sid, mapOf(before.id to listOf(SetLog(65.0, 10, AppTime.formatUtc(now)))), complete = true)
        assertNull(workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sid).single().prescriptionId)
        assertNull(prescriptionRepository.findById(before.rxId).orElseThrow().sessionId)
    }

    @Test
    fun `a second block of the same movement survives both saves`() {
        onboard("j-duplicate")
        createPlan(listOf(dumbbellBench(), curl()))
        val day = today()
        val moves = day.moves + listOf(day.moves.first())
        val sid = start(moves)
        val rows = moves.mapIndexed { i, e ->
            now = now.plusMinutes(3)
            e.id to listOf(SetLog(e.kg, e.target - i, AppTime.formatUtc(now)))
        }
        assertEquals(3, saveRows(sid, rows, complete = false)["completed_sets"].asInt())
        assertEquals(3, saveRows(sid, rows, complete = true)["summary"]["total_sets"].asInt())
        val wes = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sid)
        assertEquals(moves.map { it.id }, wes.map { it.exercise.id })
        assertEquals(rows.map { it.second.single().reps }, wes.map { setRepository.findByWorkoutExerciseId(it.id).single().reps })
        assertEquals(3, facade.load(user.id).input.history.size)
    }

    @Test
    fun `a first set answer before an added movement exists wins over a newer preview`() {
        onboard("j-pending")
        createPlan(listOf(bench()))
        val sid = start(today().moves)
        now = now.plusMinutes(1)
        val id = dumbbellBench().id
        val first = ok(rxApi(id))
        assertFalse(feedback(sid, first, "FIRST_SET", "HARD")["applied"].asBoolean())
        now = now.plusMinutes(1)
        ok(putWorkingWeight(id, """{"load_kg":12,"reps":10}"""))
        val preview = ok(rxApi(id))
        assertNotEquals(first.rxId, preview.rxId)
        now = now.plusMinutes(2)
        save(sid, mapOf(id to listOf(SetLog(first.kg, first.target, AppTime.formatUtc(now)))), complete = true)
        val we = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sid).single { it.exercise.id == id }
        assertEquals("HARD", Reco3InputLoader.effortOf(we.firstSetEffort)?.name)
        assertEquals(first.rxId, we.prescriptionId)
        assertEquals(sid, prescriptionRepository.findById(first.rxId).orElseThrow().sessionId)
        assertNull(prescriptionRepository.findById(preview.rxId).orElseThrow().sessionId)
        assertFalse(setRepository.findByWorkoutExerciseId(we.id).single().edited!!)
    }

    @Test
    fun `a skipped lower day is offered for two sets in every view and can be dismissed`() {
        onboard("j-catch", level = "intermediate")
        createPlan(listOf(bench(), curl(), plank()), listOf(squat(), deadlift()), types = listOf("UPPER", "LOWER"))
        repeat(4) {
            ok(putJson("/api/v2/plans/active/current-day", """{"day_number":1}"""))
            val day = today()
            assertEquals(1, day["day_number"].asInt())
            assertFalse(day.moves.any { it["catch_up"].asBoolean() })
            finish(day)
            now = now.plusDays(4)
        }
        ok(putJson("/api/v2/plans/active/current-day", """{"day_number":1}"""))
        val offered = today().moves.first()
        assertTrue(offered["catch_up"].asBoolean())
        assertEquals(2, offered["sets"].asInt())
        assertEquals(squat().id, offered.id)
        ok(postJson("/api/v2/reco/catch-up/dismiss", """{"exercise_id":${offered.id}}"""))
        val day = today()
        assertFalse(day.moves.any { it["catch_up"].asBoolean() || it.id == offered.id })
        finish(day)
    }

    @Test
    fun `the day intensity does not demand more than the protected prescription`() {
        onboard("j-rpe", age = 14, level = "intermediate")
        createPlan(listOf(dumbbellBench()))
        val e = today().moves.single()
        val rx = prescriptionRepository.findById(e.rxId).orElseThrow()
        assertTrue(e["target_rpe"].asDouble() <= 10.0 - rx.rirTarget!!, "target_rpe=${e["target_rpe"]}, rir=${rx.rirTarget}")
    }

    @Test
    fun `an existing plan whose exercises are all restricted stays on v3 with the saved moves`() {
        onboard("j-block")
        createPlan(listOf(squat(), deadlift()))
        ok(putJson("/api/users/profile", """{"injuries":["knee:severe"]}"""))
        val day = ok(dayApi(1))
        assertEquals(RECO3_ENGINE_VERSION, day.path("engine_version").asText())
        assertEquals(setOf(squat().id, deadlift().id), day.moves.map { it.id }.toSet())
        assertEquals(setOf(squat().id, deadlift().id), tool("get_today_workout").moves.map { it.id }.toSet())
    }

    @Test
    fun `a custom plan keeps the barbell move a home trainee chose`() {
        onboard("j-stale-kit", equipment = listOf("dumbbell", "bodyweight"))
        val pullup = exerciseRepository.findBySlug("pull-up-normal-grip")!!
        createPlan(listOf(bench(), pullup, dumbbellBench(), plank()))
        val ids = today().moves.map { it.id }
        assertTrue(bench().id in ids && dumbbellBench().id in ids && plank().id in ids)
    }

    @Test
    fun `slow manual completion retains the missed effort without creating a record`() {
        onboard("j-unchecked")
        createPlan(listOf(dumbbellBench(), curl()))
        val day = today()
        val sid = start(day.moves)
        val skipped = day.moves.last()
        now = now.plusMinutes(3)
        val request = day.moves.associate { e ->
            e.id to listOf(SetLog(e.kg, e.target, if (e == skipped) null else AppTime.formatUtc(now)))
        }
        save(sid, request, complete = false)
        now = now.plusMinutes(3)
        val done = save(sid, request, complete = true)
        assertEquals(1, done["summary"]["total_sets"].asInt())
        assertEquals(1, done["achievements"]["new_personal_records"].size())
        assertTrue(feedback(sid, skipped, "EXERCISE", "HARD")["applied"].asBoolean())
        val h = facade.load(user.id).input.history.single { it.exerciseId == skipped.id }
        assertFalse(h.completed)
        assertEquals("HARD", h.effort?.name)
        assertFalse(ok(strengthApi())["items"].any { it.id == skipped.id })
        assertEquals(0, workoutExerciseRepository.countSetsByUserAndExercise(user.id, skipped.id))
    }

    @Test
    fun `removing unfinished blocks does not turn one completed set into a whole day`() {
        onboard("j-partial")
        createPlan(listOf(bench(), curl(), plank()), listOf(goblet()), sets = 1)
        val day = today()
        assertEquals(6, day.moves.sumOf { it["sets"].asInt() })
        val sid = start(day.moves)
        val first = day.moves.first()
        now = now.plusMinutes(4)
        save(sid, mapOf(first.id to listOf(SetLog(first.kg, first.target, AppTime.formatUtc(now)))), complete = true)
        now = now.plusDays(3)
        assertEquals(1, dashboard()["current_day"].asInt(), "발행한 6세트 중 1세트만 마쳤다")
    }

    @Test
    fun `a queued chip cannot overwrite a later correction of the same stage`() {
        onboard("j-queued")
        createPlan(listOf(dumbbellBench()))
        val e = today().moves.single()
        val earlier = mapOf("exercise_id" to e.id, "prescription_id" to e.rxId, "stage" to "FIRST_SET", "effort" to "EASY")
        assertFalse(ok(postJson("/api/v2/reco/feedback", mapper.writeValueAsString(earlier)))["applied"].asBoolean())
        val sid = start(listOf(e))
        now = now.plusMinutes(3)
        assertTrue(feedback(sid, e, "FIRST_SET", "HARD")["applied"].asBoolean())
        now = now.plusMinutes(3)
        val first = mapOf(e.id to listOf(SetLog(e.kg, e.target, AppTime.formatUtc(now))))
        save(sid, first, complete = false)
        save(sid, first, complete = true)
        val we = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sid).single()
        assertEquals("HARD", Reco3InputLoader.effortOf(we.firstSetEffort)?.name)
        assertEquals(e.rxId, we.prescriptionId)
    }

    @Test
    fun `queued answers at the same instant retain the last answer for each stage`() {
        onboard("j-both")
        createPlan(listOf(bench()))
        val sid = start(today().moves)
        val e = ok(rxApi(curl().id))
        for ((stage, effort) in listOf("FIRST_SET" to "HARD", "FIRST_SET" to "OK", "EXERCISE" to "EASY")) {
            assertFalse(feedback(sid, e, stage, effort)["applied"].asBoolean())
        }
        now = now.plusMinutes(4)
        save(sid, mapOf(e.id to listOf(SetLog(e.kg, e.target, AppTime.formatUtc(now)))), complete = true)
        val we = workoutExerciseRepository.findBySessionIdOrderByOrderInSession(sid).single()
        assertEquals("OK", Reco3InputLoader.effortOf(we.firstSetEffort)?.name)
        assertEquals("EASY", Reco3InputLoader.effortOf(we.effort)?.name)
        assertEquals(e.rxId, we.prescriptionId)
    }

    @Test
    fun `a returner who follows an easy adjustment can get back to the previous machine pin`() {
        onboard("j-recover", level = "intermediate")
        val press = exerciseRepository.findBySlug("chest-press-machine")!!
        createPlan(listOf(press))
        ok(putWorkingWeight(press.id, """{"load_kg":50,"reps":10}"""))
        now = now.plusMinutes(1)
        val before = today()
        assertEquals(50.0, before.moves.single().kg)
        finish(before)
        now = now.plusDays(112)
        val day = today()
        val e = day.moves.single()
        assertEquals("RETURN_AFTER_BREAK", e["reason"]["code"].asText())
        assertEquals(40.0, e.kg)
        assertTrue(e["ask_first_set"].asBoolean())
        assertEquals(45.0, e["adjust"]["easy_kg"].asDouble())
        val sid = start(day.moves)
        now = now.plusMinutes(3)
        feedback(sid, e, "FIRST_SET", "EASY")
        val first = SetLog(e.kg, e.target, AppTime.formatUtc(now))
        save(sid, mapOf(e.id to listOf(first, SetLog(45.0, e.target))), complete = false)
        now = now.plusMinutes(3)
        save(sid, mapOf(e.id to listOf(first, SetLog(45.0, e.target, AppTime.formatUtc(now)))), complete = true)
        feedback(sid, e, "EXERCISE", "OK")
        now = now.plusDays(3)
        val next = today().moves.single()
        assertEquals("RETURN_UP", next["reason"]["code"].asText())
        assertEquals(50.0, next.kg)
    }

    @Test
    fun `bodyweight alternatives in chat respect injuries even outside the plan`() {
        onboard("j-hints")
        val row = exerciseRepository.findBySlug("inverted-row")!!
        val pull = exerciseRepository.findBySlug("pull-up-normal-grip")!!
        val extension = exerciseRepository.findBySlug("superman-pulls")!!
        createPlan(listOf(row))
        val original = tool("get_today_workout").moves.single()
        assertEquals(pull.id, original["harder_variant"].id)
        assertEquals(extension.id, original["easier_variant"].id)
        ok(putJson("/api/users/profile", """{"injuries":["knee:severe","shoulder:severe"]}"""))
        val restricted = tool("get_today_workout").moves.single()
        assertEquals(row.id, restricted.id)
        assertFalse(restricted.has("harder_variant"), "어깨 부상 뒤 철봉 풀업")
        assertFalse(restricted.has("easier_variant"), "무릎 부상 뒤 햄스트링 동작")
    }
}
