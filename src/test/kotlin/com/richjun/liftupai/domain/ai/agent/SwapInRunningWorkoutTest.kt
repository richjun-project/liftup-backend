package com.richjun.liftupai.domain.ai.agent

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.richjun.liftupai.domain.ai.dto.ToolUseCompat
import com.richjun.liftupai.domain.ai.service.ChatSafetyService
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.user.entity.ExperienceLevel
import com.richjun.liftupai.domain.user.entity.PTStyle
import com.richjun.liftupai.domain.user.entity.UserProfile
import com.richjun.liftupai.domain.user.entity.UserSettings
import com.richjun.liftupai.domain.user.repository.UserProfileRepository
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.workout.api.ApiTestSupport
import com.richjun.liftupai.domain.workout.repository.ExerciseRepository
import com.richjun.liftupai.domain.workout.service.UserPlanService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import java.time.ZoneId

/**
 * 2026-12-17 유료 사용자(524, 앱 2.0.2)가 운동 중 겪은 순서를 그대로 밟는다.
 * 채팅으로 종목을 바꿨는데 운동 화면엔 예전 종목이 남았고(①), 화면에서 직접 바꾸려 하면 3번 모두 400(②), 채팅의 '오늘 운동 시작'이
 * 10세트 한 운동을 닫고 새로 시작했고(③), "데이터가 사라졌다"는 말에 코치가 저장된 기록을 두고 기록이 없다고 했다(④).
 */
class SwapInRunningWorkoutTest : ApiTestSupport() {
    @Autowired private lateinit var toolbox: CoachToolbox
    @Autowired private lateinit var profileRepository: UserProfileRepository
    @Autowired private lateinit var settingsRepository: UserSettingsRepository
    @Autowired private lateinit var userPlanService: UserPlanService
    @Autowired private lateinit var exerciseRepository: ExerciseRepository
    @Autowired private lateinit var coachAgentService: CoachAgentService

    private val mapper = jacksonObjectMapper()

    @AfterEach
    fun restoreAgent() { coachAgentService.mode = "off"; coachAgentService.modelOverride = null }

    private fun tool(user: User, name: String, json: String = "{}", app: String? = NEW_APP) = toolbox.execute(
        name, mapper.readTree(json), CoachToolContext(user, "ko", ZoneId.of("Asia/Seoul"), ChatSafetyService.RiskProfile(locale = "ko"), appVersion = app),
    )

    private fun swap(user: User, from: Long, to: Long, app: String? = NEW_APP) =
        tool(user, "swap_exercise_in_plan", """{"from_exercise_id":$from,"to_exercise_id":$to}""", app)

    private fun seeded(prefix: String, template: String? = "advanced_pplul"): User {
        val user = newUser(prefix)
        profileRepository.save(UserProfile(user = user).apply {
            experienceLevel = ExperienceLevel.ADVANCED; age = 26; gender = "male"; ptStyle = PTStyle.SPARTAN
            availableEquipment = mutableSetOf("BARBELL", "DUMBBELL", "MACHINE", "CABLE", "BODYWEIGHT"); weeklyWorkoutDays = 5; workoutDuration = 60
        })
        settingsRepository.save(UserSettings(user = user).apply { language = "ko"; timeZone = "Asia/Seoul" })
        template?.let { userPlanService.applyTemplate(user, it, null, "ko") }
        loginAs(user)
        return user
    }

    private fun planIds(user: User): List<List<Long>> = userPlanService.getActivePlan(user.id)!!.let { p ->
        (1..p.totalDays).map { d -> userPlanService.getDayWorkoutV2(user.id, d, locale = "ko").exercises.map { it.exerciseId } }
    }

    /** 플랜에 없고 이 사람이 해도 되는 종목들 */
    private fun fresh(user: User, n: Int): List<Long> {
        val inPlan = userPlanService.getActivePlan(user.id)?.let { planIds(user).flatten() }.orEmpty().toSet()
        return exerciseRepository.findAll().filter { it.id !in inPlan && userPlanService.additionRefusal(user.id, it) == null }.take(n).map { it.id }
    }

    private fun send(path: String, json: String) = call(post(path).contentType(MediaType.APPLICATION_JSON).content(json))

    private fun start(ids: List<Long>): Long {
        val r = send("/api/v2/workouts/start/new", """{"workout_type":"CUSTOM","exercises":[${
            ids.mapIndexed { i, id -> """{"exercise_id":$id,"order_index":$i,"sets":2,"target_reps":10}""" }.joinToString(",")}]}""")
        assertEquals(201, r.status, r.contentAsString.take(300))
        return body(r).path("data").path("session_id").asLong()
    }

