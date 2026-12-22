package com.richjun.liftupai.domain.ai.agent

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.richjun.liftupai.domain.ai.service.ChatComputedFacts
import com.richjun.liftupai.domain.ai.service.ChatSafetyService
import com.richjun.liftupai.domain.ai.service.GeminiAIService
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.chat.entity.ChatAction
import com.richjun.liftupai.domain.user.entity.PTStyle
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * 에이전트 루프의 규칙을 가짜 모델로 고정한다(실제 Gemini 없이).
 * 모델 응답 모양은 Gemini v1beta generateContent 그대로: candidates[0].content.parts[] 에 text 또는 functionCall(+thoughtSignature).
 */
class CoachAgentLoopTest {

    private val mapper = ObjectMapper()
    private val user = User(id = 7L, email = "a@example.com", nickname = "はると")
    private val gemini = mockk<GeminiAIService>(relaxed = true)
    private val memories = mockk<CoachMemoryRepository>()
    private val safety = ChatSafetyService()

    /** 미리 적어 둔 응답을 차례로 돌려주고, 받은 요청을 남긴다 */
    private inner class ScriptedModel(vararg responses: Any) : AgentModel {
        val queue = ArrayDeque(responses.toList())
        val requests = mutableListOf<ObjectNode>()
        val timeouts = mutableListOf<Long>()
        var onCall: () -> Unit = {}
        override fun generate(body: ObjectNode, timeoutMs: Long): AgentModelResult {
            requests += body.deepCopy()
            timeouts += timeoutMs
            onCall()
            return when (val next = queue.removeFirstOrNull() ?: text("…")) {
                is AgentModelResult -> next
                else -> AgentModelResult.Success(mapper.readTree(next as String), 1500)
            }
        }
    }

