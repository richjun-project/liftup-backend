package com.richjun.liftupai.domain.ai.agent

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.richjun.liftupai.domain.chat.entity.ChatMessage
import com.richjun.liftupai.domain.chat.entity.MessageStatus
import com.richjun.liftupai.domain.chat.repository.ChatMessageRepository
import com.richjun.liftupai.domain.user.entity.PTStyle
import com.richjun.liftupai.domain.user.entity.UserProfile
import com.richjun.liftupai.domain.user.entity.UserSettings
import com.richjun.liftupai.domain.user.repository.UserProfileRepository
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.workout.api.ApiTestSupport
import com.richjun.liftupai.global.time.AppTime
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import java.time.ZoneId

/**
 * 2026-12-22 유료 사용자 524: 전날 저녁 "プロテイン飲みます"(기록됨) 15시간 뒤 아침 "プロテイン飲みました" 에
 * 코치가 "이미 기록됐다 … 今夜はしっかり寝て" — 채팅 API 가 대화 시각을 모델에 안 넘겼다.
 * 실제 앱 경로(/api/ai/chat → 에이전트)에서 저장된 대화의 시각과 지금 시각이 모델 요청 본문까지 가는지 본다.
 */
class ChatTimelineFlowTest : ApiTestSupport() {
    @Autowired private lateinit var profileRepository: UserProfileRepository
    @Autowired private lateinit var settingsRepository: UserSettingsRepository
    @Autowired private lateinit var chatMessageRepository: ChatMessageRepository
    @Autowired private lateinit var coachAgentService: CoachAgentService

    @AfterEach
    fun restoreAgent() { coachAgentService.mode = "off"; coachAgentService.modelOverride = null }

    @Test
    fun `전날 저녁 대화 다음 아침의 채팅 — 모델 요청에 지금 현지 시각·대화 시각·새 날 안내가 들어간다`() {
        val user = newUser("timeline")
        profileRepository.save(UserProfile(user = user).apply { ptStyle = PTStyle.SPARTAN; age = 26; gender = "male" })
        settingsRepository.save(UserSettings(user = user).apply { language = "ja"; timeZone = "Asia/Tokyo" })
        val tokyo = ZoneId.of("Asia/Tokyo")
        val evening = AppTime.utcNow().minusHours(15)
        chatMessageRepository.save(ChatMessage(user = user, userMessage = "プロテイン飲みますタンパク質20",
            aiResponse = "プロテイン（タンパク質20g）を記録したぞ！", timestamp = evening, status = MessageStatus.COMPLETED))
        loginAs(user)

        val prompts = mutableListOf<String>()
        coachAgentService.mode = "on"
        coachAgentService.modelOverride = object : AgentModel {
            override fun generate(body: ObjectNode, timeoutMs: Long): AgentModelResult {
                prompts += body.path("contents").path(0).path("parts").path(0).path("text").asText()
                return AgentModelResult.Success(ObjectMapper().readTree(
                    """{"candidates":[{"content":{"role":"model","parts":[{"text":"朝のプロテインだな。"}]}}]}"""), 1)
            }
        }
        val r = call(post("/api/ai/chat").contentType(MediaType.APPLICATION_JSON).content("""{"message":"プロテイン飲みました"}"""))
        assertEquals(200, r.status, r.contentAsString.take(300))

        val p = prompts.first()
        val localEvening = AppTime.toUserLocalDateTime(evening, tokyo)
        val nowLocal = AppTime.toUserLocalDateTime(AppTime.utcNow(), tokyo)
        assertTrue(p.contains("## Now") && p.contains("User's local time now: ") && p.contains(nowLocal.toLocalDate().toString()), p.take(400))
        val stamp = "%02d:%02d".format(localEvening.hour, localEvening.minute)
        assertTrue(Regex("User \\[(today|\\w{3} \\d{2}-\\d{2}) $stamp]: プロテイン飲みますタンパク質20").containsMatchIn(p), "대화 줄에 현지 시각")
        assertTrue(p.contains("Time gap: the last message above was 15 h ago"), "15시간 간격 안내")
    }
}
