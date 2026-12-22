package com.richjun.liftupai.global

import com.richjun.liftupai.domain.ai.agent.AgentModel
import com.richjun.liftupai.domain.ai.agent.AgentModelResult
import com.richjun.liftupai.domain.ai.agent.CoachAgentService
import com.richjun.liftupai.domain.ai.service.GeminiAIService
import com.richjun.liftupai.domain.chat.entity.ChatMessage
import com.richjun.liftupai.domain.chat.entity.MessageStatus
import com.richjun.liftupai.domain.chat.entity.MessageType
import com.richjun.liftupai.domain.chat.repository.ChatMessageRepository
import com.richjun.liftupai.domain.nutrition.repository.MealLogRepository
import com.richjun.liftupai.domain.nutrition.service.NutritionService
import com.richjun.liftupai.domain.workout.api.ApiTestSupport
import com.richjun.liftupai.global.ratelimit.RateLimitInterceptor
import com.richjun.liftupai.global.ratelimit.RateLimitProperties
import com.richjun.liftupai.global.time.AppTime
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.util.AopTestUtils
import org.springframework.test.util.ReflectionTestUtils
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post

/** 12-23 리뷰: 식단 분석 실패는 저장하지 않는다 · AI 비용 한도 · 코치가 먼저 보낸 말도 대화 기록이다 */
class AiCostAndFailureApiTest : ApiTestSupport() {
    @Autowired private lateinit var nutritionService: NutritionService
    @Autowired private lateinit var mealLogRepository: MealLogRepository
    @Autowired private lateinit var chatRepository: ChatMessageRepository
    @Autowired private lateinit var interceptor: RateLimitInterceptor
    @Autowired private lateinit var properties: RateLimitProperties
    @Autowired private lateinit var coachAgentService: CoachAgentService

    @AfterEach
    fun restoreAgent() { coachAgentService.mode = "off"; coachAgentService.modelOverride = null }

    private fun <T> withImageAnalysis(reply: String, block: () -> T): T {
        val target = AopTestUtils.getUltimateTargetObject<NutritionService>(nutritionService)
        val original = ReflectionTestUtils.getField(target, "geminiAIService")
        val fake = mockk<GeminiAIService>()
        every { fake.analyzeMealImage(any(), any()) } returns reply
        ReflectionTestUtils.setField(target, "geminiAIService", fake)
        try { return block() } finally { ReflectionTestUtils.setField(target, "geminiAIService", original) }
    }

    private fun analyze() = call(post("/api/nutrition/analyze-meal").header("Accept-Language", "ko")
        .contentType(MediaType.APPLICATION_JSON).content("""{"image_url":"https://example.com/a.jpg"}"""))

    @Test
    fun `식단 분석이 실패하면 오류를 주고 아무것도 저장하지 않는다`() {
        val user = newUser("meal-fail")
        loginAs(user)
        // 이미지 처리 실패 문구, 음식이 아닌 사진(전부 0)
        listOf("이미지를 처리할 수 없습니다", """{"meal_name":"?","calories":0,"protein":0,"carbs":0,"fat":0}""").forEach { reply ->
            val res = withImageAnalysis(reply) { analyze() }
            assertEquals(422, res.status)
            assertEquals("NUTRITION001", body(res).path("error").path("code").asText())
        }
        assertEquals(0, mealLogRepository.findByUserAndTimestampBetween(user, AppTime.utcNow().minusDays(1), AppTime.utcNow().plusDays(1)).size)
        assertEquals(0, chatRepository.countByUser(user))

        val ok = withImageAnalysis("""{"meal_name":"밥","calories":500,"protein":20,"carbs":70,"fat":10}""") { analyze() }
        assertEquals(200, ok.status)
        assertEquals(1, chatRepository.countByUser(user))
    }

    private fun hit(path: String): Int {
        val res = MockHttpServletResponse()
        interceptor.preHandle(MockHttpServletRequest("POST", path), res, Any())
        return res.status
    }

    @Test
    fun `식단 분석과 AI 플랜에도 한도가 있고 채팅 한도와 따로 센다`() {
        loginAs(newUser("ai-limit"))
        listOf("/api/nutrition/analyze-meal" to properties.meal.perMinute, "/api/v2/plans/generate-ai" to properties.plan.perMinute).forEach { (path, limit) ->
            repeat(limit) { assertEquals(200, hit(path), "$path ${it + 1}번째") }
            assertEquals(429, hit(path), path)
        }
        assertEquals(200, hit("/api/ai/chat"))
    }

    @Test
    fun `두 경로가 실제 요청에서 한도에 걸린다`() {
        loginAs(newUser("ai-limit-mvc"))
        repeat(properties.meal.perMinute) { hit("/api/nutrition/analyze-meal") }
        repeat(properties.plan.perMinute) { hit("/api/v2/plans/generate-ai") }
        assertEquals(429, analyze().status)
        assertEquals(429, call(post("/api/v2/plans/generate-ai").contentType(MediaType.APPLICATION_JSON).content("{}")).status)
    }

    @Test
    fun `코치가 먼저 보낸 말도 다음 대답의 대화 기록에 들어간다`() {
        val user = newUser("sys-history")
        loginAs(user)
        chatRepository.save(ChatMessage(user = user, userMessage = "", aiResponse = "오늘 저녁 하체 운동 알림을 켜 둘까?",
            messageType = MessageType.SYSTEM, status = MessageStatus.COMPLETED, timestamp = AppTime.utcNow().minusMinutes(5)))
        val prompts = mutableListOf<String>()
        coachAgentService.mode = "on"
        coachAgentService.modelOverride = object : AgentModel {
            override fun generate(body: com.fasterxml.jackson.databind.node.ObjectNode, timeoutMs: Long): AgentModelResult {
                prompts += body.toString()
                return AgentModelResult.Success(json.readTree("""{"candidates":[{"content":{"role":"model","parts":[{"text":"좋아, 켜 둘게."}]}}]}"""), 1)
            }
        }

        val res = call(post("/api/ai/chat").contentType(MediaType.APPLICATION_JSON).content("""{"message":"응"}"""))

        assertEquals(200, res.status)
        assertTrue(prompts.first().contains("오늘 저녁 하체 운동 알림을 켜 둘까?"), "코치의 질문이 프롬프트에 없다")
        assertEquals(1, chatRepository.findByUserOrderByTimestampDesc(user, PageRequest.of(0, 10)).content.count { it.messageType == MessageType.SYSTEM })
    }
}
