package com.richjun.liftupai.domain.nutrition.service

import com.richjun.liftupai.domain.ai.dto.*
import com.richjun.liftupai.domain.ai.service.GeminiAIService
import com.richjun.liftupai.domain.ai.util.AILocalization
import com.richjun.liftupai.domain.auth.repository.UserRepository
import com.richjun.liftupai.domain.nutrition.entity.MealLog
import com.richjun.liftupai.domain.nutrition.entity.MealType
import com.richjun.liftupai.domain.nutrition.repository.MealLogRepository
import com.richjun.liftupai.domain.chat.entity.ChatMessage
import com.richjun.liftupai.domain.chat.entity.MessageType
import com.richjun.liftupai.domain.chat.entity.MessageStatus
import com.richjun.liftupai.domain.chat.repository.ChatMessageRepository
import com.richjun.liftupai.global.exception.MealAnalysisFailedException
import com.richjun.liftupai.global.exception.ResourceNotFoundException
import com.richjun.liftupai.global.time.AppTime
import com.richjun.liftupai.domain.upload.service.FileUploadService
import com.richjun.liftupai.domain.upload.dto.ImageUploadResponse
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.multipart.MultipartFile
import java.time.LocalDate
import java.time.LocalDateTime

@Service
class NutritionService(
    private val userRepository: UserRepository,
    private val mealLogRepository: MealLogRepository,
    private val chatMessageRepository: ChatMessageRepository,
    private val geminiAIService: GeminiAIService,
    private val fileUploadService: FileUploadService,
    private val userProfileRepository: com.richjun.liftupai.domain.user.repository.UserProfileRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val nutritionContextService: NutritionContextService,
    private val transactionTemplate: TransactionTemplate
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Transactional(readOnly = true)
    fun getNutritionHistory(userId: Long, date: String, period: String): NutritionHistoryResponse {
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }

        val startDate = LocalDate.parse(date)
        val endDate = when (period) {
            "day" -> startDate.plusDays(1)
            "week" -> startDate.plusWeeks(1)
            "month" -> startDate.plusMonths(1)
            else -> startDate.plusWeeks(1)
        }

        val meals = mealLogRepository.findByUserAndTimestampBetween(
            user,
            startDate.atStartOfDay(),
            endDate.atStartOfDay()
        )

        val mealEntries = meals.map { meal ->
            MealEntry(
                mealId = meal.id,
                mealType = meal.mealType.name,
                foods = parseFoodItems(meal.foods),
                calories = meal.calories,
                macros = Macros(
                    protein = meal.protein,
                    carbs = meal.carbs,
                    fat = meal.fat
                ),
                timestamp = AppTime.formatUtcRequired(meal.timestamp)
            )
        }

        val totalCalories = meals.sumOf { it.calories }
        val avgMacros = if (meals.isNotEmpty()) {
            Macros(
                protein = meals.map { it.protein }.average(),
                carbs = meals.map { it.carbs }.average(),
                fat = meals.map { it.fat }.average()
            )
        } else {
            Macros(0.0, 0.0, 0.0)
        }

        return NutritionHistoryResponse(
            meals = mealEntries,
            totalCalories = totalCalories,
            avgMacros = avgMacros
        )
    }

    @Transactional
    fun logNutrition(userId: Long, request: NutritionLogRequest): NutritionLogResponse {
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }

        val mealLog = MealLog(
            user = user,
            mealType = MealType.valueOf(request.mealType.uppercase()),
            foods = request.foods.joinToString(", ") { "${it.name} ${it.quantity}${it.unit}" },
            calories = request.calories,
            protein = request.macros.protein,
            carbs = request.macros.carbs,
            fat = request.macros.fat,
            timestamp = LocalDateTime.parse(request.timestamp)
        )

        val savedMeal = mealLogRepository.save(mealLog)

        return NutritionLogResponse(
            success = true,
            mealId = savedMeal.id
        )
    }

    fun analyzeMeal(userId: Long, request: MealAnalysisRequest): MealAnalysisResponse {
        // (a) 짧은 트랜잭션: 사용자 조회 + locale 확인
        val user = transactionTemplate.execute {
            userRepository.findById(userId)
                .orElseThrow { ResourceNotFoundException("User not found") }
        }!!
        val locale = resolveLocale(userId)

        // (b) 트랜잭션 밖: Gemini AI를 사용한 이미지 기반 식단 분석 (블로킹 외부 호출 — DB 커넥션 점유 없음)
        val aiResponse = geminiAIService.analyzeMealImage(request.imageUrl, user)

        // 이미지를 못 읽었거나 AI 가 실패하면 0kcal 를 기록하지 않고 오류로 — 앱은 '분석 실패'를 보이고 횟수도 안 깎는다
        val analyzed = parseMealAnalysisResponse(aiResponse, locale, userId) ?: throw MealAnalysisFailedException()

        // (c) 짧은 트랜잭션: 결과 저장
        return transactionTemplate.execute {
            val parsedResponse = analyzed

            // 분석 결과를 DB에 저장
            val mealType = determineMealType(userId)
            val mealLog = MealLog(
                user = user,
                mealType = mealType,
                foods = parsedResponse.mealInfo.ingredients.joinToString(", "),
                calories = parsedResponse.calories,
                protein = parsedResponse.macros.protein,
                carbs = parsedResponse.macros.carbs,
                fat = parsedResponse.macros.fat,
                imageUrl = request.imageUrl,
                timestamp = AppTime.utcNow()
            )
            val savedMeal = mealLogRepository.save(mealLog)

            // 응답에 자동 저장된 mealLogId + mealType 포함 (프론트가 통계 즉시 반영하기 위해)
            val response = parsedResponse.copy(
                mealLogId = savedMeal.id,
                mealTypeEnum = mealType.name
            )

            // 채팅 메시지로도 저장
            val userMessage = AILocalization.message("nutrition.chat.request.analysis", locale)

            val aiResponseText = formatMealAnalysisForChat(response, locale)

            val chatMessage = ChatMessage(
                user = user,
                userMessage = userMessage,
                aiResponse = aiResponseText,
                messageType = MessageType.IMAGE,
                attachmentUrl = request.imageUrl,
                status = MessageStatus.COMPLETED
            )
            chatMessageRepository.save(chatMessage)

            response
        }!!
    }

    /** AI PT 도구 log_meal 의 결과 */
    data class LoggedMeal(
        val mealLogId: Long, val mealType: String, val name: String, val items: List<String>, val portion: String,
        val calories: Int, val protein: Double, val carbs: Double, val fat: Double,
    )

    /**
     * 채팅에서 글로 말한 식사를 추정해 기록한다(AI PT 도구 log_meal, 2026-11-21 대표 "채팅으로 바로 식단 입력").
     * 추정을 못 하면(빈 값·파싱 실패) 아무것도 저장하지 않고 null.
     */
    @Transactional
    fun logMealFromText(userId: Long, description: String, mealType: String?, daysAgo: Int = 0): LoggedMeal? {
        val user = userRepository.findById(userId).orElseThrow { ResourceNotFoundException("User not found") }
        val locale = resolveLocale(userId)
        val parsed = parseMealAnalysisResponse(geminiAIService.analyzeMealText(description, user), locale, userId) ?: return null
        val m = parsed.macros
        if (m.protein + m.carbs + m.fat <= 0.0) return null
        val type = resolveLoggedMealType(userId, mealType, daysAgo)
        val items = parsed.mealInfo.ingredients.map { it.trim() }.filter { it.isNotEmpty() }
        val saved = mealLogRepository.save(MealLog(
            user = user,
            mealType = type,
            foods = (items.ifEmpty { listOf(parsed.mealInfo.name) }).joinToString(", "),
            calories = parsed.calories,
            protein = m.protein,
            carbs = m.carbs,
            fat = m.fat,
            timestamp = mealTimestampUtc(userId, type, daysAgo),
        ))
        return LoggedMeal(saved.id, type.name, parsed.mealInfo.name, items, parsed.mealInfo.portion, parsed.calories, m.protein, m.carbs, m.fat)
    }

    /** AI PT 가 이미 어림한 값으로 바로 저장(분석 AI 호출 없음, 11-28). 음식 이름은 사용자가 말한 그대로. */
    @Transactional
    fun logMealWithEstimate(
        userId: Long, description: String, mealType: String?, calories: Int, protein: Double, carbs: Double, fat: Double, daysAgo: Int = 0,
    ): LoggedMeal? {
        val user = userRepository.findById(userId).orElseThrow { ResourceNotFoundException("User not found") }
        val type = resolveLoggedMealType(userId, mealType, daysAgo)
        val items = description.split(',', '、', '，', '+').map { it.trim() }.filter { it.isNotEmpty() }
        val saved = mealLogRepository.save(MealLog(
            user = user, mealType = type, foods = description.trim(),
            calories = calories, protein = protein, carbs = carbs, fat = fat, timestamp = mealTimestampUtc(userId, type, daysAgo),
        ))
        return LoggedMeal(saved.id, type.name, description.trim(), items, "", calories, protein, carbs, fat)
    }

    /**
     * 채팅으로 남기는 식사의 날짜. 오늘이면 지금, 어제 이전이면 그날(사용자 현지 날짜)의 끼니 대표 시각.
     * 2026-12-27 524: 현지 04:56 에 "昨日は昼にすし夜はオムライス…記録もお願い" → 지금 시각으로 저장돼 어제 하루치가
     * 오늘 합계(2,200kcal)로 잡혔다 — 오늘 체크인·코치 답이 '벌써 다 먹었다'로 읽는다.
     */
    private fun mealTimestampUtc(userId: Long, type: MealType, daysAgo: Int): LocalDateTime {
        if (daysAgo <= 0) return AppTime.utcNow()
        val zone = AppTime.resolveZoneId(userSettingsRepository.findByUser_Id(userId).orElse(null)?.timeZone)
        val day = AppTime.currentUserDate(zone).minusDays(daysAgo.toLong())
        return AppTime.toUtc(day.atTime(pastMealLocalTime(type)), zone)
    }

    /** 끼니를 안 줬을 때 오늘은 지금 시각으로 고르고, 지난 날엔 지금 시각이 뜻이 없으니 간식으로 둔다. */
    private fun resolveLoggedMealType(userId: Long, mealType: String?, daysAgo: Int): MealType =
        mealType?.trim()?.uppercase()?.let { t -> MealType.values().firstOrNull { it.name == t } }
            ?: if (daysAgo > 0) MealType.SNACK else determineMealType(userId)

    /** 사용자 현지 날짜로 [daysAgo] 일 전 하루의 식사 기록(AI PT 도구가 어제 식사를 남길 때 같은 끼니 중복을 알려 주려고). */
    @Transactional(readOnly = true)
    fun mealsOnDay(userId: Long, daysAgo: Int): List<MealLog> {
        val user = userRepository.findById(userId).orElse(null) ?: return emptyList()
        val zone = AppTime.resolveZoneId(userSettingsRepository.findByUser_Id(userId).orElse(null)?.timeZone)
        val (start, end) = AppTime.utcRangeForLocalDate(AppTime.currentUserDate(zone).minusDays(daysAgo.toLong()), zone)
        return mealLogRepository.findByUserAndTimestampBetween(user, start, end)
    }

    /** 가장 최근 식사 기록 id(AI PT 도구 delete_meal_log 가 id 없이 불렸을 때) */
    @Transactional(readOnly = true)
    fun latestMealLogId(userId: Long): Long? =
        userRepository.findById(userId).orElse(null)?.let { mealLogRepository.findTopByUserOrderByTimestampDesc(it)?.id }

    /**
     * 그 사용자의 식사 기록이면 id, 아니면 null(던지지 않음). AI PT 도구가 없는 id 로 [deleteMealLog] 를 불러
     * 예외가 채팅 트랜잭션을 rollback-only 로 만들면 채팅 전체가 500 이고 같은 요청의 다른 삭제·기록도 사라진다(2026-11-23).
     */
    @Transactional(readOnly = true)
    fun ownedMealLogId(userId: Long, mealLogId: Long): Long? =
        mealLogRepository.findById(mealLogId).orElse(null)?.takeIf { it.user.id == userId }?.id

    @Transactional(readOnly = true)
    fun getTodaySummary(userId: Long): TodayNutritionSummaryResponse {
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }

        val ctx = nutritionContextService.buildTodayContext(user)

        val mealsByTypeMap: Map<String, List<MealEntry>> = ctx.mealsByType.mapKeys { (k, _) -> k.name }
            .mapValues { (_, meals) ->
                meals.map { meal ->
                    MealEntry(
                        mealId = meal.id,
                        mealType = meal.mealType.name,
                        foods = parseFoodItems(meal.foods),
                        calories = meal.calories,
                        macros = Macros(
                            protein = meal.protein,
                            carbs = meal.carbs,
                            fat = meal.fat
                        ),
                        timestamp = AppTime.formatUtcRequired(meal.timestamp)
                    )
                }
            }

        return TodayNutritionSummaryResponse(
            date = ctx.date.toString(),
            targetKcal = ctx.targetKcal,
            consumedKcal = ctx.consumedKcal,
            remainingKcal = ctx.remainingKcal,
            progressPercent = ctx.progressPercent,
            workoutBurnedKcal = ctx.workoutBurnedKcal,
            hoursSinceLastWorkout = ctx.hoursSinceLastWorkout,
            targetMacros = Macros(
                protein = ctx.targetMacros.protein.toDouble(),
                carbs = ctx.targetMacros.carbs.toDouble(),
                fat = ctx.targetMacros.fat.toDouble()
            ),
            consumedMacros = Macros(
                protein = ctx.consumedMacros.protein.toDouble(),
                carbs = ctx.consumedMacros.carbs.toDouble(),
                fat = ctx.consumedMacros.fat.toDouble()
            ),
            mealsByType = mealsByTypeMap
        )
    }

    @Transactional
    fun updateMealLog(userId: Long, mealLogId: Long, request: UpdateMealLogRequest): NutritionLogResponse {
        val meal = mealLogRepository.findById(mealLogId)
            .orElseThrow { ResourceNotFoundException("Meal log not found") }

        // 권한 체크 — 본인 기록만 수정
        if (meal.user.id != userId) {
            throw ResourceNotFoundException("Meal log not found")
        }

        val newType = request.mealType?.let {
            try { MealType.valueOf(it.uppercase()) } catch (e: Exception) { meal.mealType }
        } ?: meal.mealType

        val newFoods = request.foods?.joinToString(", ") { "${it.name} ${it.quantity}${it.unit}" } ?: meal.foods
        val newCalories = request.calories ?: meal.calories
        val newMacros = request.macros ?: Macros(meal.protein, meal.carbs, meal.fat)

        // MealLog는 data class with val fields → copy 사용
        val updated = meal.copy(
            mealType = newType,
            foods = newFoods,
            calories = newCalories,
            protein = newMacros.protein,
            carbs = newMacros.carbs,
            fat = newMacros.fat
        )
        mealLogRepository.save(updated)

        return NutritionLogResponse(success = true, mealId = mealLogId)
    }

    @Transactional
    fun deleteMealLog(userId: Long, mealLogId: Long): NutritionLogResponse {
        val meal = mealLogRepository.findById(mealLogId)
            .orElseThrow { ResourceNotFoundException("Meal log not found") }

        if (meal.user.id != userId) {
            throw ResourceNotFoundException("Meal log not found")
        }

        mealLogRepository.delete(meal)
        return NutritionLogResponse(success = true, mealId = mealLogId)
    }

    private fun formatMealAnalysisForChat(response: MealAnalysisResponse, locale: String): String {
        val sb = StringBuilder()

        sb.appendLine("📊 ${AILocalization.message("nutrition.chat.analysis.title", locale, response.mealInfo.name)}")
        sb.appendLine()
        sb.appendLine("📏 ${AILocalization.message("nutrition.chat.analysis.portion", locale, response.mealInfo.portion)}")
        sb.appendLine("🔥 ${AILocalization.message("nutrition.chat.analysis.calories", locale, response.calories)}")
        sb.appendLine()
        sb.appendLine("📊 ${AILocalization.message("nutrition.chat.analysis.macros", locale)}")
        sb.appendLine("• ${AILocalization.message("nutrition.chat.analysis.protein", locale, response.macros.protein)}")
        sb.appendLine("• ${AILocalization.message("nutrition.chat.analysis.carbs", locale, response.macros.carbs)}")
        sb.appendLine("• ${AILocalization.message("nutrition.chat.analysis.fat", locale, response.macros.fat)}")

        if (response.mealInfo.ingredients.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("🥘 ${AILocalization.message("nutrition.chat.analysis.ingredients", locale)}")
            response.mealInfo.ingredients.forEach { ingredient ->
                sb.appendLine("• $ingredient")
            }
        }

        if (response.suggestions.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("💡 ${AILocalization.message("nutrition.chat.analysis.advice", locale)}")
            response.suggestions.forEach { suggestion ->
                sb.appendLine("• $suggestion")
            }
        }

        return sb.toString().trim()
    }

    @Transactional
    fun uploadMealImage(userId: Long, file: MultipartFile): ImageUploadResponse {
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }

        return fileUploadService.uploadImage(
            file = file,
            type = "meal",
            metadata = null,
            userId = userId
        )
    }

    // Helper methods
    private fun parseFoodItems(foods: String): List<FoodItem> {
        // 실제로는 저장된 문자열을 파싱하여 FoodItem 리스트로 변환
        return foods.split(", ").map { food ->
            FoodItem(
                name = food.substringBefore(" "),
                quantity = 100.0,
                unit = "g",
                calories = 200,
                protein = 20.0,
                carbs = 15.0,
                fat = 10.0
            )
        }
    }

    private fun buildMealAnalysisPrompt(imageUrl: String): String {
        return """
            이미지 URL: $imageUrl

            이 음식을 분석해주세요:
            1. 음식 이름과 재료
            2. 예상 칼로리
            3. 영양소 (단백질, 탄수화물, 지방)
            4. 건강 관련 제안사항
        """.trimIndent()
    }

    private fun parseMealAnalysisResponse(aiResponse: String, locale: String, userId: Long): MealAnalysisResponse? {
        return try {
            // JSON 응답 파싱
            val cleanedResponse = aiResponse
                .replace("```json", "")
                .replace("```", "")
                .trim()

            // 디버그 로그 추가
            logger.debug("AI Response for meal analysis: $cleanedResponse")

            val objectMapper = com.fasterxml.jackson.module.kotlin.jacksonObjectMapper()
            val jsonResponse = objectMapper.readValue(cleanedResponse, Map::class.java) as Map<String, Any>

            val mealName = jsonResponse["meal_name"] as? String ?: AILocalization.message("nutrition.default.meal_name", locale)
            val ingredients = (jsonResponse["ingredients"] as? List<String>) ?: emptyList()
            val portion = jsonResponse["portion"] as? String ?: AILocalization.message("nutrition.default.portion", locale)
            val calories = parseNumber(jsonResponse["calories"])?.toInt() ?: return null

            // 매크로 영양소 파싱 개선
            val protein = parseNutrientValue(jsonResponse["protein"]) ?: 0.0
            val carbs = parseNutrientValue(jsonResponse["carbs"]) ?: 0.0
            val fat = parseNutrientValue(jsonResponse["fat"]) ?: 0.0

            val suggestions = (jsonResponse["suggestions"] as? List<String>) ?: emptyList()

            logger.info("Parsed macros - Protein: $protein, Carbs: $carbs, Fat: $fat")

            // 음식이 아니거나 못 알아본 사진은 전부 0 으로 온다
            if (calories <= 0 && protein + carbs + fat <= 0.0) return null

            MealAnalysisResponse(
                mealInfo = MealInfo(
                    name = mealName,
                    ingredients = ingredients,
                    portion = portion,
                    type = determineMealTypeString(locale, userId)
                ),
                calories = calories,
                macros = Macros(protein, carbs, fat),
                suggestions = suggestions
            )
        } catch (e: Exception) {
            logger.warn("Meal analysis failed: {}", e.message)
            logger.debug("Raw AI response: {}", aiResponse)
            null
        }
    }

    private fun parseNutrientValue(value: Any?): Double? {
        return when (value) {
            is Number -> value.toDouble()
            is String -> {
                // "20g", "20.5", "20" 등 다양한 형식 처리
                val cleanedValue = value.replace(Regex("[^0-9.]"), "")
                cleanedValue.toDoubleOrNull()
            }
            else -> null
        }
    }

    private fun parseNumber(value: Any?): Number? {
        return when (value) {
            is Number -> value
            is String -> {
                val cleanedValue = value.replace(Regex("[^0-9.]"), "")
                cleanedValue.toDoubleOrNull()
            }
            else -> null
        }
    }

    private fun determineMealTypeString(locale: String, userId: Long): String {
        val zoneId = AppTime.resolveZoneId(userSettingsRepository.findByUser_Id(userId).orElse(null)?.timeZone)
        val localHour = AppTime.toUserLocalDateTime(AppTime.utcNow(), zoneId).hour
        return when (localHour) {
            in 5..10 -> AILocalization.message("nutrition.meal_type.breakfast", locale)
            in 11..14 -> AILocalization.message("nutrition.meal_type.lunch", locale)
            in 17..21 -> AILocalization.message("nutrition.meal_type.dinner", locale)
            else -> AILocalization.message("nutrition.meal_type.snack", locale)
        }
    }

    fun getDailyMealPlan(userId: Long): DailyMealPlanResponse {
        // (a) 짧은 트랜잭션: 사용자 조회 + 프로필 조회
        val user = transactionTemplate.execute {
            val user = userRepository.findById(userId)
                .orElseThrow { ResourceNotFoundException("User not found") }
            // 사용자 프로필 가져오기 (호출부에서 직접 사용하진 않지만 프로필 존재 여부를 사전 확인)
            userProfileRepository.findByUser(user).orElse(null)
            user
        }!!
        val locale = resolveLocale(userId)

        // (b) 트랜잭션 밖: AI를 통한 식단 추천 생성 (블로킹 외부 호출 — DB 커넥션 점유 없음)
        val aiResponse = geminiAIService.generateDailyMealPlan(user)

        // (c) 짧은 트랜잭션: AI 응답 파싱 + 채팅 메시지 저장
        return transactionTemplate.execute {
            val response = parseDailyMealPlanResponse(aiResponse, locale)

            // 채팅 메시지로 저장
            val userMessage = AILocalization.message("nutrition.chat.request.daily_plan", locale)
            val aiResponseText = formatDailyMealPlanForChat(response, locale)

            val chatMessage = ChatMessage(
                user = user,
                userMessage = userMessage,
                aiResponse = aiResponseText,
                messageType = MessageType.TEXT,
                status = MessageStatus.COMPLETED
            )
            chatMessageRepository.save(chatMessage)

            response
        }!!
    }

    private fun parseDailyMealPlanResponse(aiResponse: String, locale: String): DailyMealPlanResponse {
        return try {
            val cleanedResponse = aiResponse
                .replace("```json", "")
                .replace("```", "")
                .trim()

            val objectMapper = com.fasterxml.jackson.module.kotlin.jacksonObjectMapper()
            val jsonResponse = objectMapper.readValue(cleanedResponse, Map::class.java) as Map<String, Any>

            // AI 메시지 추출
            val aiMessage = jsonResponse["greeting"] as? String ?: jsonResponse["message"] as? String

            val breakfast = parseIndividualMeal(jsonResponse["breakfast"] as Map<String, Any>, locale)
            val lunch = parseIndividualMeal(jsonResponse["lunch"] as Map<String, Any>, locale)
            val dinner = parseIndividualMeal(jsonResponse["dinner"] as Map<String, Any>, locale)

            val totalCalories = (jsonResponse["total_calories"] as? Number)?.toInt()
                ?: (breakfast.calories + lunch.calories + dinner.calories)

            val totalMacrosMap = jsonResponse["total_macros"] as? Map<String, Any>
            val totalMacros = if (totalMacrosMap != null) {
                Macros(
                    protein = (totalMacrosMap["protein"] as? Number)?.toDouble() ?: 0.0,
                    carbs = (totalMacrosMap["carbs"] as? Number)?.toDouble() ?: 0.0,
                    fat = (totalMacrosMap["fat"] as? Number)?.toDouble() ?: 0.0
                )
            } else {
                Macros(
                    protein = breakfast.macros.protein + lunch.macros.protein + dinner.macros.protein,
                    carbs = breakfast.macros.carbs + lunch.macros.carbs + dinner.macros.carbs,
                    fat = breakfast.macros.fat + lunch.macros.fat + dinner.macros.fat
                )
            }

            val tips = (jsonResponse["tips"] as? List<String>) ?: emptyList()

            DailyMealPlanResponse(
                date = LocalDate.now().toString(),
                aiMessage = aiMessage,
                breakfast = breakfast,
                lunch = lunch,
                dinner = dinner,
                totalCalories = totalCalories,
                totalMacros = totalMacros,
                tips = tips
            )
        } catch (e: Exception) {
            println("Error parsing daily meal plan: ${e.message}")
            DailyMealPlanResponse(
                date = LocalDate.now().toString(),
                aiMessage = null,
                breakfast = MealRecommendation(
                    AILocalization.message("nutrition.chat.daily.default_breakfast", locale),
                    AILocalization.message("nutrition.chat.daily.default_breakfast_desc", locale),
                    350,
                    Macros(15.0, 45.0, 10.0)
                ),
                lunch = MealRecommendation(
                    AILocalization.message("nutrition.chat.daily.default_lunch", locale),
                    AILocalization.message("nutrition.chat.daily.default_lunch_desc", locale),
                    450,
                    Macros(40.0, 30.0, 15.0)
                ),
                dinner = MealRecommendation(
                    AILocalization.message("nutrition.chat.daily.default_dinner", locale),
                    AILocalization.message("nutrition.chat.daily.default_dinner_desc", locale),
                    400,
                    Macros(35.0, 25.0, 20.0)
                ),
                totalCalories = 1200,
                totalMacros = Macros(90.0, 100.0, 45.0),
                tips = listOf(AILocalization.message("nutrition.chat.daily.default_tip", locale))
            )
        }
    }

    private fun parseIndividualMeal(mealMap: Map<String, Any>, locale: String): MealRecommendation {
        val macrosMap = mealMap["macros"] as? Map<String, Any>
        val macros = if (macrosMap != null) {
            Macros(
                protein = (macrosMap["protein"] as? Number)?.toDouble() ?: 0.0,
                carbs = (macrosMap["carbs"] as? Number)?.toDouble() ?: 0.0,
                fat = (macrosMap["fat"] as? Number)?.toDouble() ?: 0.0
            )
        } else {
            Macros(0.0, 0.0, 0.0)
        }

        return MealRecommendation(
            mealName = mealMap["meal_name"] as? String ?: AILocalization.message("nutrition.default.meal_name", locale),
            description = mealMap["description"] as? String ?: "",
            calories = (mealMap["calories"] as? Number)?.toInt() ?: 0,
            macros = macros
        )
    }

    private fun formatDailyMealPlanForChat(
        response: DailyMealPlanResponse,
        locale: String
    ): String {
        val sb = StringBuilder()

        response.aiMessage?.takeIf { it.isNotBlank() }?.let { greeting ->
            sb.appendLine(greeting)
            sb.appendLine()
        }

        sb.appendLine("📅 ${AILocalization.message("nutrition.chat.daily.title", locale)}")
        sb.appendLine()

        sb.appendLine("🌅 ${AILocalization.message("nutrition.chat.daily.breakfast", locale, response.breakfast.calories)}")
        sb.appendLine("• ${response.breakfast.mealName}")
        sb.appendLine("• ${response.breakfast.description}")
        sb.appendLine(
            "• ${AILocalization.message(
                "nutrition.chat.daily.macros",
                locale,
                response.breakfast.macros.protein,
                response.breakfast.macros.carbs,
                response.breakfast.macros.fat
            )}"
        )
        sb.appendLine()

        sb.appendLine("☀️ ${AILocalization.message("nutrition.chat.daily.lunch", locale, response.lunch.calories)}")
        sb.appendLine("• ${response.lunch.mealName}")
        sb.appendLine("• ${response.lunch.description}")
        sb.appendLine(
            "• ${AILocalization.message(
                "nutrition.chat.daily.macros",
                locale,
                response.lunch.macros.protein,
                response.lunch.macros.carbs,
                response.lunch.macros.fat
            )}"
        )
        sb.appendLine()

        sb.appendLine("🌙 ${AILocalization.message("nutrition.chat.daily.dinner", locale, response.dinner.calories)}")
        sb.appendLine("• ${response.dinner.mealName}")
        sb.appendLine("• ${response.dinner.description}")
        sb.appendLine(
            "• ${AILocalization.message(
                "nutrition.chat.daily.macros",
                locale,
                response.dinner.macros.protein,
                response.dinner.macros.carbs,
                response.dinner.macros.fat
            )}"
        )
        sb.appendLine()

        sb.appendLine("💪 ${AILocalization.message("nutrition.chat.daily.total_calories", locale, response.totalCalories)}")
        sb.appendLine(
            "📊 ${AILocalization.message(
                "nutrition.chat.daily.total_macros",
                locale,
                response.totalMacros.protein,
                response.totalMacros.carbs,
                response.totalMacros.fat
            )}"
        )

        if (response.tips.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("💡 ${AILocalization.message("nutrition.chat.daily.tips", locale)}")
            response.tips.forEach { tip ->
                sb.appendLine("• $tip")
            }
        }

        return sb.toString().trim()
    }

    private fun resolveLocale(userId: Long): String {
        val language = userSettingsRepository.findByUser_Id(userId).orElse(null)?.language
        return AILocalization.normalizeLocale(language)
    }

    private fun determineMealType(userId: Long): MealType {
        val zoneId = AppTime.resolveZoneId(userSettingsRepository.findByUser_Id(userId).orElse(null)?.timeZone)
        val localHour = AppTime.toUserLocalDateTime(AppTime.utcNow(), zoneId).hour
        return when (localHour) {
            in 5..10 -> MealType.BREAKFAST
            in 11..14 -> MealType.LUNCH
            in 17..21 -> MealType.DINNER
            else -> MealType.SNACK
        }
    }
}

/** 지난 날 식사를 남길 때 끼니별 대표 현지 시각 */
internal fun pastMealLocalTime(type: MealType): java.time.LocalTime = when (type) {
    MealType.BREAKFAST -> java.time.LocalTime.of(8, 0)
    MealType.LUNCH -> java.time.LocalTime.of(12, 30)
    MealType.DINNER -> java.time.LocalTime.of(19, 0)
    MealType.SNACK -> java.time.LocalTime.of(15, 30)
}