    /** 앱이 세트를 끝낼 때 보내는 저장 */
    private fun doSets(session: Long, ids: List<Long>, done: Set<Long>) {
        val r = call(put("/api/v2/workouts/$session/update").contentType(MediaType.APPLICATION_JSON).content("""{"exercises":[${
            ids.mapIndexed { i, id ->
                val sets = (1..2).joinToString(",") { n -> """{"set_number":$n,"weight":40,"reps":10,"completed":${id in done}}""" }
                """{"exercise_id":$id,"order_index":$i,"sets":[$sets]}"""
            }.joinToString(",")}]}"""))
        assertEquals(200, r.status, r.contentAsString.take(300))
    }

    private fun resumed(): JsonNode {
        val r = call(post("/api/v2/workouts/start/continue"))
        assertEquals(200, r.status, r.contentAsString.take(300))
        return body(r).path("data").path("exercise_sets")
    }

    private fun override(from: Long, to: Long) =
        send("/api/v2/programs/enrollment/override", """{"original_exercise_id":$from,"substitute_exercise_id":$to,"reason":"PREFERENCE"}""").status

    private fun JsonNode.ids() = map { it.path("exercise_id").asLong() }

    @Test
    fun `예전 앱 — 채팅에서 바꾼 뒤 화면에 남은 종목을 직접 바꿔도 받아 주고, 코치는 화면이 바뀌었다고 하지 않는다`() {
        val user = seeded("swap-old")
        val day = planIds(user)[0].take(3)
        val (b, c) = fresh(user, 2)
        val session = start(day)
        doSets(session, day, done = setOf(day[0]))

        val out = swap(user, day[2], b, app = "2.0.3+86")
        assertTrue(out.ok && out.changed, "${out.result}")
        assertEquals(false, out.result["running_workout_changed"])
        assertTrue(out.result["running_note"].toString().contains("still shows"), "${out.result}")
        assertEquals(day, resumed().ids(), "못 받는 앱의 세션은 건드리지 않는다")

        val plan = planIds(user)
        assertTrue(b in plan[0] && day[2] !in plan[0])
        assertEquals(200, override(day[2], b), "플랜엔 이미 새 종목 — 화면만 바꾸면 된다")
        assertEquals(200, override(day[2], c), "다른 종목을 골라도 하던 운동에서만 바꾼다")
        assertEquals(plan, planIds(user), "플랜은 그대로")
    }

    @Test
    fun `하던 운동에도 플랜에도 없는 종목의 교체는 여전히 거절한다`() {
        val user = seeded("swap-none")
        val (a, b) = fresh(user, 2)
        assertEquals(400, override(a, b))
        start(planIds(user)[0].take(2))
        assertEquals(400, override(a, b))
    }

    @Test
    fun `플랜 없이 하던 운동도 화면에서 종목을 바꿀 수 있다`() {
        val user = seeded("swap-noplan", template = null)
        val (a, b) = fresh(user, 2)
        assertEquals(404, override(a, b))
        start(listOf(a))
        assertEquals(200, override(a, b))
    }

    @Test
    fun `새 앱 — 채팅에서 바꾸면 하던 운동의 같은 자리도 바뀌고, 두 번 바꿔도·되돌려도 화면이 처음 종목을 찾을 수 있다`() {
        val user = seeded("swap-new")
        val before = planIds(user)
        val day = before[0].take(3)
        val (b, c) = fresh(user, 2)
        val session = start(day)
        doSets(session, day, done = setOf(day[0]))

        val first = swap(user, day[1], b)
        assertEquals(true, first.result["running_workout_changed"], "${first.result}")
        var rows = resumed()
        assertEquals(listOf(day[0], b, day[2]), rows.ids())
        assertEquals(listOf(day[1]), rows[1].path("coach_replaced_ids").map { it.asLong() })
        assertTrue(rows[1].path("coach_added_id").asLong() > 0)
        assertTrue(rows[1].path("sets").size() > 0 && rows[1].path("sets").none { it.path("completed").asBoolean() })
        assertFalse(rows[0].has("coach_replaced_ids"))
        assertTrue(rows[0].path("sets").all { it.path("completed").asBoolean() }, "한 세트는 그대로")
        val firstRow = rows[1].path("coach_added_id").asLong()

        assertEquals(true, swap(user, b, c).result["running_workout_changed"])
        rows = resumed()
        assertEquals(listOf(day[0], c, day[2]), rows.ids())
        assertEquals(listOf(day[1], b), rows[1].path("coach_replaced_ids").map { it.asLong() }, "첫 교체를 아직 못 받은 앱도 자리를 찾는다")
        assertTrue(rows[1].path("coach_added_id").asLong() != firstRow, "앱은 번호마다 한 번만 합친다")

        val undo = tool(user, "undo_last_coach_change")
        assertTrue(undo.ok, "${undo.result}")
        assertEquals(true, undo.result["running_workout_changed"], "${undo.result}")
        assertEquals(listOf(day[0], b, day[2]), resumed().ids(), "플랜만 돌아오고 화면엔 바꾼 종목이 남지 않는다")
        assertTrue(b in planIds(user)[0] && c !in planIds(user)[0])
    }

