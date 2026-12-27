package com.richjun.liftupai.domain.ai.agent

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.richjun.liftupai.domain.ai.service.ChatSafetyService
import com.richjun.liftupai.domain.ai.service.GeminiAIService
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.nutrition.entity.MealType
import com.richjun.liftupai.domain.nutrition.repository.MealLogRepository
import com.richjun.liftupai.domain.nutrition.service.NutritionContextService
import com.richjun.liftupai.domain.nutrition.service.NutritionService
import com.richjun.liftupai.global.time.AppTime
import com.richjun.liftupai.domain.user.entity.UserSettings
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.workout.api.ApiTestSupport
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.util.AopTestUtils
import org.springframework.test.util.ReflectionTestUtils
import java.time.ZoneId

/**
 * 11-28 "채팅이 오래 걸리고 끊긴다 · 먹었다고 해도 기록이 안 된다"(대표 실제 메시지 "내 오눌 신라면에 땡초김밥 점심으로 물기다" → 도구 0번).
 * ① log_meal 에 모델 어림값이 있고 말이 되면 분석 AI 호출 없이 바로 저장(채팅 한 번에 5~8초 절약) ② 말이 안 되면 예전처럼 서버가 어림
 * ③ 에이전트 규칙에 사투리·오타 예시와 '답하기 전에 기록'
 */
class MealEstimateToolTest : ApiTestSupport() {
    @Autowired private lateinit var toolbox: CoachToolbox
    @Autowired private lateinit var nutritionService: NutritionService
    @Autowired private lateinit var mealLogRepository: MealLogRepository
    @Autowired private lateinit var settingsRepository: UserSettingsRepository
    @Autowired private lateinit var agent: CoachAgentService
    @Autowired private lateinit var nutritionContextService: NutritionContextService

    private val mapper = jacksonObjectMapper()
    private fun ctx(user: User) = CoachToolContext(user, "ko", ZoneId.of("Asia/Seoul"), ChatSafetyService.RiskProfile(locale = "ko"))

    private fun <T> withAnalysis(json: String, block: (GeminiAIService) -> T): T {
        val target = AopTestUtils.getUltimateTargetObject<NutritionService>(nutritionService)
        val original = ReflectionTestUtils.getField(target, "geminiAIService")
        val spy = mockk<GeminiAIService>(relaxed = true)
        every { spy.analyzeMealText(any(), any()) } returns json
        ReflectionTestUtils.setField(target, "geminiAIService", spy)
        try { return block(spy) } finally { ReflectionTestUtils.setField(target, "geminiAIService", original) }
    }

    private fun user(prefix: String) = newUser(prefix).also { u -> settingsRepository.save(UserSettings(user = u).apply { language = "ko"; timeZone = "Asia/Seoul" }) }

    @Test
    fun `모델 어림값이 말이 되면 분석 AI 를 부르지 않고 그대로 저장한다`() {
        val u = user("est")
        val out = withAnalysis("""{"calories":1}""") { spy ->
            val r = toolbox.execute("log_meal", mapper.readTree(
                """{"description":"신라면 1개, 땡초김밥 1줄","meal_type":"lunch","calories_kcal":900,"protein_g":25,"carbs_g":140,"fat_g":28}"""), ctx(u))
            verify(exactly = 0) { spy.analyzeMealText(any(), any()) }
            r
        }
        assertTrue(out.ok && out.changed, out.result.toString())
        val saved = mealLogRepository.findTopByUserOrderByTimestampDesc(u)!!
        assertEquals(900, saved.calories); assertEquals(25.0, saved.protein); assertEquals(MealType.LUNCH, saved.mealType)
        assertEquals("신라면 1개, 땡초김밥 1줄", saved.foods)
        assertEquals(listOf("신라면 1개", "땡초김밥 1줄"), out.result["items"])
    }

    @Test
    fun `어림값이 빠졌거나 말이 안 되면 예전처럼 서버가 어림한다(양성 대조)`() {
        val analysis = """{"meal_name":"라면","ingredients":["라면 1개"],"portion":"1인분","calories":500,"protein":10,"carbs":70,"fat":18}"""
        for (bad in listOf(
            """{"description":"라면"}""",                                                            // 없음
            """{"description":"라면","calories_kcal":500}""",                                        // 매크로 없음
            """{"description":"라면","calories_kcal":5000,"protein_g":10,"carbs_g":70,"fat_g":18}""", // 칼로리 범위 밖
            """{"description":"라면","calories_kcal":200,"protein_g":10,"carbs_g":70,"fat_g":18}""",  // 매크로(482)와 칼로리(200)가 크게 어긋남
        )) {
            val u = user("fb")
            val out = withAnalysis(analysis) { spy ->
                val r = toolbox.execute("log_meal", mapper.readTree(bad), ctx(u))
                verify(exactly = 1) { spy.analyzeMealText(any(), any()) }
                r
            }
            assertTrue(out.ok, bad)
            assertEquals(500, mealLogRepository.findTopByUserOrderByTimestampDesc(u)!!.calories, bad)
        }
        assertNull(MealEstimate.from(mapper.readTree("""{"calories_kcal":"abc","protein_g":1,"carbs_g":1,"fat_g":1}""")))
        assertEquals(MealEstimate(650, 30.0, 80.0, 20.0), MealEstimate.from(mapper.readTree("""{"calories_kcal":"650","protein_g":30,"carbs_g":80,"fat_g":20}""")))
    }