    private fun text(t: String) = """{"candidates":[{"content":{"role":"model","parts":[{"text":${mapper.writeValueAsString(t)}}]}}]}"""
    private fun calls(vararg c: Pair<String, String>, signature: String? = "sig-abc") =
        """{"candidates":[{"content":{"role":"model","parts":[${c.mapIndexed { i, (name, args) ->
            """{"functionCall":{"name":"$name","args":$args}${if (i == 0 && signature != null) ""","thoughtSignature":"$signature"""" else ""}}"""
        }.joinToString(",")}]}}]}"""

    private class FakeTool(override val name: String, override val mutating: Boolean = false, val body: (JsonNode) -> Map<String, Any?>) : CoachTool {
        val received = mutableListOf<JsonNode>()
        override fun declaration() = mapOf("name" to name, "description" to name, "parameters" to mapOf("type" to "OBJECT", "properties" to emptyMap<String, Any>()))
        override fun run(ctx: CoachToolContext, args: JsonNode): Map<String, Any?> { received.add(args); return body(args) }
    }

    private val recent = FakeTool("get_recent_workouts") { mapOf("ok" to true, "sessions" to listOf(mapOf("date" to "2026-10-18", "exercises" to "bench 60x8"))) }
    private val today = FakeTool("get_today_workout") { mapOf("ok" to true, "exercises" to listOf(mapOf("exercise_id" to 11, "name" to "スクワット"))) }
    private val swap = FakeTool("swap_exercise_in_plan", mutating = true) { mapOf("ok" to true, "changed" to true, "from" to "スクワット", "to" to "レッグプレス") }
    private val boom = FakeTool("get_recovery_status") { throw IllegalStateException("db down") }

    private fun service(model: AgentModel, clock: () -> Long = { 0L }) =
        CoachAgentService(gemini, model, CoachToolbox(listOf(recent, today, swap, boom)), memories, mapper).also {
            it.clock = clock
        }

    @BeforeEach
    fun setUp() {
        every { memories.findByUserIdOrderByUpdatedAtDesc(7L) } returns emptyList()
        every { gemini.prepareChat(any(), any(), any(), any(), any()) } returns GeminiAIService.PreparedChat(
            locale = "ja", ptStyle = PTStyle.SPARTAN, userProfile = null, nutritionContext = null,
            risk = ChatSafetyService.RiskProfile(locale = "ja"), facts = ChatComputedFacts.Facts(emptyList()),
            images = emptyList(), imageNote = "", timeZone = "Asia/Tokyo",
        )
        every { gemini.buildChatPrompt(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns "PROMPT"
        every { gemini.chatSafety } returns safety
        every { gemini.maskNickname(any(), any()) } answers { firstArg() }
        every { gemini.safeActions(any(), any(), any()) } answers { firstArg() }
        every { gemini.generateReply(any(), any(), any(), any(), any(), any()) } returns GeminiAIService.ChatReply("legacy answer")
        every { gemini.getFallbackResponse(any(), any(), any()) } returns "fallback answer"
    }

    private fun run(model: AgentModel, clock: () -> Long = { 0L }, message: String = "先週のベンチはどうだった？") =
        service(model, clock).reply(user, message, emptyList(), trainerContext = null)

    @Test
    fun `도구가 필요 없으면 한 번에 답하고 도구 선언·AUTO 모드를 보낸다`() {
        val model = ScriptedModel(text("こんにちは、はると！今日もやるぞ。[[START_TODAY_WORKOUT]]"))
        val r = run(model, message = "こんにちは")
        assertEquals("agent", r.path)
        assertEquals("こんにちは、はると！今日もやるぞ。", r.text)
        assertEquals(listOf(ChatAction.START_TODAY_WORKOUT), r.actions)
        assertTrue(r.tools.isEmpty())
        val req = model.requests.single()
        assertEquals("AUTO", req.at("/toolConfig/functionCallingConfig/mode").asText())
        val names = req.at("/tools/0/functionDeclarations").map { it.path("name").asText() }
        assertTrue(names.containsAll(listOf("get_recent_workouts", "swap_exercise_in_plan")), names.toString())
    }

    @Test
    fun `도구를 부르면 실행 결과를 돌려주고, 모델 턴은 서명까지 그대로 이어 붙인다`() {
        val model = ScriptedModel(calls("get_recent_workouts" to """{"days":7}"""), text("先週はベンチ60kgを8回。上出来だ。"))
        val r = run(model)
        assertEquals("先週はベンチ60kgを8回。上出来だ。", r.text)
        assertEquals(listOf(CoachAgentService.ToolUse("get_recent_workouts", ok = true, changed = false)), r.tools)
        assertEquals(7, recent.received.single().path("days").asInt())
        val second = model.requests[1].path("contents")
        assertEquals("model", second[1].path("role").asText())
        assertEquals("sig-abc", second[1].at("/parts/0/thoughtSignature").asText(), "Gemini 3 서명을 빼면 400")
        assertEquals("get_recent_workouts", second[2].at("/parts/0/functionResponse/name").asText())
        assertEquals("bench 60x8", second[2].at("/parts/0/functionResponse/response/result/sessions/0/exercises").asText())
    }

    @Test
    fun `한 번에 여러 도구를 부르면 모두 실행해 같은 순서로 돌려준다`() {
        val model = ScriptedModel(calls("get_today_workout" to "{}", "get_recent_workouts" to "{}"), text("今日はスクワットからだ。"))
        val r = run(model)
        assertEquals(listOf("get_today_workout", "get_recent_workouts"), r.tools.map { it.name })
        val parts = model.requests[1].path("contents")[2].path("parts")
        assertEquals(listOf("get_today_workout", "get_recent_workouts"), parts.map { it.at("/functionResponse/name").asText() })
    }

    @Test
    fun `모르는 도구·도구 오류는 실패 결과로 알려 주고 루프는 계속된다`() {
        val model = ScriptedModel(calls("delete_everything" to "{}", "get_recovery_status" to "{}"), text("回復データは今取れない。軽めにいこう。"))
        val r = run(model)
        assertEquals("agent", r.path)
        assertEquals(listOf(false, false), r.tools.map { it.ok })
        val parts = model.requests[1].path("contents")[2].path("parts")
        assertEquals("unknown_tool", parts[0].at("/functionResponse/response/result/error").asText())
        assertEquals("tool_failed", parts[1].at("/functionResponse/response/result/error").asText())
    }

    @Test
    fun `횟수 상한에 닿으면 마지막 호출은 도구를 끄고 답을 받는다`() {
        val model = ScriptedModel(
            calls("get_recent_workouts" to "{}"), calls("get_recent_workouts" to "{}"), calls("get_recent_workouts" to "{}"),
            calls("get_recent_workouts" to "{}"), text("まとめるとこうだ。"),
        )
        val r = run(model)
        assertEquals("まとめるとこうだ。", r.text)
        assertEquals(5, model.requests.size)
        assertEquals("NONE", model.requests.last().at("/toolConfig/functionCallingConfig/mode").asText())
        assertEquals("AUTO", model.requests[3].at("/toolConfig/functionCallingConfig/mode").asText())
    }

    @Test
    fun `시간 예산을 넘기면 다음 호출에서 도구를 끈다`() {
        var now = 0L
        val model = ScriptedModel(calls("get_recent_workouts" to "{}"), text("急いで答える。"))
        model.onCall = { now += 14_000 }
        val r = run(model, clock = { now })
        assertEquals("急いで答える。", r.text)
        assertEquals("NONE", model.requests[1].at("/toolConfig/functionCallingConfig/mode").asText())
    }

    @Test
    fun `모델 호출이 실패하면 단발 경로로 답한다(바뀐 기록은 남긴다)`() {
        // 5xx 는 한 번 다시 부르고, 그것도 실패하면 단발 경로
        val model = ScriptedModel(calls("get_recent_workouts" to "{}"), AgentModelResult.Failure(500, "boom", 1000), AgentModelResult.Failure(503, "busy", 1000))
        val r = run(model)
        assertEquals("legacy", r.path)
        assertEquals("legacy answer", r.text)
        assertEquals(listOf("get_recent_workouts"), r.tools.map { it.name })
        assertEquals(3, model.requests.size)

        // 4xx(요청 오류·할당량)는 다시 불러도 같다 — 바로 단발 경로
        val bad = ScriptedModel(calls("get_recent_workouts" to "{}"), AgentModelResult.Failure(400, "bad request", 300))
        assertEquals("legacy", run(bad).path)
        assertEquals(2, bad.requests.size)
    }

    @Test
    fun `남은 시간이 없을 때 실패하면 단발 호출 없이 대체 문구`() {
        var now = 0L
        val model = ScriptedModel(AgentModelResult.Failure(null, "timeout", 20_000))
        model.onCall = { now = 19_000 }
        val r = run(model, clock = { now })
        assertEquals("fallback", r.path)
        assertEquals("fallback answer", r.text)
        verify(exactly = 0) { gemini.generateReply(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `안전 위반(언어 불일치)이면 위반 사유를 붙여 한 번 다시 쓰게 한다`() {
        val model = ScriptedModel(text("Great job on your bench press last week, keep going!"), text("先週のベンチ、よくやった。続けろ。"))
        val r = run(model)
        assertEquals("先週のベンチ、よくやった。続けろ。", r.text)
        assertEquals(2, model.requests.size)
        assertEquals("NONE", model.requests[1].at("/toolConfig/functionCallingConfig/mode").asText())
    }

    @Test
    fun `변경 도구가 성공했으면 "바꿨어요"는 거짓 약속으로 막지 않는다 — 실패했으면 막는다`() {
        val ok = ScriptedModel(calls("swap_exercise_in_plan" to """{"from_exercise_id":11,"to_exercise_id":22}"""), text("I've swapped your plan: squats are now leg presses."))
        every { gemini.prepareChat(any(), any(), any(), any(), any()) } returns GeminiAIService.PreparedChat(
            "en", PTStyle.SPARTAN, null, null, ChatSafetyService.RiskProfile(locale = "en"), ChatComputedFacts.Facts(emptyList()), emptyList(), "", null,
        )
        val r = run(ok, message = "swap squats for leg press please")
        assertEquals("agent", r.path)
        assertTrue(r.tools.single().changed)
        assertTrue(r.text.startsWith("I've swapped your plan"))

        // 같은 주장을 도구 없이 하면 재작성 → 그래도 같으면 안전 대체 문구
        val lie = ScriptedModel(text("I've changed your plan: squats are now leg presses."), text("I've changed your plan: squats are now leg presses."))
        val r2 = run(lie, message = "swap squats for leg press please")
        assertEquals("fallback", r2.path)
        assertFalse(r2.text.contains("changed your plan"))
    }

    @Test
    fun `기억이 있으면 프롬프트의 에이전트 구역에 id 와 함께 들어간다`() {
        val section = service(ScriptedModel()).agentSection("はると", listOf(
            CoachMemory(id = 3, userId = 7, category = "schedule", content = "週末はジムに行けない"),
        ))
        assertTrue(section.contains("[memory_id 3, schedule] 週末はジムに行けない"), section)
        assertTrue(section.contains("Act only when asked"))
    }

    @Test
    fun `응급 증상·섭식장애·임신 신호면 도구 없이 단발 경로가 답한다`() {
        every { gemini.prepareChat(any(), any(), any(), any(), any()) } returns GeminiAIService.PreparedChat(
            "ja", PTStyle.SPARTAN, null, null, ChatSafetyService.RiskProfile(locale = "ja", redFlagSymptoms = true),
            ChatComputedFacts.Facts(emptyList()), emptyList(), "", null,
        )
        val model = ScriptedModel(text("should not be called"))
        val r = run(model, message = "胸が締め付けられるように痛い")
        assertEquals("legacy", r.path)
        assertEquals("legacy answer", r.text)
        assertTrue(model.requests.isEmpty())
    }

    @Test
    fun `첫 호출은 12초, 이후 호출은 10초 상한 — 첫 호출이 막히면 남은 시간으로 단발 경로`() {
        val model = ScriptedModel(calls("get_recent_workouts" to "{}"), text("Okay"), text("了解、今日もやるぞ。"))
        run(model)
        assertEquals(listOf(12_000L, 10_000L, 10_000L), model.timeouts, "안전 재생성(언어 불일치) 호출도 10초 상한")

        // 첫 호출이 12초에 멈추면 남은 9초 안에서 한 번 다시 부른다
        var now = 0L
        val stuck = ScriptedModel(AgentModelResult.Failure(null, "timeout", 12_000), text("了解、今日もやるぞ。"))
        val spent = ArrayDeque(listOf(12_000L, 2_000L))
        stuck.onCall = { now += spent.removeFirst() }
        val r = run(stuck, clock = { now })
        assertEquals("agent", r.path)
        assertEquals("了解、今日もやるぞ。", r.text)
        assertEquals(listOf(12_000L, 9_000L), stuck.timeouts, "다시 부르는 호출은 남은 예산 안")

        // 다시 부른 것도 멈추면 단발 호출을 부를 시간이 없다 — 대체 문구
        now = 0L
        val twice = ScriptedModel(AgentModelResult.Failure(null, "timeout", 12_000), AgentModelResult.Failure(null, "timeout", 9_000))
        val spent2 = ArrayDeque(listOf(12_000L, 9_000L))
        twice.onCall = { now += spent2.removeFirst() }
        assertEquals("fallback", run(twice, clock = { now }).path)
    }

    /** 2026-12-17 524: "串カツ抜きで記録する?" → "お願いします" → 읽기 도구 뒤 2회차가 10초에 멈춤 → 단발 경로가 "下のボタンから記録しろ" */
    @Test
    fun `읽기 도구 뒤 회차가 멈추면 도구를 켠 채 한 번 다시 불러 기록까지 한다`() {
        val nutrition = FakeTool("get_nutrition_today") { mapOf("ok" to true, "calories_kcal" to 1455) }
        val meal = FakeTool("log_meal", mutating = true) { mapOf("ok" to true, "changed" to true, "meal" to "豚生姜焼き定食", "calories_kcal" to 720) }
        var now = 0L
        val model = ScriptedModel(
            calls("get_nutrition_today" to "{}"),
            AgentModelResult.Failure(null, "timeout", 10_000),
            calls("log_meal" to """{"description":"豚生姜焼き定食(串カツ抜き)"}"""),
            text("串カツ抜きで夕食を記録したぞ。"),
        )
        val spent = ArrayDeque(listOf(1_900L, 10_000L, 2_400L, 2_500L)) // 운영 로그 11:51:29~41 과 같은 모양
        model.onCall = { now += spent.removeFirst() }
        val r = CoachAgentService(gemini, model, CoachToolbox(listOf(nutrition, meal)), memories, mapper).also { it.clock = { now } }
            .reply(user, "お願いします", emptyList(), trainerContext = null)
        assertEquals("agent", r.path)
        assertEquals("串カツ抜きで夕食を記録したぞ。", r.text)
        assertEquals(listOf("get_nutrition_today", "log_meal"), r.tools.map { it.name })
        assertTrue(r.tools.last().changed)
        assertEquals(1, meal.received.size, "실패한 호출은 도구를 실행하지 않았다 — 기록은 한 번")
        verify(exactly = 0) { gemini.generateReply(any(), any(), any(), any(), any(), any()) }
        // 다시 부른 회차는 도구를 켠 채(11.9초 < 부드러운 예산 13초), 그 뒤 회차는 예산을 넘겨 도구를 끈다
        assertEquals("AUTO", model.requests[2].at("/toolConfig/functionCallingConfig/mode").asText())
        assertEquals("NONE", model.requests[3].at("/toolConfig/functionCallingConfig/mode").asText())
    }

    @Test
    fun `멈춘 호출은 요청마다 한 번만 다시 부르고, 남은 시간이 6초 미만이면 다시 부르지 않는다`() {
        val once = ScriptedModel(
            calls("get_recent_workouts" to "{}"),
            AgentModelResult.Failure(null, "timeout", 1_000),
            calls("get_today_workout" to "{}"),
            AgentModelResult.Failure(null, "timeout", 1_000),
        )
        val r = run(once)
        assertEquals("legacy", r.path)
        assertEquals(4, once.requests.size)

        var now = 0L
        val late = ScriptedModel(calls("get_recent_workouts" to "{}"), AgentModelResult.Failure(null, "timeout", 10_000))
        val spent = ArrayDeque(listOf(6_000L, 10_000L)) // 16초 — 남은 5초
        late.onCall = { now += spent.removeFirst() }
        val r2 = run(late, clock = { now })
        assertEquals(2, late.requests.size)
        assertEquals("fallback", r2.path)
    }

    @Test
    fun `느려서 마지막 회차에도 도구만 부르면 — 바꾼 게 있으면 그 요약으로 답한다(빈 답·대체 문구 대신)`() {
        val actions = io.mockk.mockk<CoachActionService>()
        every { actions.summarize("swap_exercise_in_plan", any(), "ja") } returns "スクワット → レッグプレス に入れ替えました"
        var t = 0L
        val model = ScriptedModel(
            calls("swap_exercise_in_plan" to """{"from_exercise_id":11,"to_exercise_id":22}"""),
            calls("get_today_workout" to "{}"), // 도구를 끈 회차인데도 도구를 부름(운영 final_r5 #3)
        )
        model.onCall = { t += 14_000 }
        val svc = CoachAgentService(gemini, model, CoachToolbox(listOf(recent, today, swap, boom)), memories, mapper, coachActions = actions).also { it.clock = { t } }
        val r = svc.reply(user, "スクワットを別のに変えて", emptyList(), trainerContext = null)
        assertEquals("スクワット → レッグプレス に入れ替えました", r.text)
        assertEquals("agent", r.path)
        assertTrue(r.tools.any { it.name == "swap_exercise_in_plan" && it.changed })
    }

    /** 2026-12-16 524: log_meal 저장 성공 → 다음 모델 호출 10초 초과 → 단발 경로가 "기록되지 않았다"고 답했다 */
    @Test
    fun `변경이 저장된 뒤 모델이 실패하면 단발 경로 대신 바뀐 것을 말한다`() {
        val meal = FakeTool("log_meal", mutating = true) { mapOf("ok" to true, "changed" to true, "meal" to "唐揚げ定食", "calories_kcal" to 1000) }
        val actions = mockk<CoachActionService>()
        every { actions.summarize("log_meal", any(), "ja") } returns "食事を記録しました: 唐揚げ定食 · 1000kcal"
        every { gemini.generateReply(any(), any(), any(), any(), any(), any()) } returns GeminiAIService.ChatReply("チャットだけでは記録は完了しない")
        fun ask(model: AgentModel, coachActions: CoachActionService?) =
            CoachAgentService(gemini, model, CoachToolbox(listOf(meal, recent)), memories, mapper, coachActions = coachActions).also { it.clock = { 0L } }
                .reply(user, "それ記録して", emptyList(), trainerContext = null)

        val timeout = AgentModelResult.Failure(null, "timeout", 10_000)
        // 멈춘 호출은 한 번 다시 부른다 — 그것까지 실패하거나, 빈 답이면
        for (failures in listOf<List<Any>>(listOf(timeout, timeout), listOf("""{"candidates":[{"content":{"role":"model","parts":[]}}]}"""))) {
            val r = ask(ScriptedModel(calls("log_meal" to """{"description":"唐揚げ定食"}"""), *failures.toTypedArray()), actions)
            assertEquals("食事を記録しました: 唐揚げ定食 · 1000kcal", r.text)
            assertEquals("summary", r.path)
            assertTrue(r.tools.single().changed && r.actions.isEmpty())
        }
        // 대조: 바뀐 게 없으면(읽기 도구뿐) 예전처럼 단발 경로
        val read = ask(ScriptedModel(calls("get_recent_workouts" to "{}"), timeout, timeout), actions)
        assertEquals("legacy", read.path)
    }

    @Test
    fun `방금 기록했으면 식단 기록 버튼을 달지 않는다 — 기록이 없으면 그대로`() {
        val meal = FakeTool("log_meal", mutating = true) { mapOf("ok" to true, "changed" to true) }
        fun ask(model: AgentModel) = CoachAgentService(gemini, model, CoachToolbox(listOf(meal)), memories, mapper).also { it.clock = { 0L } }
            .reply(user, "それ記録して", emptyList(), trainerContext = null)
        assertEquals(emptyList<ChatAction>(), ask(ScriptedModel(calls("log_meal" to "{}"), text("夕食を記録したぞ。[[OPEN_MEAL_LOG]]"))).actions)
        assertEquals(listOf(ChatAction.OPEN_MEAL_LOG), ask(ScriptedModel(text("写真を撮れ。[[OPEN_MEAL_LOG]]"))).actions)
        // 사진을 보낸 요청도 마찬가지 — 이미 본 음식을 다시 찍으라고 하지 않는다
        every { gemini.prepareChat(any(), any(), any(), any(), any()) } returns GeminiAIService.PreparedChat(
            "ja", PTStyle.SPARTAN, null, null, ChatSafetyService.RiskProfile(locale = "ja"), ChatComputedFacts.Facts(emptyList()),
            listOf(com.richjun.liftupai.domain.ai.service.InlineData("image/jpeg", "AA==")), "", null,
        )
        assertEquals(emptyList<ChatAction>(), ask(ScriptedModel(text("唐揚げ定食だ。[[OPEN_MEAL_LOG]]"))).actions)
    }
}