    @Test
    fun `이미 한 세트라도 한 종목은 하던 운동에서 바꾸지 않는다`() {
        val user = seeded("swap-done")
        val day = planIds(user)[0].take(2)
        val b = fresh(user, 1).single()
        val session = start(day)
        doSets(session, day, done = setOf(day[1]))
        val out = swap(user, day[1], b)
        assertTrue(out.ok, "플랜은 바뀐다: ${out.result}")
        assertEquals(false, out.result["running_workout_changed"])
        assertEquals(day, resumed().ids())
    }

    @Test
    fun `완료를 안 누르고 새로 시작한 운동도 코치가 기록으로 본다`() {
        val user = seeded("swap-lost")
        val day = planIds(user)[0].take(2)
        doSets(start(day), day, done = setOf(day[0]))
        start(day)
        @Suppress("UNCHECKED_CAST")
        fun sessions() = tool(user, "get_recent_workouts").result["sessions"] as List<Map<String, Any?>>
        val lost = sessions().single()
        assertEquals("left unfinished (sets are saved)", lost["status"])
        assertEquals(800, lost["total_volume_kg"])
        assertEquals(1, (lost["exercises"] as List<*>).size)
        assertTrue(tool(user, "get_recent_workouts").result["note"].toString().contains("ARE saved"))

        val second = start(day); doSets(second, day, done = day.toSet())
        assertEquals(listOf("running now", "left unfinished (sets are saved)"), sessions().map { it["status"] })
        assertEquals(mapOf("sets_done" to 4), tool(user, "get_today_workout").result["workout_running_now"])
    }

    @Test
    fun `운동 중이면 예전 앱엔 하던 운동을 버리는 시작 버튼을 보내지 않는다`() {
        val user = seeded("swap-button")
        val day = planIds(user)[0].take(2)
        coachAgentService.mode = "on"
        coachAgentService.modelOverride = object : AgentModel {
            override fun generate(body: com.fasterxml.jackson.databind.node.ObjectNode, timeoutMs: Long) = AgentModelResult.Success(ObjectMapper().readTree(
                """{"candidates":[{"content":{"role":"model","parts":[{"text":"좋다, 남은 세트를 마저 끝내자.\n[[START_TODAY_WORKOUT]]"}]}}]}"""), 1)
        }
        fun actions(version: String) = body(call(post("/api/ai/chat").header("X-App-Version", version)
            .contentType(MediaType.APPLICATION_JSON).content("""{"message":"다음은 뭐 하지"}"""))).path("data").path("actions").map { it.asText() }

        assertTrue("START_TODAY_WORKOUT" in actions("2.0.3+86"), "운동 중이 아니면 그대로")
        val session = start(day)
        assertTrue("START_TODAY_WORKOUT" in actions("2.0.3+86"), "한 세트도 안 했으면 버릴 기록이 없다")
        doSets(session, day, done = setOf(day[0]))
        assertFalse("START_TODAY_WORKOUT" in actions("2.0.3+86"))
        assertTrue("START_TODAY_WORKOUT" in actions(NEW_APP), "새 앱은 그 버튼으로 하던 운동을 이어서 연다")
    }

    @Test
    fun `앱 버전 판정 — 2_0_4 부터 하던 운동을 채팅과 이어 준다`() {
        assertTrue(ToolUseCompat.continuesRunningWorkout("2.0.4+87"))
        assertFalse(ToolUseCompat.continuesRunningWorkout("2.0.3+86"))
        assertFalse(ToolUseCompat.continuesRunningWorkout(null))
    }

    private companion object {
        const val NEW_APP = "2.0.4+87"
    }
}
