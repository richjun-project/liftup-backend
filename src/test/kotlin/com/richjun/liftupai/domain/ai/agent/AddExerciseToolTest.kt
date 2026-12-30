package com.richjun.liftupai.domain.ai.agent

import com.fasterxml.jackson.databind.JsonNode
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
import com.richjun.liftupai.domain.workout.service.InjuryFilterService
import com.richjun.liftupai.domain.workout.service.UserPlanService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import java.time.ZoneId

/**
 * 트레이너가 채팅에서 종목을 넣는다(2026-12-16). 첫 유료 사용자(524)가 운동 중 "それワークアウトメニューに追加してよ"라고 했는데
 * 도구가 없어 화면에서 직접 찾게 했다. 운동 중이면 진행 중인 세션에, 아니면 플랜 오늘 Day 에 넣고, 못 받는 앱에는 넣었다고 말하지 않는다.
 */
class AddExerciseToolTest : ApiTestSupport() {
    @Autowired private lateinit var toolbox: CoachToolbox
    @Autowired private lateinit var profileRepository: UserProfileRepository
    @Autowired private lateinit var settingsRepository: UserSettingsRepository
    @Autowired private lateinit var userPlanService: UserPlanService
    @Autowired private lateinit var exerciseRepository: ExerciseRepository
    @Autowired private lateinit var injuryFilterService: InjuryFilterService
    @Autowired private lateinit var coachActionService: CoachActionService

    @Autowired private lateinit var tools: List<CoachTool>

    private val mapper = jacksonObjectMapper()
    private fun run(user: User, json: String, app: String? = "2.0.3+86") = toolbox.execute(
        "add_exercise_to_workout", mapper.readTree(json),
        CoachToolContext(user, "ko", ZoneId.of("Asia/Seoul"), ChatSafetyService.RiskProfile(locale = "ko"), appVersion = app),
    )

    private fun seeded(prefix: String, template: String? = "beginner_fullbody", injuries: Set<String> = emptySet()): User {
        val user = newUser(prefix)
        profileRepository.save(UserProfile(user = user).apply {
            experienceLevel = ExperienceLevel.INTERMEDIATE; age = 30; gender = "male"; ptStyle = PTStyle.BURNOUT
            availableEquipment = mutableSetOf("BARBELL", "DUMBBELL", "MACHINE", "CABLE", "BODYWEIGHT"); weeklyWorkoutDays = 3; workoutDuration = 45
        })
        settingsRepository.save(UserSettings(user = user).apply { language = "ko"; timeZone = "Asia/Seoul"; this.injuries = injuries.toMutableSet() })
        template?.let { userPlanService.applyTemplate(user, it, null, "ko") }
        return user
    }

    private fun idOf(slug: String) = exerciseRepository.findAll().first { it.slug == slug }.id

    /** 플랜에 없고 이 사람이 해도 되는 종목 */
    private fun fresh(user: User, exclude: Set<Long> = emptySet()): Long {
        val inPlan = userPlanService.getActivePlan(user.id)?.let { p ->
            (1..p.totalDays).flatMap { d -> userPlanService.getDayWorkout(user.id, d, locale = "ko").exercises.map { it.exerciseId } }
        }.orEmpty().toSet()
        return exerciseRepository.findAll().first { it.id !in inPlan + exclude && userPlanService.additionRefusal(user.id, it) == null }.id
    }

    private fun start(user: User, exerciseId: Long): Long {
        loginAs(user)
        val r = call(post("/api/v2/workouts/start/new").contentType(MediaType.APPLICATION_JSON).content(
            """{"workout_type":"CUSTOM","exercises":[{"exercise_id":$exerciseId,"order_index":0,"sets":3,"target_reps":10}]}"""))
        assertEquals(201, r.status, r.contentAsString.take(300))
        return body(r).path("data").path("session_id").asLong()
    }

    private fun resumed(user: User): JsonNode {
        loginAs(user)
        val r = call(post("/api/v2/workouts/start/continue"))
        assertEquals(200, r.status, r.contentAsString.take(300))
        return body(r).path("data").path("exercise_sets")
    }

    @Test
    fun `운동 중이면 진행 중인 운동에 넣고 이어하기 응답이 트레이너가 넣은 종목만 표시한다`() {
        val user = seeded("add-run")
        val first = idOf("barbell-full-squat")
        start(user, first)
        val add = fresh(user, setOf(first))

        val out = run(user, """{"exercise_id":$add,"sets":2,"reps":15}""")
        assertTrue(out.ok && out.changed, "add: ${out.result}")
        assertEquals(false, out.result["plan_changed"], "진행 중인 운동에만 넣으면 플랜은 그대로")
        assertEquals("running workout", out.result["added_to"])
        assertEquals(2, out.result["sets"])

        val sets = resumed(user)
        assertEquals(listOf(first, add), sets.map { it.path("exercise_id").asLong() })
        assertFalse(sets[0].has("coach_added_id"), "사용자가 시작한 종목엔 표시가 없다")
        assertTrue(sets[1].path("coach_added_id").asLong() > 0)
        assertEquals(2, sets[1].path("sets").size()); assertFalse(sets[1].path("sets")[0].path("completed").asBoolean(), "계획 세트일 뿐 완료가 아니다")

        val again = run(user, """{"exercise_id":$add}""")
        assertFalse(again.ok); assertEquals("already_in_workout", again.result["error"])
        // 플랜은 안 바뀌었으니 '코치가 한 일' 되돌리기에 남지 않는다
        val undo = toolbox.execute("undo_last_coach_change", mapper.readTree("{}"),
            CoachToolContext(user, "ko", ZoneId.of("Asia/Seoul"), ChatSafetyService.RiskProfile(locale = "ko")))
        assertFalse(undo.ok, "되돌릴 기록이 없어야 한다: ${undo.result}")
    }

