package com.richjun.liftupai.global

import com.richjun.liftupai.domain.workout.api.ApiTestSupport
import com.richjun.liftupai.global.ratelimit.RateLimitInterceptor
import com.richjun.liftupai.global.ratelimit.RateLimitProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get

/**
 * AI 속도 제한은 AI 를 부르는 요청만 센다. 2026-12-14·15: 채팅 화면을 열 때마다 나가는 기록 조회(GET /api/chat/history)까지
 * 시간당 60회로 세서, 운동하며 채팅하던 유료 사용자의 채팅이 429 로 막혔다(7번 못 보내고 앱을 껐다 켬).
 */
class ChatRateLimitTest : ApiTestSupport() {

    @Autowired private lateinit var interceptor: RateLimitInterceptor
    @Autowired private lateinit var properties: RateLimitProperties

    /** AI 를 실제로 부르지 않고 채팅 요청 한 번을 센다 */
    private fun chatTurn(locale: String = "ja"): Pair<Boolean, MockHttpServletResponse> {
        val req = MockHttpServletRequest("POST", "/api/ai/chat").apply { addParameter("locale", locale) }
        val res = MockHttpServletResponse()
        return interceptor.preHandle(req, res, Any()) to res
    }

    private fun history() = call(get("/api/chat/history").param("page", "1").param("limit", "20")).status

    @Test
    fun `대화 기록을 한 시간에 백 번 불러도 막히지 않고 채팅 한도도 줄지 않는다`() {
        loginAs(newUser("chat-rl-history"))
        repeat(100) { i -> assertEquals(200, history(), "${i + 1}번째 기록 조회") }
        assertEquals(200, call(get("/api/ai/memories")).status)

        val (ok, res) = chatTurn()
        assertTrue(ok)
        assertEquals("${properties.chat.perMinute - 1}", res.getHeader("X-RateLimit-Remaining"), "기록 조회가 채팅 한도를 깎았다")
    }

    @Test
    fun `채팅은 한도를 넘으면 429 와 요청 언어 문구를 받고, 막힌 동안에도 기록은 보인다`() {
        loginAs(newUser("chat-rl-turns"))
        repeat(properties.chat.perMinute) { i -> assertTrue(chatTurn().first, "${i + 1}번째 채팅") }

        val (ok, res) = chatTurn("ja")
        assertEquals(false, ok)
        assertEquals(429, res.status)
        assertTrue(res.getHeader("Retry-After")!!.toInt() in 1..60)
        assertTrue(String(res.contentAsByteArray, Charsets.UTF_8).contains("リクエストが多すぎます"))
        assertEquals(200, history())
    }

    @Test
    fun `운동하며 계속 묻는 사람을 막지 않을 만큼 — 분 20 · 시간 120 · 하루 300`() {
        assertEquals(listOf(20, 120, 300), listOf(properties.chat.perMinute, properties.chat.perHour, properties.chat.perDay))
    }
}