    @Test
    fun `에이전트 규칙 — 사투리·오타 예시, 답하기 전에 기록, 질문은 기록 아님, 도구에 어림값 칸`() {
        val p = agent.agentSection("할롱이", emptyList())
        assertTrue(p.contains("log_meal BEFORE you answer") && p.contains("묵었다") && !p.contains("물기다"), p.lines().first { it.contains("log_meal") })
        assertTrue(p.contains("먹어도 돼?"))
        val decl = mapper.writeValueAsString(toolbox.declarations())
        assertTrue(decl.contains("calories_kcal") && decl.contains("protein_g"))
    }

    /** 2026-12-16 524: 이미 저장된 저녁을 몰라 같은 저녁을 두 번 더 남겼다 */
    @Test
    fun `같은 끼니가 조금 전에 기록돼 있으면 그 id 를 알려 준다 — 다른 끼니·첫 기록이면 없다`() {
        val u = user("dup")
        fun log(desc: String, type: String) = toolbox.execute("log_meal", mapper.readTree(
            """{"description":"$desc","meal_type":"$type","calories_kcal":600,"protein_g":30,"carbs_g":65,"fat_g":24}"""), ctx(u))
        val first = log("가라아게 정식", "dinner")
        assertTrue(first.ok, first.result.toString())
        assertNull(first.result["already_logged_for_this_meal"])
        assertNull(log("만주 1개", "snack").result["already_logged_for_this_meal"], "다른 끼니는 중복 후보가 아니다")
        @Suppress("UNCHECKED_CAST")
        val dup = log("가라아게 정식, 밥 반 공기", "dinner").result["already_logged_for_this_meal"] as List<Map<String, Any?>>
        assertEquals(listOf(first.result["meal_log_id"]), dup.map { it["meal_log_id"] })
        assertEquals(600, dup.single()["kcal"])

        val old = mapOf(MealType.DINNER to listOf(com.richjun.liftupai.domain.nutrition.entity.MealLog(
            id = 9, user = u, mealType = MealType.DINNER, foods = "x", calories = 600, protein = 1.0, carbs = 1.0, fat = 1.0,
            timestamp = java.time.LocalDateTime.of(2026, 12, 16, 5, 0))))
        val now = java.time.LocalDateTime.of(2026, 12, 16, 9, 0)
        assertTrue(sameMealEarlier(old, "dinner", now, false).isEmpty(), "3시간 넘은 기록은 빼고")
        val hidden = sameMealEarlier(old, "dinner", now.minusHours(3), true)
        assertTrue(hidden.isNotEmpty() && !hidden.toString().contains("kcal"), "취약 사용자에겐 칼로리 숫자를 주지 않는다: $hidden")
    }

    @Test
    fun `에이전트 규칙·도구 설명 — 채팅에 보낸 식사 사진도 채팅에서 기록한다`() {
        assertTrue(agent.agentSection("ナブラ", emptyList()).contains("A meal photo they sent in chat"))
        val decl = mapper.writeValueAsString(toolbox.declarations())
        assertTrue(decl.contains("For a meal photo they sent in this chat") && !decl.contains("do not call this for a photo"))
    }

    // ── 2026-12-27 524: 현지 04:56 "昨日は昼にすし夜はオムライスお菓子もちょっと…記録もお願い" → 지금 시각으로 저장돼 오늘 합계가 2,200kcal ──

    private fun jpUser(prefix: String) = newUser(prefix).also { u ->
        settingsRepository.save(UserSettings(user = u).apply { language = "ja"; timeZone = "Asia/Tokyo" })
    }
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private fun jpCtx(user: User) = CoachToolContext(user, "ja", tokyo, ChatSafetyService.RiskProfile(locale = "ja"))
    private fun localOf(utc: java.time.LocalDateTime) = AppTime.toUserLocalDateTime(utc, tokyo)