    @Test
    fun `앱이 아직 모르는 채로 저장해도 트레이너가 넣은 종목은 남는다`() {
        val user = seeded("add-race")
        val first = idOf("barbell-full-squat")
        val session = start(user, first)
        val add = fresh(user, setOf(first))
        assertTrue(run(user, """{"exercise_id":$add}""").changed)

        loginAs(user)
        val saved = call(put("/api/v2/workouts/$session/update").contentType(MediaType.APPLICATION_JSON).content(
            """{"exercises":[{"exercise_id":$first,"order_index":0,"sets":[{"set_number":1,"weight":40,"reps":10,"completed":true}]}]}"""))
        assertEquals(200, saved.status, saved.contentAsString.take(300))
        assertEquals(listOf(first, add), resumed(user).map { it.path("exercise_id").asLong() })
    }

    @Test
    fun `운동 중인데 앱이 못 받으면 넣었다고 하지 않고 화면에서 넣는 길을 준다`() {
        val user = seeded("add-old")
        val first = idOf("barbell-full-squat")
        start(user, first)
        for (app in listOf("2.0.2+85", "1.1.65+82", null)) {
            val out = run(user, """{"exercise_id":${fresh(user, setOf(first))},"sets":2}""", app)
            assertFalse(out.ok, "app=$app"); assertFalse(out.changed)
            assertEquals("app_update_needed", out.result["error"])
            assertTrue(out.result["detail"].toString().contains("do 2 sets"), out.result["detail"].toString())
        }
        assertEquals(1, resumed(user).size(), "세션은 그대로")
    }

    @Test
    fun `운동 중이 아니면 플랜 오늘 Day 에 넣고 되돌리면 빠진다`() {
        val user = seeded("add-plan")
        val day = userPlanService.getActivePlan(user.id)!!.currentDay
        fun ids() = userPlanService.getDayWorkout(user.id, day, locale = "ko").exercises.map { it.exerciseId }
        val before = ids()
        val add = fresh(user)

        val out = run(user, """{"exercise_id":$add,"sets":4,"reps":12}""", app = "2.0.2+85")
        assertTrue(out.ok && out.changed, "add: ${out.result}")
        assertEquals("plan", out.result["added_to"])
        assertTrue(add in ids() || out.result.containsKey("note"), "오늘 보이거나, 첫 운동 축소로 나중에 보인다고 말한다")
        assertEquals("already_in_workout", run(user, """{"exercise_id":$add}""").result["error"])

        val label = out.result["exercise"].toString()
        assertEquals("$label 추가", coachActionService.summarize("add_exercise_to_workout", out.result, "ko"))
        val undo = toolbox.execute("undo_last_coach_change", mapper.readTree("{}"),
            CoachToolContext(user, "ko", ZoneId.of("Asia/Seoul"), ChatSafetyService.RiskProfile(locale = "ko")))
        assertTrue(undo.ok && undo.changed, "undo: ${undo.result}")
        assertEquals(before, ids())
    }

    @Autowired private lateinit var planDayRepository: com.richjun.liftupai.domain.workout.repository.UserPlanDayRepository
    @Autowired private lateinit var planDayExerciseRepository: com.richjun.liftupai.domain.workout.repository.UserPlanDayExerciseRepository

    /** 저장된 플랜 그 Day 의 종목(첫 운동 축소 같은 화면 규칙 없이) */
    private fun stored(user: User, day: Int): List<Long> {
        val plan = userPlanService.getActivePlan(user.id)!!
        val d = planDayRepository.findByPlanIdAndDayNumber(plan.id, day)!!
        return planDayExerciseRepository.findByPlanDayIdWithExerciseOrderByOrderInDay(d.id).map { it.exercise.id }
    }

    private fun allStored(user: User): Set<Long> =
        (1..userPlanService.getActivePlan(user.id)!!.totalDays).flatMap { stored(user, it) }.toSet()

    /**
     * 2026-12-29 524: 다리 운동 중 "アブローラー DAY4 に入れてくれ" → 도구가 오늘·하던 운동에만 넣을 수 있어 '플랜 설정에서 직접'이라 했고,
     * "DAY4になったら追加して" 엔 지킬 장치 없이 '그때 꼭 넣겠다'고 약속했다. Day 를 말하면 지금 그 Day 에 넣는다.
     */
    @Test
    fun `Day 를 말하면 운동 중이어도 플랜의 그 Day 에 넣고 하던 운동은 그대로 되돌리면 빠진다`() {
        val user = seeded("add-day")
        val plan = userPlanService.getActivePlan(user.id)!!
        assertTrue(plan.totalDays >= 2, "Day 가 둘 이상인 템플릿이어야 한다")
        val other = (1..plan.totalDays).first { it != plan.currentDay }
        val first = idOf("barbell-full-squat")
        start(user, first)
        val add = fresh(user, setOf(first) + allStored(user))
        val before = stored(user, other)

        val out = run(user, """{"exercise_id":$add,"plan_day":$other}""")
        assertTrue(out.ok && out.changed, "add: ${out.result}")
        assertEquals("plan", out.result["added_to"])
        assertEquals(other, out.result["day"])
        assertEquals(false, out.result["is_today"])
        assertNotNull(out.result["when"], "나중에 할 일이 아니라 이미 들어갔다고 알려 준다")
        assertEquals(before + add, stored(user, other), "그 Day 끝에 들어간다")
        assertEquals(1, resumed(user).size(), "하던 운동엔 안 넣는다")
        assertEquals("already_in_workout", run(user, """{"exercise_id":$add,"plan_day":$other}""").result["error"])

        val undo = toolbox.execute("undo_last_coach_change", mapper.readTree("{}"),
            CoachToolContext(user, "ko", ZoneId.of("Asia/Seoul"), ChatSafetyService.RiskProfile(locale = "ko")))
        assertTrue(undo.ok && undo.changed, "undo: ${undo.result}")
        assertEquals(before, stored(user, other))
    }

    @Test
    fun `운동 중이 아니어도 Day 를 말하면 오늘이 아니라 그 Day 에 넣는다`() {
        val user = seeded("add-day-idle")
        val plan = userPlanService.getActivePlan(user.id)!!
        val other = (1..plan.totalDays).first { it != plan.currentDay }
        val add = fresh(user, allStored(user))
        val today = stored(user, plan.currentDay)

        val out = run(user, """{"exercise_id":$add,"plan_day":$other}""", app = "2.0.2+85")
        assertTrue(out.ok && out.changed, "add: ${out.result}")
        assertTrue(add in stored(user, other))
        assertEquals(today, stored(user, plan.currentDay), "오늘 Day 는 그대로")
    }

    @Test
    fun `플랜에 없는 Day 번호면 바꾸지 않고 몇 Day 까지 있는지 알려 준다`() {
        val user = seeded("add-day-bad")
        val total = userPlanService.getActivePlan(user.id)!!.totalDays
        val out = run(user, """{"exercise_id":${fresh(user)},"plan_day":${total + 1}}""")
        assertFalse(out.ok); assertFalse(out.changed)
        assertEquals("unknown_day", out.result["error"])
        assertTrue(out.result["detail"].toString().contains("Day 1-$total"), out.result["detail"].toString())
    }

    @Test
    fun `부상에 안 맞는 종목·없는 종목·플랜도 운동도 없으면 거절한다`() {
        val hurt = seeded("add-knee", injuries = setOf("knee"))
        val knee = injuryFilterService.restrictionChecker(setOf("knee"))
        val bad = exerciseRepository.findAll().first { knee(it) }.id
        val refused = run(hurt, """{"exercise_id":$bad}""")
        assertFalse(refused.ok); assertEquals("refused", refused.result["error"]); assertNotNull(refused.result["detail"])

        assertEquals("unknown_exercise", run(hurt, """{"exercise_id":999999999}""").result["error"])
        val noPlan = seeded("add-none", template = null)
        assertEquals("no_active_plan", run(noPlan, """{"exercise_id":${fresh(noPlan)}}""").result["error"])
    }

    @Test
    fun `앱 버전 판정 — 2_0_3 부터 진행 중인 운동에 받는다`() {
        assertTrue(ToolUseCompat.showsCoachAddedExercise("2.0.3+86"))
        assertTrue(ToolUseCompat.showsCoachAddedExercise("2.1.0+90"))
        assertFalse(ToolUseCompat.showsCoachAddedExercise("2.0.2+85"))
        assertFalse(ToolUseCompat.showsCoachAddedExercise("1.1.99+1"))
        assertFalse(ToolUseCompat.showsCoachAddedExercise(null))
    }

    /** 여기 빠지면 정말 바꾸고 "추가했어요"라고 한 답이 거짓 약속으로 잡혀 다시 생성된다 */
    @Test
    fun `앱 상태를 바꾸는 도구는 모두 바꿨다고 말해도 되는 목록에 있다`() {
        val memoryOnly = setOf("remember", "forget")
        val missing = tools.filter { it.mutating }.map { it.name } - memoryOnly - CoachAgentService.SETTINGS_CHANGING_TOOLS
        assertTrue(missing.isEmpty(), "SETTINGS_CHANGING_TOOLS 에 없는 도구: $missing")
    }
}