    @Test
    fun `524 재현 — 현지 새벽에 어제 먹은 것을 day=yesterday 로 남기면 어제(현지) 끼니 시각에 저장되고 오늘 합계는 0`() {
        val u = jpUser("y524")
        io.mockk.mockkObject(AppTime)
        try {
            every { AppTime.utcNow() } returns java.time.LocalDateTime.of(2026, 12, 26, 19, 56) // = 12-27(일) 04:56 JST
            val lunch = toolbox.execute("log_meal", mapper.readTree(
                """{"description":"すし","meal_type":"lunch","day":"yesterday","calories_kcal":700,"protein_g":30,"carbs_g":110,"fat_g":12}"""), jpCtx(u))
            val dinner = toolbox.execute("log_meal", mapper.readTree(
                """{"description":"オムライス","meal_type":"dinner","day":"yesterday","calories_kcal":800,"protein_g":25,"carbs_g":100,"fat_g":30}"""), jpCtx(u))
            assertTrue(lunch.ok && lunch.changed && dinner.ok, "${lunch.result} / ${dinner.result}")
            val saved = mealLogRepository.findAll().filter { it.user.id == u.id }.sortedBy { it.id }
            assertEquals(listOf(java.time.LocalDateTime.of(2026, 12, 26, 12, 30), java.time.LocalDateTime.of(2026, 12, 26, 19, 0)),
                saved.map { localOf(it.timestamp) }, "어제(12-26 JST) 점심·저녁 시각")
            assertEquals(listOf(MealType.LUNCH, MealType.DINNER), saved.map { it.mealType })
            assertEquals(0, nutritionContextService.buildTodayContext(u).consumedKcal, "오늘(12-27) 합계엔 안 들어간다")
            assertEquals("yesterday (Sat 2026-12-26)", dinner.result["logged_for_day"])
            assertTrue(dinner.result["note"].toString().contains("YESTERDAY") && dinner.result["note"].toString().contains("never tell them they already ate it today"))
            assertNull(dinner.result["already_logged_for_this_meal"], "어제 저녁 첫 기록이면 중복 후보 없음")
        } finally {
            io.mockk.unmockkObject(AppTime)
        }
    }

    @Test
    fun `어제 끼니를 빼먹으면 간식, 같은 어제 끼니를 또 남기면 어제 기록 id 를 알려 준다 — 오늘 기록은 중복 후보가 아니다`() {
        val u = jpUser("ydup")
        fun log(desc: String, extra: String) = toolbox.execute("log_meal", mapper.readTree(
            """{"description":"$desc",$extra"calories_kcal":300,"protein_g":10,"carbs_g":40,"fat_g":11}"""), jpCtx(u))
        val snack = log("お菓子", "\"day\":\"yesterday\",")
        assertEquals("snack", snack.result["meal_type"], "어제인데 끼니가 없으면 지금 시각으로 고르지 않는다")
        val yesterday = AppTime.currentUserDate(tokyo).minusDays(1)
        assertEquals(java.time.LocalDateTime.of(yesterday, java.time.LocalTime.of(15, 30)),
            localOf(mealLogRepository.findById(snack.result["meal_log_id"] as Long).get().timestamp))

        val today = log("サラダ", "\"meal_type\":\"dinner\",")
        assertNull(today.result["logged_for_day"], "day 가 없으면 오늘(지금 시각) 그대로")
        val first = log("オムライス", "\"meal_type\":\"dinner\",\"day\":\"yesterday\",")
        assertNull(first.result["already_logged_for_this_meal"], "오늘 저녁은 어제 저녁의 중복 후보가 아니다")
        @Suppress("UNCHECKED_CAST")
        val dup = log("オムライス 大盛り", "\"meal_type\":\"dinner\",\"day\":\"yesterday\",").result["already_logged_for_this_meal"] as List<Map<String, Any?>>
        assertEquals(listOf(first.result["meal_log_id"]), dup.map { it["meal_log_id"] })
        assertEquals(300, nutritionContextService.buildTodayContext(u).consumedKcal, "오늘 합계 = 오늘 저녁 샐러드만")

        assertEquals(0, mealDaysAgo(mapper.readTree("""{"day":"2 days ago"}""")), "모르는 값은 오늘")
        assertEquals(1, mealDaysAgo(mapper.readTree("""{"day":" Yesterday "}""")))
    }

    @Test
    fun `에이전트 규칙·도구 설명 — 어제 먹은 것은 day=yesterday, 끼니마다 한 번`() {
        val p = agent.agentSection("ナブラ", emptyList())
        assertTrue(p.contains("log_meal with day=yesterday") && p.contains("昨日") && p.contains("never count it as eaten today"),
            p.lines().first { it.contains("earlier day") })
        val decl = mapper.writeValueAsString(toolbox.declarations())
        assertTrue(decl.contains("\"day\"") && decl.contains("yesterday") && decl.contains("Always pass it for day=yesterday"))
    }
}
