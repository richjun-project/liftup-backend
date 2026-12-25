package com.richjun.liftupai.domain.ai.service

import com.richjun.liftupai.domain.workout.service.new.RecoRules
import com.richjun.liftupai.domain.workout.service.new.SessionFit

import com.richjun.liftupai.domain.ai.dto.*
import com.richjun.liftupai.domain.auth.repository.UserRepository
import com.richjun.liftupai.domain.chat.entity.ChatAction
import com.richjun.liftupai.domain.chat.entity.ChatMessage
import com.richjun.liftupai.domain.chat.entity.MessageStatus
import com.richjun.liftupai.domain.chat.entity.MessageType
import com.richjun.liftupai.domain.chat.repository.ChatMessageRepository
import com.richjun.liftupai.domain.user.entity.UserProfile
import com.richjun.liftupai.domain.user.entity.ExperienceLevel
import com.richjun.liftupai.domain.user.entity.UserSettings
import com.richjun.liftupai.domain.user.repository.UserProfileRepository
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.workout.repository.ExerciseRepository
import com.richjun.liftupai.domain.workout.repository.UserExerciseOverrideRepository
import com.richjun.liftupai.domain.workout.repository.UserProgramEnrollmentRepository
import com.richjun.liftupai.domain.workout.dto.*
import com.richjun.liftupai.domain.workout.entity.*
import com.richjun.liftupai.domain.workout.util.ExerciseNameNormalizer
import com.richjun.liftupai.domain.workout.util.ExerciseSuitability
import com.richjun.liftupai.domain.workout.util.SessionDurationFitter
import com.richjun.liftupai.domain.workout.util.WorkoutFocus
import com.richjun.liftupai.domain.workout.util.WorkoutLocalization
import com.richjun.liftupai.domain.workout.util.WorkoutTargetResolver
import com.richjun.liftupai.global.exception.ResourceNotFoundException
import com.richjun.liftupai.domain.ai.service.GeminiAIService
import com.richjun.liftupai.domain.workout.service.AutoProgramSelector
import com.richjun.liftupai.domain.workout.service.ExerciseCatalogLocalizationService
import com.richjun.liftupai.domain.workout.service.FocusArea
import com.richjun.liftupai.domain.workout.service.TemplatePlanAdapter
import com.richjun.liftupai.domain.workout.service.UserTrainingContextResolver
import com.richjun.liftupai.domain.workout.service.RecommendationConstants
import com.richjun.liftupai.domain.workout.service.RecommendationExerciseRanking
import com.richjun.liftupai.domain.workout.service.WorkoutProgressTracker
import com.richjun.liftupai.domain.workout.service.WorkoutProgramPosition
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import com.richjun.liftupai.global.time.AppTime
import java.time.LocalDateTime
import java.util.UUID

/** AI 에게 줄 후보가 이보다 적으면 기준을 한 단계 낮춘다 */
private const val MIN_AI_CANDIDATES = 8

@Service
@Transactional
class AIAnalysisService(
    private val userRepository: UserRepository,
    private val userProfileRepository: UserProfileRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val exerciseRepository: ExerciseRepository,
    private val geminiAIService: GeminiAIService,
    private val objectMapper: ObjectMapper,
    private val workoutProgressTracker: WorkoutProgressTracker,
    private val ptRecommendationEngine: com.richjun.liftupai.domain.workout.service.PTRecommendationEngine,
    private val workoutSessionRepository: com.richjun.liftupai.domain.workout.repository.WorkoutSessionRepository,
    private val chatMessageRepository: ChatMessageRepository,
    private val exerciseNameNormalizer: ExerciseNameNormalizer,
    private val vectorWorkoutRecommendationService: com.richjun.liftupai.domain.workout.service.vector.VectorWorkoutRecommendationService,
    private val workoutExerciseRepository: com.richjun.liftupai.domain.workout.repository.WorkoutExerciseRepository,
    private val exerciseSetRepository: com.richjun.liftupai.domain.workout.repository.ExerciseSetRepository,
    private val muscleRecoveryRepository: com.richjun.liftupai.domain.recovery.repository.MuscleRecoveryRepository,
    private val autoProgramSelector: AutoProgramSelector,
    private val exerciseCatalogLocalizationService: ExerciseCatalogLocalizationService,
    private val injuryFilterService: com.richjun.liftupai.domain.workout.service.InjuryFilterService,
    private val userProgramEnrollmentRepository: UserProgramEnrollmentRepository,
    private val userExerciseOverrideRepository: UserExerciseOverrideRepository,
    private val trainerContextBuilder: TrainerContextBuilder,
    private val coachAgentService: com.richjun.liftupai.domain.ai.agent.CoachAgentService,
    /** 유료 여부로 오늘 운동 추천 모델을 고른다(없으면 무료로 본다 — 테스트 생성자 호환) */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private val subscriptionService: com.richjun.liftupai.domain.subscription.service.SubscriptionService? = null,
    /** 추천 v3 사용자에게만 채팅 추천의 세트·횟수·휴식·무게를 엔진 처방으로(없거나 v2 면 지금 그대로) */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private val reco3Switch: com.richjun.liftupai.domain.reco3.facade.Reco3Switch? = null,
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private val reco3Facade: com.richjun.liftupai.domain.reco3.facade.Reco3Facade? = null,
) {


    private val log = org.slf4j.LoggerFactory.getLogger(AIAnalysisService::class.java)

    private data class RecommendationProgramContext(
        val programDays: Int,
        val programType: String,
        val workoutSequence: List<WorkoutType>
    )

    fun analyzeForm(userId: Long, request: FormAnalysisRequest): FormAnalysisResponse {
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }

        val exercise = exerciseRepository.findById(request.exerciseId)
            .orElseThrow { ResourceNotFoundException("Exercise not found") }

        // Gemini AI를 사용한 자세 분석
        val analysisPrompt = buildFormAnalysisPrompt(exercise.name, request.videoUrl ?: request.imageUrl)
        val aiResponse = geminiAIService.analyzeContent(analysisPrompt)

        // AI 응답 파싱 (실제로는 더 정교한 파싱 로직 필요)
        return parseFormAnalysisResponse(aiResponse)
    }

    fun getRecommendations(userId: Long, type: String, muscleGroups: List<String>): RecommendationsResponse {
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }

        val profile = userProfileRepository.findByUser_Id(userId).orElse(null)

        // Gemini AI를 사용한 추천 생성
        val recommendationPrompt = buildRecommendationPrompt(type, muscleGroups, profile)
        val aiResponse = geminiAIService.generateRecommendations(recommendationPrompt)

        // AI 응답 파싱
        return parseRecommendationsResponse(aiResponse, type)
    }

    // Helper methods
    private fun buildFormAnalysisPrompt(exerciseName: String, mediaUrl: String?): String {
        return """
            Exercise: $exerciseName
            Media URL: $mediaUrl

            Analyze this exercise form and provide:
            1. A form accuracy score (0-100)
            2. Areas that need improvement
            3. Specific corrections
            4. An overall summary
        """.trimIndent()
    }

    private fun buildRecommendationPrompt(type: String, muscleGroups: List<String>, profile: Any?): String {
        val profileInfo = if (profile is UserProfile) {
            """
            Experience level: ${profile.experienceLevel}
            Goals: ${profile.goals.joinToString()}
            Weekly workout days: ${profile.weeklyWorkoutDays}
            Preferred workout time: ${profile.preferredWorkoutTime}
            Workout split: ${profile.workoutSplit}
            Workout duration: ${profile.workoutDuration} min
            """.trimIndent()
        } else {
            "No profile information available"
        }

        return """
            Recommendation type: $type
            Muscle groups: ${muscleGroups.joinToString(", ")}
            User profile:
            $profileInfo

            Recommend:
            1. A workout program
            2. Nutrition guidance
            3. Recovery guidance
        """.trimIndent()
    }

    private fun parseFormAnalysisResponse(aiResponse: String): FormAnalysisResponse {
        // 실제로는 AI 응답을 정교하게 파싱
        // 여기서는 간단한 예시
        return FormAnalysisResponse(
            analysis = "Overall form looks solid.",
            score = 85,
            improvements = listOf(
                "Bend the knees slightly more",
                "Keep the spine neutral"
            ),
            corrections = listOf(
                "Set the feet to shoulder width",
                "Keep the gaze forward"
            )
        )
    }

    private fun parseRecommendationsResponse(aiResponse: String, type: String): RecommendationsResponse {
        // 실제로는 AI 응답을 정교하게 파싱
        return RecommendationsResponse(
            workouts = listOf(
                WorkoutRecommendation(
                    exerciseId = 1,
                    name = "Bench Press",
                    sets = 4,
                    reps = "8-10",
                    reason = "Effective for chest strength and muscle growth",
                    difficulty = "Intermediate"
                )
            ),
            nutrition = listOf(
                NutritionRecommendation(
                    food = "Chicken Breast",
                    calories = 165,
                    macros = Macros(31.0, 0.0, 3.6),
                    timing = "Within 30 minutes after training",
                    reason = "Provides protein to support muscle recovery"
                )
            ),
            recovery = listOf(
                RecoveryRecommendation(
                    activity = "Stretching",
                    duration = 15,
                    intensity = "Low",
                    benefits = listOf("Improved mobility", "Reduced muscle tightness")
                )
            )
        )
    }

    fun chat(userId: Long, request: ChatRequest): ChatResponse {
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }
        val locale = resolveLocale(userId, null)

        // 컨텍스트 정보를 포함한 프롬프트 생성
        val enhancedMessage = if (request.context != null) {
            buildContextualMessage(request.message, request.context)
        } else {
            request.message
        }

        // 코치가 먼저 보낸 말(SYSTEM — 체크인·운동 후 반응)도 코치의 턴이다. 빼면 "네"가 무엇에 대한 답인지 모른다.
        // 직전 대화를 함께 넘긴다. 이 경로가 실제 앱이 쓰는 채팅 엔드포인트이므로
        // 여기에 히스토리가 없으면 AI가 자기 직전 답변조차 못 봐서 후속 질문에 되묻는다.
        // 대화 시각도 같이 — 프롬프트가 '지금'과 지난 대화 사이를 안다(2026-12-22 524: 전날 저녁 프로틴 대화를 이튿날 아침의 말로 읽음)
        val historyRows = try {
            chatMessageRepository
                .findByUserOrderByTimestampDesc(user, org.springframework.data.domain.PageRequest.of(0, 10))
                .content
                .reversed()
        } catch (e: Exception) {
            println("[AIAnalysisService] failed to load chat history for user $userId: ${e.message}")
            emptyList()
        }
        val history = historyRows.map { (it.userMessage ?: "") to (it.aiResponse ?: "") }
        val historyAtUtc = historyRows.map { it.timestamp }

        // 트레이너가 오늘 플랜·최근 운동을 알고 말하게 한다(실패해도 채팅은 계속).
        val trainer = try {
            trainerContextBuilder.build(user, locale)
        } catch (e: Exception) {
            println("[AIAnalysisService] trainer context unavailable for user $userId: ${e.message}")
            null
        }

        // Gemini AI에게 응답 요청 — 에이전트가 켜진 사용자는 도구를 쓰는 에이전트 루프로(실패하면 안에서 단발 경로로 떨어진다)
        val startTime = System.currentTimeMillis()
        var tools: List<com.richjun.liftupai.domain.ai.agent.CoachAgentService.ToolUse> = emptyList()
        val reply = try {
            if (coachAgentService.enabledFor(user.id)) {
                val agent = coachAgentService.reply(user, enhancedMessage, history, trainer?.block, request.images.orEmpty(), historyAtUtc)
                tools = agent.tools
                GeminiAIService.ChatReply(agent.text, agent.actions)
            } else {
                geminiAIService.generateReply(enhancedMessage, user, history, trainer?.block, request.images.orEmpty(), historyAtUtc)
            }
        } catch (e: Exception) {
            // 에러 발생 시 실패 메시지 저장
            val errorMessage = ChatMessage(
                user = user,
                userMessage = request.message,
                aiResponse = WorkoutLocalization.message("ai.chat.error", locale),
                messageType = MessageType.TEXT,
                status = MessageStatus.FAILED,
                error = e.message
            )
            chatMessageRepository.save(errorMessage)
            throw e
        }

        val responseTime = System.currentTimeMillis() - startTime
        val aiReply = reply.text
        val actions = ChatActionRules.finalize(reply.actions, request.message, hasActivePlan = trainer?.hasActivePlan == true)

        // 성공한 경우 ChatMessage 저장
        val chatMessage = ChatMessage(
            user = user,
            userMessage = request.message,
            aiResponse = aiReply,
            messageType = MessageType.TEXT,
            status = MessageStatus.COMPLETED,
            responseTime = responseTime,
            actions = ChatAction.join(actions),
            attachmentUrl = request.images?.firstOrNull()?.takeIf { it.startsWith("https://") },
            toolTrace = tools.takeIf { it.isNotEmpty() }?.joinToString(",") { t ->
                t.name + (if (!t.ok) ":fail" else "") + (if (t.changed) ":changed" else "")
            }?.take(500)
        )

        val savedMessage = chatMessageRepository.save(chatMessage)

        // 응답에서 추천 키워드 추출 (선택사항)
        val suggestions = extractSuggestions(aiReply, locale)

        return ChatResponse(
            reply = aiReply,
            timestamp = AppTime.formatUtcRequired(savedMessage.timestamp),
            messageId = savedMessage.id.toString(),
            suggestions = suggestions,
            actions = actions.map { it.name },
            tools = com.richjun.liftupai.domain.ai.dto.ToolUseCompat.forClient(
                tools.map { ToolUseDto(it.name, it.ok, it.changed) },
                currentAppVersion()
            )
        )
    }

    /** 지금 요청의 X-App-Version(앱이 모든 요청에 붙인다). 요청 밖(스케줄러 등)이면 null. */
    private fun currentAppVersion(): String? = com.richjun.liftupai.domain.analytics.ClientInfo.currentAppVersion()

    private fun buildContextualMessage(message: String, context: ChatContext): String {
        val contextInfo = StringBuilder()

        context.workoutType?.let {
            contextInfo.append("Current workout type: $it\n")
        }
        context.currentExercise?.let {
            contextInfo.append("Current exercise: $it\n")
        }
        context.userGoal?.let {
            contextInfo.append("User goal: $it\n")
        }

        return if (contextInfo.isNotEmpty()) {
            """
            [Context]
            $contextInfo

            [User Question]
            $message
            """.trimIndent()
        } else {
            message
        }
    }

    private fun extractSuggestions(aiReply: String, locale: String): List<String> {
        val suggestions = mutableListOf<String>()

        // AI 응답에서 운동 관련 키워드 추출
        when {
            containsAny(aiReply, *WorkoutLocalization.keywordAliases("chat.keyword.chest").toTypedArray()) ->
                suggestions.add(WorkoutLocalization.message("chat.suggestion.view_chest", locale))
            containsAny(aiReply, *WorkoutLocalization.keywordAliases("chat.keyword.back").toTypedArray()) ->
                suggestions.add(WorkoutLocalization.message("chat.suggestion.view_back", locale))
            containsAny(aiReply, *WorkoutLocalization.keywordAliases("chat.keyword.legs").toTypedArray()) ->
                suggestions.add(WorkoutLocalization.message("chat.suggestion.view_legs", locale))
            containsAny(aiReply, *WorkoutLocalization.keywordAliases("chat.keyword.nutrition").toTypedArray()) ->
                suggestions.add(WorkoutLocalization.message("chat.suggestion.nutrition", locale))
            containsAny(aiReply, *WorkoutLocalization.keywordAliases("chat.keyword.program").toTypedArray()) ->
                suggestions.add(WorkoutLocalization.message("chat.suggestion.program", locale))
        }

        // 최대 3개까지만 제안
        return suggestions.take(3)
    }

    private fun containsAny(text: String, vararg keywords: String): Boolean {
        return keywords.any { keyword -> text.contains(keyword, ignoreCase = true) }
    }

    fun getAIWorkoutRecommendation(
        userId: Long,
        duration: Int? = null,
        equipment: String? = null,
        targetMuscle: String? = null,
        difficulty: String? = null,
        localeOverride: String? = null
    ): AIWorkoutRecommendationResponse {
        // 단계별 시간 — 2026-11-03 운영 16초 중 모델 호출은 8~11초(같은 프롬프트 직접 호출)라 나머지가 어디서 나는지 본다
        val t0 = System.nanoTime()
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }

        val profile = userProfileRepository.findByUser_Id(userId).orElse(null)
        val settings = userSettingsRepository.findByUser_Id(userId).orElse(null)
        val locale = resolveLocale(userId, localeOverride)

        // 장비·부상(프로필 ∪ 설정)·수준·나이·집중 부위·세션 시간을 단일 해석기로 한 번만 읽는다.
        // 세션 시간: 요청 → 저장된 설정 → 프로필 → 45분. 예전엔 앱이 시간을 안 보내면 저장값과 무관하게 항상 30분을 만들었다(F01).
        val ctx = UserTrainingContextResolver.of(settings, profile, UserTrainingContextResolver.Overrides(sessionMinutes = duration, locale = locale))
        // 첫 세션(완료 운동 0회)이고 시간을 직접 고르지 않았으면 하루 상세·대시보드·트레이너 첫 인사와 같은 규칙(앞 4종목·30분 안).
        // 2026-11-03 운영: 온보딩 직후 채팅 "오늘의 운동 추천"을 누른 초보(SPARTAN)가 트레이너 첫 인사("4종목 약 30분")와 달리
        // 6종목·60분·난이도 중급을 받고 시작 없이 떠났다(10-30 의 283 도 같은 버튼에서 이탈). 이 경로만 규칙 밖이었다.
        // 상급·전문가는 규칙 밖(FirstSessionRule.appliesTo, 2026-11-12)
        val firstSession = duration == null &&
            com.richjun.liftupai.domain.workout.service.FirstSessionRule.appliesTo(ctx.level) &&
            workoutSessionRepository.countByUserAndStatus(user, SessionStatus.COMPLETED) == 0L
        val resolvedDuration = if (firstSession) {
            com.richjun.liftupai.domain.workout.service.FirstSessionRule.minutes(ctx.sessionMinutesOrDefault())
        } else {
            ctx.sessionMinutesOrDefault()
        }
        // 표시 난이도: 요청 → 사용자 수준(퀵 추천과 같은 표) → AI 값. 예전엔 AI 가 붙인 값이라 초보에게 "중급"이 나갔다.
        val displayDifficulty = difficulty ?: difficultyKeyForLevel(ctx.level)

        // Check if user has started a workout today
        val hasStartedToday = workoutProgressTracker.hasStartedWorkoutToday(user)

        val programContext = resolveRecommendationProgramContext(user, profile, settings)
        val programPosition = workoutProgressTracker.getNextWorkoutInProgram(user, programContext.programDays)
        val normalizedTargetMuscle = WorkoutTargetResolver.recommendationKey(targetMuscle)
        val availableEquipment = ctx.equipment

        // Determine target muscle based on program position if not specified
        val adjustedTargetMuscle = if (!hasStartedToday && normalizedTargetMuscle == null) {
            val workoutType = programContext.workoutSequence.getOrNull(programPosition.day - 1) ?: WorkoutType.FULL_BODY

            when (workoutType) {
                WorkoutType.PUSH, WorkoutType.CHEST -> "chest"
                WorkoutType.PULL, WorkoutType.BACK -> "back"
                WorkoutType.LEGS, WorkoutType.LOWER -> "legs"
                WorkoutType.UPPER -> "upper"
                WorkoutType.ARMS -> "arms"
                WorkoutType.SHOULDERS -> "shoulders"
                WorkoutType.ABS -> "core"
                else -> "full_body"
            }
        } else {
            normalizedTargetMuscle
        }

        // 1단계: 벡터 검색으로 후보 운동 가져오기 (DB에서만 선택)
        val rawCandidates = vectorWorkoutRecommendationService.recommendExercises(
            user = user,
            profile = profile,
            duration = resolvedDuration,
            targetMuscle = adjustedTargetMuscle,
            equipment = equipment,
            availableEquipment = availableEquipment,
            difficulty = difficulty,
            workoutType = null,
            limit = 20 // 충분한 후보 확보
        )

        // 부상 기반 운동 제외. settings 행은 가입 시 항상 생기지만 injuries 는 비어 있고,
        // 기기 가입 부상은 user_profile_injuries 에 저장된다 — `settings?.injuries ?: profile?.injuries` 는
        // 빈 집합을 골라 필터를 통째로 무력화했다(로컬 e2e: 무릎 부상자 6개 중 4개가 무릎 부하 운동).
        val userInjuries = ctx.injuries
        val injuryFilteredCandidates = if (userInjuries.isNotEmpty()) {
            injuryFilterService.filterExercises(rawCandidates, userInjuries)
        } else {
            rawCandidates
        }
        // 실제로 할 수 있는 운동만 — 홈트 사용자의 철봉 동작, 초보·고령·미성년의 맨몸 풀업·평행봉 딥스·점프
        val suitable = ctx.suitability()
        // 벡터 후보만으로는 추천 가능(plan-eligible) 종목이 모자랄 때가 많다 — 카탈로그 698개가 같은 등급·인기도(STANDARD 55)라
        // 동점이 이름순으로 갈려 "alternate-…" 류 특수 동작이 앞에 몰렸다(골든셋 2026-09-28). 목표 부위의 추천 가능 종목을 인기순으로 보탠다.
        val normalizedEquipment = normalizeAvailableEquipment(availableEquipment)
        val planEligibleExtra = categoriesForTarget(adjustedTargetMuscle)
            .flatMap { cat -> try { exerciseRepository.findPlanEligibleByCategoryOrderByPopularity(cat).take(12) } catch (e: Exception) { emptyList() } }
            .let { if (userInjuries.isEmpty()) it else injuryFilterService.filterExercises(it, userInjuries) }
            .filter { equipmentUsable(it, normalizedEquipment) }
        // 집중 부위 후보(11-22): 오늘 목표가 허락하는 집중 부위의 추천 가능 종목을 인기순으로 몇 개 보탠다 — 몫(약 1/3)을 채울 재료
        // 거르기(부상·장비·할 수 있는지) 다음에 자른다 — 먼저 자르면 무릎 부상·홈트 사용자는 인기 상위(스쿼트·바벨)가 다 걸러져 글루트 후보가 1개였다(11-22 실측)
        val focusExtra = focusShare(ctx.focusAreas, adjustedTargetMuscle, targetExerciseCount(resolvedDuration)).areas
            .flatMap { area ->
                area.candidateCategories()
                    .flatMap { cat -> try { exerciseRepository.findPlanEligibleByCategoryOrderByPopularity(cat) } catch (e: Exception) { emptyList() } }
                    .filter { area.hits(it) && equipmentUsable(it, normalizedEquipment) && suitable(it) }
                    .let { if (userInjuries.isEmpty()) it else injuryFilterService.filterExercises(it, userInjuries) }
                    .take(6)
            }
        val candidateExercises = applyExerciseOverrides(user, (injuryFilteredCandidates + planEligibleExtra + focusExtra).distinctBy { it.id }, userInjuries)
            .let { list -> list.filter(suitable).ifEmpty { list } }
            // 벡터 후보에는 "햄스트링 컬 펀치", "사이드 킥 스쿼트" 같은 특수·킥복싱 동작이 섞인다 — 전문 파워리프터의
            // 첫 종목으로 나갔다(골든셋 2026-09-28). 추천 가능(plan-eligible) 종목이 충분하면 그것만, 아니면 SPECIALIZED 만 뺀다.
            .let { list ->
                list.filter { it.isPlanEligible }.takeIf { it.size >= MIN_AI_CANDIDATES }
                    ?: list.filter { it.recommendationTier != com.richjun.liftupai.domain.workout.entity.RecommendationTier.SPECIALIZED }.takeIf { it.size >= MIN_AI_CANDIDATES }
                    ?: list
            }

        println("Loaded ${rawCandidates.size} candidates, ${rawCandidates.size - injuryFilteredCandidates.size} filtered by injuries, ${candidateExercises.size} remaining after overrides")

        // 2단계: 구조화된 프롬프트 생성 with 후보 운동 목록
        val prompt = buildStructuredWorkoutPrompt(
            user,
            profile,
            settings,
            resolvedDuration,
            equipment,
            availableEquipment,
            adjustedTargetMuscle,
            displayDifficulty, // 요청이 없으면 사용자 수준 — 예전엔 "Difficulty code: intermediate" 가 초보에게도 나갔다
            programPosition,
            hasStartedToday,
            programContext.programType,
            locale,
            candidateExercises, // 후보 운동 목록 전달
            ctx,
        )

        // 3단계: AI가 후보 중에서 선택
        val t1 = System.nanoTime()
        // 유료(구독 중)는 더 좋은 추천 모델(gemini.reco-model-pro), 무료는 기본 모델 — 11-21 대표 결정
        val pro = subscriptionService?.hasActiveSubscription(userId) ?: false
        val aiResponse = geminiAIService.generateRecommendations(prompt, pro)
        val t2 = System.nanoTime()

        // AI 응답을 WorkoutRecommendationDetail로 파싱
        val recommendation = parseAIWorkoutResponse(
            user, aiResponse, resolvedDuration, equipment, adjustedTargetMuscle, locale, userInjuries, availableEquipment, suitable, candidateExercises, ctx,
            maxExercises = if (firstSession) com.richjun.liftupai.domain.workout.service.FirstSessionRule.MAX_EXERCISES else null,
            displayDifficulty = displayDifficulty,
        )

        val t3 = System.nanoTime()
        log.info("[AI-RECO] user={} first={} min={} n={} prepMs={} modelMs={} parseMs={}",
            userId, firstSession, resolvedDuration, recommendation.exercises.size,
            (t1 - t0) / 1_000_000, (t2 - t1) / 1_000_000, (t3 - t2) / 1_000_000)

        // 대체 운동 생성
        val alternatives = generateAIAlternatives(resolvedDuration, equipment, adjustedTargetMuscle, locale)

        // AI 인사이트 생성 (AI 응답에서 파싱한 데이터 사용)
        val insights = parseAIInsights(aiResponse, locale)

        return AIWorkoutRecommendationResponse(
            recommendation = applyReco3(userId, locale, recommendation),
            alternatives = alternatives,
            aiInsights = insights
        )
    }

    /**
     * 추천 v3 사용자: 고른 종목은 그대로 두고 세트·횟수·휴식·무게만 엔진 처방으로 바꾼다(앱 하루 화면·대체 후보·채팅 도구와 같은 숫자).
     * 이 추천으로 바로 운동을 시작하므로 처방을 남긴다(저장 때 연결). 무엇이든 실패하면 원래 추천 그대로(ERROR 로그).
     */
    internal fun applyReco3(userId: Long, locale: String, rec: AIWorkoutDetail): AIWorkoutDetail {
        val sw = reco3Switch ?: return rec
        val facade = reco3Facade ?: return rec
        if (!sw.isV3(userId)) return rec
        return try {
            val ids = rec.exercises.mapNotNull { it.exerciseId.toLongOrNull() }
            if (ids.isEmpty()) return rec
            val loaded = facade.load(userId, locale, ids)
            // 오늘 Day 에 있는 종목은 하루 화면과 같은 처방(보충 2세트·빈 봉 교체 포함), 나머지는 종목 하나 처방.
            val today = facade.effectiveDay(loaded)?.let { facade.sessionOf(loaded, it) }
            val dayRx = today?.session?.exercises.orEmpty()
            val picked = ids.distinct().mapNotNull { id ->
                val rx = dayRx.firstOrNull { it.exerciseId == id }
                    ?: dayRx.firstOrNull { it.swappedFromExerciseId == id }
                    ?: facade.exerciseOf(loaded, id)?.rx
                rx?.let { id to it }
            }.toMap()
            val (inDay, others) = picked.values.distinctBy { it.exerciseId }.partition { rx -> dayRx.any { it.exerciseId == rx.exerciseId } }
            if (today != null && inDay.isNotEmpty()) {
                facade.record(today.loaded, today.session.dayNumber, inDay, shadow = false, daySets = dayRx.sumOf { it.sets })
            }
            facade.record(loaded, null, others, shadow = false)
            rec.copy(exercises = rec.exercises.map { e ->
                val id = e.exerciseId.toLongOrNull() ?: return@map e
                val rx = picked[id] ?: return@map e
                // 빈 봉도 무거워 바꾼 종목은 이름까지 하루 화면을 따른다.
                val swapped = rx.exerciseId != id
                e.copy(
                    exerciseId = rx.exerciseId.toString(),
                    name = if (swapped) today!!.loaded.name(rx.exerciseId) else e.name,
                    sets = rx.sets, reps = rx.targetReps.toString(), rest = rx.restSeconds,
                    suggestedWeight = com.richjun.liftupai.domain.reco3.facade.Reco3DayAssembler.suggestedWeight(rx),
                )
            })
        } catch (e: Exception) {
            log.error("[RECO3] chat recommendation failed → v2 user={}", userId, e)
            rec
        }
    }

    private fun resolveRecommendationProgramContext(
        user: com.richjun.liftupai.domain.auth.entity.User,
        profile: UserProfile?,
        settings: UserSettings?
    ): RecommendationProgramContext {
        val configuredProgramType = settings?.workoutSplit
            ?: profile?.workoutSplit
            ?: "PPL"
        val programDays = settings?.weeklyWorkoutDays
            ?: profile?.weeklyWorkoutDays
            ?: 3
        val autoRecommendation = if (configuredProgramType.equals("AUTO", ignoreCase = true)) {
            autoProgramSelector.selectProgram(user)
        } else {
            null
        }

        return RecommendationProgramContext(
            programDays = programDays,
            programType = autoRecommendation?.programType ?: configuredProgramType,
            workoutSequence = autoRecommendation?.workoutSequence
                ?: workoutProgressTracker.getWorkoutTypeSequence(configuredProgramType)
        )
    }

    /**
     * 부상 목록: 프로필 ∪ 설정의 합집합(UserTrainingContextResolver 와 같은 규칙). 부위만 남기고 "none" 은 뺀다.
     * 예전엔 설정에 값이 하나라도 있으면 프로필(기기 가입 경로가 저장하는 곳)을 통째로 무시해 무릎 부상이 빠졌다.
     */
    internal fun resolveUserInjuries(settings: UserSettings?, profile: UserProfile?): Set<String> =
        UserTrainingContextResolver.of(settings, profile).injuries

    /** 부상 제한(큐레이션 테이블 + 종목 속성 규칙) 종목을 제거한다. */
    internal fun dropInjuryRestricted(byId: Map<Long, Exercise>, injuries: Set<String>): Map<Long, Exercise> {
        if (injuries.isEmpty() || byId.isEmpty()) return byId
        val safeIds = injuryFilterService.filterExercises(byId.values.toList(), injuries).map { it.id }.toSet()
        val dropped = byId.keys - safeIds
        if (dropped.isNotEmpty()) {
            println("[AIAnalysisService] dropped ${dropped.size} injury-restricted exercise(s) from AI pick: ${dropped.map { byId[it]?.name }}")
        }
        return byId.filterKeys { it in safeIds }
    }

    /** 보유 장비 표기를 Equipment enum 이름으로 정규화. 헬스장 전체 보유 표기는 "제한 없음"(빈 집합). 모든 경로가 같은 정규화(RecoRules)를 쓴다. */
    internal fun normalizeAvailableEquipment(raw: Collection<String>): Set<String> = RecoRules.normalizeEquipment(raw)

    internal fun equipmentUsable(ex: Exercise, available: Set<String>): Boolean {
        val eq = ex.equipment?.name ?: return true
        return available.isEmpty() || eq == "BODYWEIGHT" || eq == "OTHER" || eq in available
    }

    /**
     * 보유 장비로 할 수 없는 운동을 빼고, 빠진 운동마다 같은 카테고리의 가능한 운동(인기순, 부상 안전)으로 대체한다.
     * @return (최종 id→운동 맵, 새로 추가된 대체 운동 목록)
     */
    /** 회복률 50% 미만 근육(벡터 후보 단계와 같은 기준). 조회 실패 시 빈 집합. */
    private fun recoveringMuscles(user: com.richjun.liftupai.domain.auth.entity.User): Set<com.richjun.liftupai.domain.workout.entity.MuscleGroup> = try {
        muscleRecoveryRepository.findByUser(user)
            .filter { it.recoveryPercentage < com.richjun.liftupai.domain.workout.service.RecommendationConstants.RECOVERY_THRESHOLD_PERCENT }
            .flatMap { com.richjun.liftupai.domain.workout.util.WorkoutTargetResolver.muscleGroupsFor(it.muscleGroup) }.toSet()
    } catch (e: Exception) { emptySet() }

    internal fun replaceEquipmentMismatch(
        byId: Map<Long, Exercise>,
        availableEquipment: Set<String>,
        injuries: Set<String>,
        recovering: Set<com.richjun.liftupai.domain.workout.entity.MuscleGroup> = emptySet(),
        suitable: (Exercise) -> Boolean = { true },
    ): Pair<Map<Long, Exercise>, List<Exercise>> {
        val available = normalizeAvailableEquipment(availableEquipment)
        // 장비 제한이 없어도(헬스장) 초보·고령자에게 맞지 않는 동작은 같은 부위의 다른 운동으로 바꾼다
        fun ok(ex: Exercise) = equipmentUsable(ex, available) && suitable(ex)
        val kept = byId.filterValues { ok(it) }
        val removed = byId.values.filter { !ok(it) }
        if (removed.isEmpty()) return byId to emptyList()
        val usedIds = kept.keys.toMutableSet()
        val usedNames = kept.values.map { it.name.trim().lowercase() }.toMutableSet()
        val replacements = mutableListOf<Exercise>()
        fun pickFrom(category: ExerciseCategory): Exercise? {
            val candidates = try { exerciseRepository.findPlanEligibleByCategoryOrderByPopularity(category) } catch (e: Exception) { emptyList() }
            return candidates.firstOrNull { c ->
                c.id !in usedIds && c.name.trim().lowercase() !in usedNames && ok(c) &&
                    c.muscleGroups.none { it in recovering } &&
                    (injuries.isEmpty() || injuryFilterService.filterExercises(listOf(c), injuries).isNotEmpty())
            }?.also { usedIds += it.id; usedNames += it.name.trim().lowercase() }
        }
        // 1차: 빠진 운동과 같은 카테고리. 2차: 그래도 모자라면 다른 상체·코어 카테고리로 개수를 맞춘다.
        for (gone in removed) pickFrom(gone.category)?.let { replacements += it }
        val fillers = listOf(ExerciseCategory.CHEST, ExerciseCategory.BACK, ExerciseCategory.SHOULDERS, ExerciseCategory.ARMS, ExerciseCategory.CORE, ExerciseCategory.LEGS)
        var guard = 0
        while (replacements.size < removed.size && guard++ < 12) {
            val before = replacements.size
            for (cat in fillers) { if (replacements.size >= removed.size) break; pickFrom(cat)?.let { replacements += it } }
            if (replacements.size == before) break
        }
        log.info("[AIAnalysisService] equipment/suitability filter: dropped ${removed.map { it.name }} → replaced with ${replacements.map { it.name }} (available=$available)")
        return (kept + replacements.associateBy { it.id }) to replacements
    }

    private fun collectAvailableEquipment(settings: UserSettings?, profile: UserProfile?): Set<String> =
        UserTrainingContextResolver.of(settings, profile).equipment

    private fun applyExerciseOverrides(
        user: com.richjun.liftupai.domain.auth.entity.User,
        candidates: List<Exercise>,
        injuries: Set<String>
    ): List<Exercise> {
        val enrollment = userProgramEnrollmentRepository.findFirstByUserAndStatusOrderByStartDateDesc(
            user,
            EnrollmentStatus.ACTIVE
        ) ?: return candidates

        val overrides = userExerciseOverrideRepository.findByEnrollmentId(enrollment.id)
        if (overrides.isEmpty()) return candidates

        val originalIds = overrides.map { it.originalExercise.id }.toSet()
        val substitutes = overrides
            .map { it.substituteExercise }
            .let { replacements ->
                if (injuries.isNotEmpty()) injuryFilterService.filterExercises(replacements, injuries) else replacements
            }

        return (candidates.filterNot { it.id in originalIds } + substitutes)
            .distinctBy { it.id }
    }

    private fun buildStructuredWorkoutPrompt(
        user: com.richjun.liftupai.domain.auth.entity.User,
        profile: UserProfile?,
        settings: UserSettings?,
        duration: Int?,
        equipment: String?,
        availableEquipment: Set<String>,
        targetMuscle: String?,
        difficulty: String?,
        programPosition: WorkoutProgramPosition? = null,
        hasStartedToday: Boolean = false,
        resolvedProgramType: String? = null,
        locale: String,
        candidateExercises: List<Exercise> = emptyList(),
        ctx: UserTrainingContextResolver.Context = UserTrainingContextResolver.Context.EMPTY,
    ): String {
        val workoutDuration = duration ?: ctx.sessionMinutesOrDefault()
        val targetDifficulty = WorkoutLocalization.difficultyKey(difficulty)
        val responseLanguage = responseLanguage(locale)

        // PT 스타일 정보 추가
        val ptStyle = profile?.ptStyle ?: com.richjun.liftupai.domain.user.entity.PTStyle.GAME_MASTER
        val weeklyWorkoutDays = settings?.weeklyWorkoutDays ?: profile?.weeklyWorkoutDays
        val preferredWorkoutTime = settings?.preferredWorkoutTime ?: profile?.preferredWorkoutTime
        val workoutSplit = resolvedProgramType ?: settings?.workoutSplit ?: profile?.workoutSplit
        val workoutDurationPreference = settings?.workoutDuration ?: profile?.workoutDuration

        val userGender = profile?.gender ?: "not set"
        val userAge = profile?.age
        val userBodyWeight = profile?.bodyInfo?.weight
        // 프롬프트도 후처리와 같은 부상 집합(프로필 ∪ 설정)을 본다 — 예전엔 설정이 비어 있으면 "Injuries: none" 이 나갔다
        val userInjuries = if (ctx === UserTrainingContextResolver.Context.EMPTY) resolveUserInjuries(settings, profile) else ctx.injuries
        val focusAreasText = ctx.focusAreas.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.name.lowercase() }
        // 집중 부위 몫을 숫자로(11-22) — 예전 "최소 하나"는 글루트 집중 사용자에게 글루트 1종목만 나오게 했다
        val share = focusShare(ctx.focusAreas, targetMuscle, targetExerciseCount(workoutDuration))
        val focusRule = if (share.quota <= 0) "No focus areas are listed; balance the session normally."
            else if (share.quota == 1) "Include at least one exercise that directly trains the focus areas (${share.areas.joinToString(", ") { it.name.lowercase() }})."
            else "Focus areas get priority: at least ${share.quota} of the exercises must directly train ${share.areas.joinToString(" / ") { it.name.lowercase() }}" +
                (if (share.areas.size > 1) " (at least one for each)" else "") + ". Keep the rest of the session balanced."

        val profileInfo = """
            User profile:
            - Name: ${user.nickname}
            - Gender: $userGender
            - Age: ${userAge?.let { "$it years" } ?: "not set"}
            - Body weight: ${userBodyWeight?.let { "${it}kg" } ?: "not set"}
            - PT style persona: $ptStyle
            - Experience level: ${profile?.experienceLevel ?: ExperienceLevel.BEGINNER}
            - Goals: ${profile?.goals?.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "general fitness"}
            - Injuries: ${userInjuries.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "none"}
            - Focus areas: ${focusAreasText ?: "none"}
            - Weekly workout days: ${weeklyWorkoutDays ?: "not set"}
            - Preferred workout time: ${preferredWorkoutTime ?: "not set"}
            - Workout split: ${workoutSplit ?: "not set"}
            - Preferred session duration: ${workoutDurationPreference?.let { "$it min" } ?: "not set"}
        """.trimIndent()

        // 체조성 정보 (IMP-11)
        val bodyCompositionInfo = profile?.bodyInfo?.bodyFat?.let { bf ->
            val lbm = (profile.bodyInfo?.weight ?: 70.0) * (1.0 - bf / 100.0)
            """
            Body composition:
            - Body fat: ${bf}%
            - Lean body mass: ${String.format("%.1f", lbm)}kg
            - Weight recommendations are based on lean body mass, not total weight.
            """.trimIndent()
        } ?: ""

        // 연령 보정 정보 (IMP-13)
        val ageInfo = profile?.age?.let { age ->
            if (age >= 30) """
            Age consideration: User is $age years old.
            - Recovery time multiplier: ${RecommendationConstants.getAgeRecoveryMultiplier(age)}x
            - Progression rate: ${(RecommendationConstants.getAgeProgressionMultiplier(age) * 100).toInt()}% of standard
            - Prioritize joint-friendly exercises and longer warm-ups for older users.
            """.trimIndent()
            else ""
        } ?: ""

        // 최근 운동 이력 분석 추가
        val recentWorkouts = workoutSessionRepository.findTop7ByUserOrderByStartTimeDesc(user)

        val workoutHistoryInfo = if (recentWorkouts.isNotEmpty()) {
            val muscleFrequency = analyzeMuscleFrequency(recentWorkouts)
            val daysSinceLastWorkout = if (recentWorkouts.isNotEmpty()) {
                java.time.Duration.between(recentWorkouts.first().startTime, AppTime.utcNow()).toDays()
            } else 7

            """
            Recent workout pattern:
            - Last workout: $daysSinceLastWorkout day(s) ago
            - Sessions this week: ${recentWorkouts.size}
            - Most trained areas: ${muscleFrequency.entries.sortedByDescending { it.value }.take(3).joinToString { "${it.key} (${it.value})" }}
            - Undertrained areas: ${identifyUndertrainedMuscles(muscleFrequency)}
            """.trimIndent()
        } else {
            """
            Recent workout pattern:
            - No recent workout history
            """.trimIndent()
        }

        val equipmentText = equipment?.let { WorkoutLocalization.equipmentName(it, "en") }
            ?: availableEquipment.takeIf { it.isNotEmpty() }
                ?.joinToString(", ") { WorkoutLocalization.equipmentName(it, "en") }
            ?: "Any equipment"
        val muscleText = targetMuscle?.let { WorkoutLocalization.targetDisplayName(it, "en") } ?: "Full Body"

        // 후보 운동 목록 생성
        val candidateExercisesText = if (candidateExercises.isNotEmpty()) {
            """

            Candidate exercise pool:
            Only select exercises from this list. Every `id` below exists in the database.
            ${candidateExercises.mapIndexed { index, ex ->
                val coreLabel = if (ex.isBasicExercise || RecommendationExerciseRanking.isCoreCandidate(ex)) " CORE" else ""
                "  ${index + 1}. [ID: ${ex.id}] ${ex.name}$coreLabel | slug=${ex.slug} | category=${ex.category.name} | pattern=${ex.movementPattern ?: "OTHER"} | muscles=${ex.muscleGroups.joinToString(", ")} | equipment=${ex.equipment?.name ?: "NONE"}"
            }.joinToString("\n")}

            """.trimIndent()
        } else {
            ""
        }

        val styleGuidance = buildPtStyleGuidance(ptStyle)

        // 최근 운동 성과 정보 추가
        val recentAchievements = if (recentWorkouts.isNotEmpty()) {
            """
            Recent performance:
            - Completed sessions this week: ${recentWorkouts.size}
            - Last workout type: ${recentWorkouts.first().workoutType}
            - Current streak: ${calculateStreak(recentWorkouts)} day(s)
            """.trimIndent()
        } else {
            "Recent performance:\n- This will be the user's first tracked workout."
        }

        // 헬스 트레이너 관점 분석 추가
        val weeklyVolume = getWeeklyVolumeMap(user)
        val volumeAnalysis = """

            Weekly volume status (sets per muscle group):
            ${weeklyVolume.entries.sortedByDescending { it.value }.joinToString("\n") { (muscle, sets) ->
                val status = when {
                    sets < 10 -> "under target (recommended: 10-20 sets)"
                    sets > 20 -> "too high (fatigue risk)"
                    else -> "on target"
                }
                "  - $muscle: $sets sets ($status)"
            }}
        """.trimIndent()

        val recentlyWorkedMuscles = getRecentlyWorkedMuscles(user, 48)
        val recoveringMuscles = getRecoveringMuscles(user)
        val recoveryAnalysis = if (recentlyWorkedMuscles.isNotEmpty() || recoveringMuscles.isNotEmpty()) {
            """

            Recovery status:
            ${if (recentlyWorkedMuscles.isNotEmpty()) {
                "  - Worked in the last 48 hours: ${recentlyWorkedMuscles.joinToString(", ") { WorkoutTargetResolver.displayName(it, "en") }} (avoid if possible)"
            } else "  - No recently trained muscle groups"}
            ${if (recoveringMuscles.isNotEmpty()) {
                "  - Still recovering (<80%): ${recoveringMuscles.joinToString(", ") { WorkoutTargetResolver.displayName(it, "en") }} (avoid)"
            } else ""}
            """.trimIndent()
        } else {
            """

            Recovery status:
              - All tracked muscle groups are recovered
            """.trimIndent()
        }

        val balanceWarnings = checkMuscleBalance(user)
        val balanceAnalysis = if (balanceWarnings.isNotEmpty()) {
            """

            Muscle balance warnings:
            ${balanceWarnings.joinToString("\n") { "  $it" }}
            """.trimIndent()
        } else {
            ""
        }

        val plateaus = getAllPlateaus(user)
        val plateauAnalysis = if (plateaus.isNotEmpty()) {
            """

            Plateau watch (no meaningful load change for 3+ weeks):
            ${plateaus.joinToString("\n") { plateau ->
                "  - ${plateau.exercise.name}: plateau for ${plateau.weeks} week(s) at ${plateau.currentWeight}kg\n    -> ${plateau.recommendation}"
            }}
            """.trimIndent()
        } else {
            ""
        }

        val periodizationPhase = WorkoutPromptPhase.resolve(recentWorkouts.map { it.startTime }, AppTime.utcNow())
        val periodizationNote = WorkoutPromptPhase.note(periodizationPhase)
        val currentPhaseGuide = WorkoutPromptPhase.guide(periodizationPhase)

        // 응답 스키마에서 coaching_message·workout_focus·progression_note 를 뺐다(2026-11-05) — ai_insights 의
        // 이유·핵심·다음 단계와 같은 내용이라 채팅 기록·운동 화면에 같은 설명이 두 번씩 나갔고, 모델 시간은 출력 길이에 비례한다
        // (gemini-3.8-flash 실측: 출력 약 760 → 530토큰, 8초 → 6초. 11-03 신규 사용자는 이 버튼에서 16초를 기다렸다).
        // 파서는 세 필드가 없으면 null 로 두고, 앱은 ai_insights 를 보여 준다.
        return """
            Build a personalized workout program and respond with JSON only.

            $profileInfo
            $bodyCompositionInfo
            $ageInfo
            $workoutHistoryInfo
            $recentAchievements
            $volumeAnalysis
            $recoveryAnalysis
            $balanceAnalysis
            $plateauAnalysis

            $styleGuidance

            Training request:
            - Duration: $workoutDuration minutes
            - Equipment preference: $equipmentText
            - Target focus: $muscleText
            - Difficulty code: $targetDifficulty
            - Response language: $responseLanguage
            - Current periodization phase: $periodizationPhase$periodizationNote

            $candidateExercisesText

            Training prescription guide by exercise type (server calculates exact values, follow for structural consistency):
            - Primary compounds (squat, deadlift, bench press, overhead press): 4-5 sets, 1-8 reps, 180-300s rest
            - Secondary compounds (rows, lunges, incline press, pullups, dips): 3-4 sets, 3-12 reps, 90-180s rest
            - Isolation (curls, raises, extensions, pushdowns, flyes): 2-3 sets, 8-20 reps, 45-90s rest
            - Core/stability (planks, crunches, leg raises): 2-3 sets, time-based or 12-20 reps, 30-60s rest
            - Olympic lifts (clean, snatch): 3-6 sets, 1-3 reps, 180-300s rest
            Current phase: $periodizationPhase
            $currentPhaseGuide

            Hard rules:
            1. Avoid muscle groups trained in the last 48 hours or still marked as recovering below 80%.
            2. Avoid muscle groups already above 20 weekly sets when possible.
            3. Prefer muscle groups at or below 10 weekly sets.
            4. If there is an imbalance warning, bias the plan toward the undertrained side.
            5. If an exercise is plateaued, prefer a variation before repeating the exact same pattern.
            6. Order exercises from large muscle groups to small, and compound to isolation.
            7. At least 70% of the selected exercises should be CORE exercises when available.
            8. All exercise IDs must come from the provided candidate list.
            9. $focusRule
            10. Keep phase names and periodization jargon (accumulation, intensification, realization, deload) out of workout_name; describe the session in plain words.

            Respond with this JSON schema only:
            {
              "workout_name": "Human-readable workout name in $responseLanguage",
              "target_muscles": ["Human-readable target muscles in $responseLanguage"],
              "equipment": ["Human-readable equipment labels in $responseLanguage"],
              "exercises": [
                {
                  "id": 123,
                  "sets": 3,
                  "reps": "8-12",
                  "rest_seconds": 90,
                  "order": 1
                }
              ],
              "estimated_calories": 250,
              "difficulty": "beginner|intermediate|advanced",
              "tips": ["2 short actionable tips (one sentence each) in $responseLanguage and in the $ptStyle persona"],
              "ai_insights": {
                "workout_rationale": "Required. One or two sentences on why this exercise selection fits the user, in $responseLanguage",
                "key_point": "Required. One sentence: the single most important focus point today, in $responseLanguage",
                "next_step": "Required. One or two sentences: a concrete next-step progression target, in $responseLanguage"
              }
            }

            Additional constraints:
            1. Every exercise id in `exercises` must come from the provided list.
            2. Do not output any exercise ID that is not in the candidate pool.
            3. Keep the plan aligned with the requested duration (${workoutDuration} minutes; the server fits sets and rest to it):
               - 20 minutes: 3-4 exercises
               - 30 minutes: 4-5 exercises
               - 45 minutes: 5-6 exercises
               - 60 minutes: 6-7 exercises
               - 75 minutes: 7-8 exercises
               - 90 minutes or more: 8-10 exercises
            4. Do not duplicate exercise IDs.
            5. Keep all human-readable fields in $responseLanguage.
            6. `difficulty` must be one of `beginner`, `intermediate`, `advanced`.
            7. Do not include the user's name or day number in `workout_name`.
            8. Make the plan genuinely personalized to the user's current state and recent training pattern.
            9. Fill all three `ai_insights` fields.
            10. Output JSON only, with no markdown fences and no extra text.
        """.trimIndent()
    }

    private fun buildPtStyleGuidance(
        ptStyle: com.richjun.liftupai.domain.user.entity.PTStyle
    ): String {
        return when (ptStyle) {
            com.richjun.liftupai.domain.user.entity.PTStyle.SPARTAN -> """
                Coaching persona:
                - Intense, demanding, high-accountability tone.
                - Push the user with short, forceful motivation.
                - Favor hard but realistic workloads.
            """.trimIndent()

            com.richjun.liftupai.domain.user.entity.PTStyle.BURNOUT -> """
                Coaching persona:
                - Sarcastic and blunt, but still useful.
                - Challenge excuses directly.
                - Mix realism with dry humor.
            """.trimIndent()

            com.richjun.liftupai.domain.user.entity.PTStyle.GAME_MASTER -> """
                Coaching persona:
                - Frame the workout like an RPG quest.
                - Use level-up, quest, boss-fight, and stat-growth language.
                - Keep it playful and structured.
            """.trimIndent()

            com.richjun.liftupai.domain.user.entity.PTStyle.INFLUENCER -> """
                Coaching persona:
                - Trendy, aesthetic, polished, and energetic.
                - Use body-line, posture, and studio-style wording.
                - Make the advice feel social-media ready.
            """.trimIndent()

            com.richjun.liftupai.domain.user.entity.PTStyle.HIP_HOP -> """
                Coaching persona:
                - Rhythmic, swagger-heavy, performance-driven.
                - Use confident lines and momentum-driven language.
            """.trimIndent()

            com.richjun.liftupai.domain.user.entity.PTStyle.RETIRED_TEACHER -> """
                Coaching persona:
                - Old-school PE teacher energy.
                - Slightly stern, story-driven, and disciplined.
            """.trimIndent()

            com.richjun.liftupai.domain.user.entity.PTStyle.OFFICE_MASTER -> """
                Coaching persona:
                - Understands office-life fatigue and social eating.
                - Practical, empathetic, and realistic for busy schedules.
            """.trimIndent()

            com.richjun.liftupai.domain.user.entity.PTStyle.LA_KOREAN -> """
                Coaching persona:
                - High-energy Korean-American trainer vibe.
                - Casual, mixed-culture gym voice with confident delivery.
            """.trimIndent()

            com.richjun.liftupai.domain.user.entity.PTStyle.BUSAN_VETERAN -> """
                Coaching persona:
                - Rough veteran-athlete tone.
                - Direct, no-nonsense, but performance-focused.
            """.trimIndent()

            com.richjun.liftupai.domain.user.entity.PTStyle.SOLDIER -> """
                Coaching persona:
                - Earnest, disciplined, slightly awkward junior soldier energy.
                - Motivated, structured, and very sincere.
            """.trimIndent()

            else -> """
                Coaching persona:
                - Professional, clear, and supportive.
                - Prioritize precision, safety, and practical coaching.
            """.trimIndent()
        }
    }

    private fun parseAIWorkoutResponse(
        user: com.richjun.liftupai.domain.auth.entity.User,
        aiResponse: String,
        duration: Int?,
        equipment: String?,
        targetMuscle: String?,
        locale: String,
        injuries: Set<String> = emptySet(),
        availableEquipment: Set<String> = emptySet(),
        suitable: (Exercise) -> Boolean = { true },
        topUpPool: List<Exercise> = emptyList(),
        ctx: UserTrainingContextResolver.Context = UserTrainingContextResolver.Context.EMPTY,
        /** 첫 세션이면 [com.richjun.liftupai.domain.workout.service.FirstSessionRule.MAX_EXERCISES] — 정렬(큰 복합 먼저) 뒤 앞에서 자른다 */
        maxExercises: Int? = null,
        /** 표시 난이도 키(요청 또는 사용자 수준). 없으면 AI 값 */
        displayDifficulty: String? = null,
    ): AIWorkoutDetail {
        // 응답의 duration·목표 종목 수·시간 맞춤이 모두 같은 값을 쓴다 (요청 → 저장된 세션 시간 → 45분)
        val workoutDuration = duration ?: ctx.sessionMinutesOrDefault()
        val focus = ctx.focusAreas
        return try {
            val cleanedResponse = aiResponse
                .replace("```json", "")
                .replace("```", "")
                .trim()

            val jsonResponse = objectMapper.readValue<Map<String, Any>>(cleanedResponse)
            val aiExercisesList = jsonResponse["exercises"] as? List<Map<String, Any>> ?: emptyList()
            val estimatedCalories = (jsonResponse["estimated_calories"] as? Number)?.toInt() ?: calculateCalories(workoutDuration)
            val difficulty = localizeDifficulty(displayDifficulty ?: jsonResponse["difficulty"] as? String, locale)

            val tips = (jsonResponse["tips"] as? List<String>) ?: emptyList()
            val progressionNote = jsonResponse["progression_note"] as? String
            val coachingMessage = jsonResponse["coaching_message"] as? String
            val workoutFocus = jsonResponse["workout_focus"] as? String

            val exerciseIds = aiExercisesList.mapNotNull { exerciseMap ->
                extractExerciseId(exerciseMap["id"])
            }.distinct()
            val loadedById = exerciseIds.associateWith { id ->
                exerciseRepository.findById(id).orElse(null)
            }.filterValues { it != null }.mapValues { it.value!! }
            // AI 가 후보 밖 id 를 골라도 부상 부위 운동은 여기서 최종 차단한다
            val injurySafeById = dropInjuryRestricted(loadedById, injuries)
                .filterValues { it.recommendationTier != com.richjun.liftupai.domain.workout.entity.RecommendationTier.SPECIALIZED || it.isPlanEligible }
            // 보유 장비로 못 하는 운동도 차단하고, 빠진 만큼 같은 부위의 가능한 운동으로 채운다
            // (2026-09-16 운영: 덤벨만 있는 사용자에게 바벨 벤치·케이블 풀다운·어시스트 풀업이 그대로 나갔다)
            val (equipmentSafeById, replacements) = replaceEquipmentMismatch(injurySafeById, availableEquipment, injuries, recoveringMuscles(user), suitable)
            // AI 가 목표 개수보다 적게(흔히 3종목 중 2개가 코어) 고르면 이미 안전 필터를 통과한 후보에서 코어가 아닌 종목으로 채운다.
            // 골든셋 2026-09-28: 75분 요청에 3종목(플랭크 2개) → 세트를 5로 늘려도 33분 분량이었다.
            val target = targetExerciseCount(workoutDuration)
            // 집중 부위(굵은 팔·힙업 …) 몫: 오늘 목표가 허락하면 종목의 약 1/3, 아니면 하나 — 모자라면 안전 필터를 통과한 후보에서 채운다 (F09 → 11-22)
            val share = focusShare(focus, targetMuscle, maxExercises ?: target)
            val focusPicks = ensureFocusPicks(equipmentSafeById, topUpPool, share, availableEquipment, suitable, targetMuscle)
            val withFocus = equipmentSafeById + focusPicks.associateBy { it.id }
            val firstPass = topUpPicks(withFocus, topUpPool, target, availableEquipment, suitable, focus)
            // 벡터 후보가 작으면(부상·맨몸 사용자) 추천 가능 종목 전체에서 더 채운다 — 부상 필터 통과분만
            val topUps = if (withFocus.size + firstPass.size >= target) firstPass else {
                val wider = listOf(ExerciseCategory.LEGS, ExerciseCategory.BACK, ExerciseCategory.CHEST, ExerciseCategory.SHOULDERS, ExerciseCategory.ARMS)
                    .flatMap { cat -> try { exerciseRepository.findPlanEligibleByCategoryOrderByPopularity(cat).take(15) } catch (e: Exception) { emptyList() } }
                    .let { if (injuries.isEmpty()) it else injuryFilterService.filterExercises(it, injuries) }
                firstPass + topUpPicks(withFocus + firstPass.associateBy { it.id }, wider, target, availableEquipment, suitable, focus)
            }
            val exerciseById = withFocus + topUps.associateBy { it.id }
            val exercisesList = aiExercisesList + (replacements + focusPicks + topUps).map { mapOf<String, Any>("id" to it.id, "sets" to 3) }
            val translations = translationMap(exerciseById.values, locale)
            val usedExerciseIds = mutableSetOf<Long>()
            val minRestById = mutableMapOf<String, Int>()
            val maxSetsById = mutableMapOf<String, Int>()

            val exercises = exercisesList.mapIndexedNotNull { index, exerciseMap ->
                val exerciseId = extractExerciseId(exerciseMap["id"])

                if (exerciseId == null) {
                    println("Skipping exercise #${index + 1}: invalid or missing id (${exerciseMap["id"]})")
                    return@mapIndexedNotNull null
                }

                val matchedExercise = exerciseById[exerciseId]
                if (matchedExercise == null) {
                    println("Skipping exercise id $exerciseId: not found in DB or restricted by injury")
                    return@mapIndexedNotNull null
                }

                println("Matched exercise #${index + 1}: ${matchedExercise.name} (id: $exerciseId)")

                if (exerciseId in usedExerciseIds) {
                    println("Skipping duplicate exercise id $exerciseId (${matchedExercise.name})")
                    return@mapIndexedNotNull null
                }

                usedExerciseIds.add(exerciseId)

                // PT 시스템으로 세트/렙/무게/휴식 전부 계산
                val ptRec = try {
                    ptRecommendationEngine.calculateFullPTRecommendation(user, matchedExercise)
                } catch (e: Exception) {
                    null
                }

                val suggestedWeight = if (isWeightlessExercise(matchedExercise)) null else {
                    ptRec?.weight
                        ?: try { ptRecommendationEngine.calculateSuggestedWeight(user, matchedExercise) }
                        catch (e: Exception) { calculateWeightByExerciseName(user, matchedExercise.name) }
                }

                // AI 제안값 추출
                val aiSets = (exerciseMap["sets"] as? Number)?.toInt()
                val aiReps = exerciseMap["reps"] as? String
                val aiRest = (exerciseMap["rest_seconds"] as? Number)?.toInt()

                // PT 기준값
                val ptSets = ptRec?.sets ?: 3
                val ptReps = ptRec?.reps ?: "10-12"
                val ptRest = ptRec?.restSeconds ?: 60

                // 하이브리드: AI 값이 PT 허용 범위 내면 AI 값 존중, 범위 밖이면 PT 값으로 보정
                val finalSets = if (aiSets != null && aiSets in (ptSets - 1)..(ptSets + 1)) aiSets else ptSets
                // PT 엔진 반복수에는 목표별 창(근력 4-8·지구력 12-20 등)이 이미 적용돼 있다. AI 값은 ±3 이면 받아 주던 탓에
                // 근력 목표 보조 종목이 10-12회로 나갔다(골든셋 2026-09-28) — PT 값을 쓴다. AI 값은 PT 값이 없을 때만.
                val finalReps = if (ptRec != null) ptReps else mergeReps(aiReps, ptReps)
                val aiRestOk = if (aiRest != null && aiRest in (ptRest - 30)..(ptRest + 30)) aiRest else ptRest
                // 초보·노비스는 복합 8회 이상·주력(바벨) 복합 3세트 이하, 연령·수준 세트 상한 — PT 값이 있어도 AI 값이 끼면 다시 걸 맞춘다
                val compound = RecoRules.isCompound(matchedExercise)
                var rxSets = finalSets
                var rxReps = finalReps
                var rxRest = aiRestOk
                if (ctx.level != null && RecoRules.isBeginnerBand(ctx.level)) {
                    parseRepRange(rxReps)?.takeIf { !rxReps.contains("s") && rxReps != "time-based" }?.let { (lo, hi) ->
                        val rx = RecoRules.beginnerRx(matchedExercise, RecoRules.Rx(rxSets, lo, hi, rxRest), compound)
                        rxSets = rx.sets; rxRest = rx.restSeconds
                        rxReps = if (rx.minReps == rx.maxReps) "${rx.minReps}" else "${rx.minReps}-${rx.maxReps}"
                    }
                }
                val setCap = RecoRules.maxSetsFor(matchedExercise, ctx.level, ctx.age, compound, workoutDuration)
                rxSets = rxSets.coerceAtMost(setCap).coerceAtLeast(1)
                maxSetsById[matchedExercise.id.toString()] = setCap
                minRestById[matchedExercise.id.toString()] = (ptRec?.minRestSeconds ?: minOf(rxRest, 45)).coerceAtMost(rxRest)

                AIExerciseDetail(
                    exerciseId = matchedExercise.id.toString(),
                    name = localizedExerciseName(matchedExercise, locale, translations),
                    sets = rxSets,
                    reps = rxReps,
                    rest = rxRest,
                    order = (exerciseMap["order"] as? Number)?.toInt() ?: (index + 1),
                    suggestedWeight = suggestedWeight,
                    targetMuscles = getExerciseTargetMuscles(matchedExercise, locale),
                    equipmentNeeded = localizeEquipment(matchedExercise.equipment?.name, locale).ifBlank { null },
                    difficultyLevel = difficulty
                )
            }.let { exerciseList ->
                // 서버 사이드 운동 순서 강제: 복합 → 고립(코어·유산소는 마지막), 복합 안에서는 대표(ESSENTIAL) 운동 → 집중 부위 → 대근육 순.
                // 예전엔 카테고리만 봐서 대표 복합운동이 아닌 운동이 첫 종목으로 나가고 집중 부위는 순서에 반영되지 않았다(F09).
                val categoryPriority = mapOf(
                    "LEGS" to 0, "BACK" to 1, "CHEST" to 2,
                    "SHOULDERS" to 3, "ARMS" to 4, "CORE" to 5, "CARDIO" to 6
                )
                fun exOf(detail: AIExerciseDetail) = exerciseById[detail.exerciseId.toLongOrNull() ?: 0]
                exerciseList.sortedWith(
                    compareBy<AIExerciseDetail> { detail ->
                        val ex = exOf(detail)
                        if (ex?.category == ExerciseCategory.CORE || ex?.category == ExerciseCategory.CARDIO) 1 else 0
                    }.thenBy { detail ->
                        val ex = exOf(detail)
                        if (ex != null && RecoRules.isCompound(ex)) 0 else 1
                    }.thenBy { detail ->
                        if (exOf(detail)?.recommendationTier == RecommendationTier.ESSENTIAL) 0 else 1
                    }.thenBy { detail ->
                        val ex = exOf(detail)
                        if (ex != null && focus.any { it.hits(ex) }) 0 else 1
                    }.thenBy { detail ->
                        categoryPriority[exOf(detail)?.category?.name] ?: 99
                    }.thenByDescending { detail -> exOf(detail)?.popularity ?: 0 }
                ).mapIndexed { idx, ex -> ex.copy(order = idx + 1) }
            }.let { sorted -> if (maxExercises != null) takeKeepingFocus(sorted, maxExercises, share.areas) { exerciseById[it.exerciseId.toLongOrNull() ?: 0L] } else sorted }

            // AI 가 3~5종목을 고르면 세트 수로 시간을 채운다(fitToDuration). 예전 하한(30분 5·45분 6·그 이상 7종목)은
            // 정상적인 AI 선택을 버리고 규칙 폴백으로 보냈다 — 골든셋 2026-09-28 맞춤 추천 60건 중 38건.
            val minExercises = 3

            if (exercises.size < minExercises) {
                println("AI returned too few exercises (${exercises.size} < $minExercises); using fallback")
                throw IllegalStateException("AI returned insufficient exercises: ${exercises.size} < $minExercises")
            }

            val fittedExercises = fitToDuration(exercises, minRestById, workoutDuration, maxSetsById, exerciseById, share.areas.ifEmpty { focus }, focusKeep = share.quota)
            println("AI workout recommendation completed with ${exercises.size} exercises (${fittedExercises.size} after fitting ${workoutDuration}min)")

            val workoutName = (jsonResponse["workout_name"] as? String)
                ?.takeIf { it.isNotBlank() }
                ?: generateWorkoutName(duration, targetMuscle, locale)
            val musclesList = ((jsonResponse["target_muscles"] as? List<String>) ?: emptyList())
                .map { localizeTargetLabel(it, locale) }
                .filter { it.isNotBlank() }
                .distinct()
                .ifEmpty {
                    exercises.flatMap { it.targetMuscles }.distinct().ifEmpty {
                        getTargetMuscles(targetMuscle, locale)
                    }
                }
            val equipmentList = ((jsonResponse["equipment"] as? List<String>) ?: emptyList())
                .map { localizeEquipment(it, locale) }
                .filter { it.isNotBlank() }
                .distinct()
                .ifEmpty {
                    exercises.mapNotNull { it.equipmentNeeded }.distinct()
                }

            AIWorkoutDetail(
                workoutId = "ai_${System.currentTimeMillis()}",
                name = workoutName,
                duration = workoutDuration,
                difficulty = difficulty,
                exercises = fittedExercises,
                estimatedCalories = estimatedCalories,
                targetMuscles = musclesList,
                equipment = equipmentList,
                tips = tips,
                progressionNote = progressionNote,
                coachingMessage = coachingMessage,  // AI가 생성한 메시지 사용
                workoutFocus = workoutFocus
            )

        } catch (e: Exception) {
            println("Failed to parse AI response: ${e.message}")
            generateFallbackRecommendation(user, workoutDuration, equipment, targetMuscle, locale, ctx, displayDifficulty)
        }
    }

    private fun findMatchingExerciseByName(exerciseName: String): Exercise? {
        // 1. ExerciseNameNormalizer를 사용한 정규화
        val normalizedName = exerciseNameNormalizer.normalize(exerciseName)

        // 2. 정확한 이름 매칭 (정규화된 이름으로)
        exerciseRepository.findByNameIgnoreCase(normalizedName)?.let {
            println("Exercise match succeeded (exact): AI='$exerciseName' -> DB='${it.name}'")
            return it
        }

        // 3. Repository의 정규화 쿼리 사용
        exerciseRepository.findByNormalizedName(normalizedName).firstOrNull()?.let {
            println("Exercise match succeeded (normalized query): AI='$exerciseName' -> DB='${it.name}'")
            return it
        }

        // 4. 변형 생성 및 검색
        val variations = exerciseNameNormalizer.generateVariations(exerciseName)
        exerciseRepository.findByNameIn(variations.map { variation -> variation.lowercase() }).firstOrNull()?.let {
            println("Exercise match succeeded (variation): AI='$exerciseName' -> DB='${it.name}'")
            return it
        }

        // 5. 정확한/압축 이름 매칭
        exerciseRepository.findByExactOrCompactName(normalizedName).firstOrNull()?.let {
            println("Exercise match succeeded (exact/compact): AI='$exerciseName' -> DB='${it.name}'")
            return it
        }

        // 6. 부분 매칭 시도 (폴백)
        val exercises = exerciseRepository.findAll()

        // 양방향 부분 매칭
        exercises.find { exercise ->
            normalizedName.contains(exerciseNameNormalizer.normalize(exercise.name), ignoreCase = true) ||
            exerciseNameNormalizer.normalize(exercise.name).contains(normalizedName, ignoreCase = true)
        }?.let { foundExercise ->
            println("Exercise match succeeded (partial): AI='$exerciseName' -> DB='${foundExercise.name}'")
            return foundExercise
        }

        // 7. 핵심 키워드 매칭
        val keywords = extractKeywords(normalizedName)
        if (keywords.isNotEmpty()) {
            exercises.find { exercise ->
                val normalizedDbName = exerciseNameNormalizer.normalize(exercise.name)
                keywords.any { keyword ->
                    normalizedDbName.contains(keyword, ignoreCase = true)
                }
            }?.let { foundExercise ->
                println("Exercise match succeeded (keyword): AI='$exerciseName' -> DB='${foundExercise.name}'")
                return foundExercise
            }
        }

        // 8. 최종 실패 로깅
        println("Exercise match failed: AI='$exerciseName' (normalized='$normalizedName') not found in DB")
        return null
    }

    private fun extractKeywords(exerciseName: String): List<String> {
        return exerciseNameNormalizer.extractCoreKeywords(exerciseName)
    }

    private fun calculateWeightByExerciseName(user: com.richjun.liftupai.domain.auth.entity.User, exerciseName: String): Double? {
        // 운동명만으로는 정확한 무게 계산이 어려우므로 null 반환
        // 실제 DB에 있는 운동을 찾아서 계산하는 것이 정확함
        return null
    }

    private fun extractExerciseId(idValue: Any?): Long? {
        return when (idValue) {
            is Number -> idValue.toLong()
            is String -> idValue.toLongOrNull()
            else -> null
        }
    }

    private fun getExerciseTargetMuscles(exercise: Exercise, locale: String): List<String> {
        val muscles = exercise.muscleGroups
            .map { muscleGroup -> WorkoutTargetResolver.displayName(muscleGroup, locale) }
            .distinct()

        if (muscles.isNotEmpty()) {
            return muscles
        }

        val fallbackFocus = WorkoutTargetResolver.focusForCategory(exercise.category) ?: WorkoutFocus.FULL_BODY
        return listOf(WorkoutTargetResolver.displayName(fallbackFocus, locale))
    }

    private fun localizeTargetLabel(rawTarget: String, locale: String): String {
        return WorkoutLocalization.targetDisplayName(rawTarget, locale)
    }

    private fun localizeDifficulty(rawDifficulty: String?, locale: String): String {
        return WorkoutLocalization.difficultyDisplayName(rawDifficulty, locale)
    }

    /** 사용자 수준 → 표시 난이도 키. 퀵 추천(WorkoutRecommendationServiceV2)과 같은 표 */
    internal fun difficultyKeyForLevel(level: ExperienceLevel?): String? = when (level) {
        ExperienceLevel.BEGINNER, ExperienceLevel.NOVICE -> "beginner"
        ExperienceLevel.INTERMEDIATE -> "intermediate"
        ExperienceLevel.ADVANCED, ExperienceLevel.EXPERT -> "advanced"
        null -> null
    }

    private fun generateFallbackRecommendation(
        user: com.richjun.liftupai.domain.auth.entity.User,
        duration: Int?,
        equipment: String?,
        targetMuscle: String?,
        locale: String,
        ctx: UserTrainingContextResolver.Context? = null,
        displayDifficulty: String? = null,
    ): AIWorkoutDetail {
        val workoutDuration = duration ?: ctx?.sessionMinutesOrDefault() ?: UserTrainingContextResolver.DEFAULT_SESSION_MINUTES
        val exercises = getDefaultExercises(user, equipment, targetMuscle, workoutDuration, locale, ctx)

        return AIWorkoutDetail(
            workoutId = "fallback_${System.currentTimeMillis()}",
            name = generateWorkoutName(workoutDuration, targetMuscle, locale),
            duration = workoutDuration,
            difficulty = localizeDifficulty(displayDifficulty, locale),
            exercises = exercises,
            estimatedCalories = calculateCalories(workoutDuration),
            targetMuscles = getTargetMuscles(targetMuscle, locale),
            equipment = listOfNotNull(localizeEquipment(equipment, locale).ifBlank { null })
            // AI가 생성하지 못한 경우 null로 처리
        )
    }

    private fun getDefaultExercises(
        user: com.richjun.liftupai.domain.auth.entity.User,
        equipment: String?,
        targetMuscle: String?,
        duration: Int,
        locale: String,
        passedCtx: UserTrainingContextResolver.Context? = null,
    ): List<AIExerciseDetail> {
        // 폴백도 본 경로와 같은 목표 종목 수 표(세션 시간)와 같은 해석기(부상 ∪ 장비 · 수준 · 나이 · 집중 부위)를 쓴다
        val exerciseCount = if (duration <= 20) 3 else targetExerciseCount(duration)

        val fbSettings = userSettingsRepository.findByUser_Id(user.id).orElse(null)
        val fbProfile = userProfileRepository.findByUser_Id(user.id).orElse(null)
        val fbCtx = passedCtx ?: UserTrainingContextResolver.of(fbSettings, fbProfile)
        val fallbackInjuries = fbCtx.injuries
        val fallbackEquipment = fbCtx.equipment
        val allExercises = fallbackCandidates(targetMuscle, equipment)
            .ifEmpty {
                exerciseRepository.findAll()
                    .sortedWith(RecommendationExerciseRanking.displayOrderComparator())
            }
            .let { if (fallbackInjuries.isEmpty()) it else injuryFilterService.filterExercises(it, fallbackInjuries) }
            .let { list -> list.filter(fbCtx.suitability()).ifEmpty { list } }
            // 폴백도 보유 장비를 지킨다 — AI 경로가 실패했다고 바벨을 덤벨 사용자에게 주면 안 된다
            .let { list ->
                if (fallbackEquipment.isEmpty()) list else list.filter { equipmentUsable(it, fallbackEquipment) }.ifEmpty {
                    log.warn("[AI-RECO] fallback: no candidate matches equipment {} for user {} — using bodyweight-only", fallbackEquipment, user.id)
                    list.filter { it.equipment?.name == "BODYWEIGHT" }.ifEmpty { list }
                }
            }
        val selectedExercises = mutableListOf<Exercise>()

        // 집중 부위 운동이 있으면 앞으로(같은 부위가 연달아 나오지 않게 카테고리 제한은 아래에서 그대로 지킨다)
        val fbFocus = fbCtx.focusAreas
        val ordered = if (fbFocus.isEmpty()) allExercises
            else allExercises.sortedBy { ex -> if (fbFocus.any { it.hits(ex) }) 0 else 1 }

        // 카테고리별로 하나씩만 선택하여 다양성 확보
        for (exercise in ordered) {
            if (selectedExercises.size >= exerciseCount) break

            // 같은 카테고리에서 2개 이상 선택하지 않도록 제한
            val categoryCount = selectedExercises.count { it.category == exercise.category }
            if (categoryCount < 2) {
                selectedExercises.add(exercise)
            }
        }

        // 부족한 경우 추가 선택
        if (selectedExercises.size < exerciseCount) {
            val remaining = allExercises.filter { it !in selectedExercises }
            selectedExercises.addAll(remaining.take(exerciseCount - selectedExercises.size))
        }

        val translations = translationMap(selectedExercises, locale)
        val minRestById = mutableMapOf<String, Int>()
        val maxSetsById = mutableMapOf<String, Int>()
        val byIdFb = selectedExercises.associateBy { it.id }
        val prescribed = selectedExercises.take(exerciseCount).mapIndexed { index, exercise ->
            val ptRec = try {
                ptRecommendationEngine.calculateFullPTRecommendation(user, exercise)
            } catch (e: Exception) { null }
            minRestById[exercise.id.toString()] = ptRec?.minRestSeconds ?: 45
            maxSetsById[exercise.id.toString()] = RecoRules.maxSetsFor(exercise, fbCtx.level, fbCtx.age, sessionMinutes = duration)

            AIExerciseDetail(
                exerciseId = exercise.id.toString(),
                name = localizedExerciseName(exercise, locale, translations),
                sets = (ptRec?.sets ?: 3).coerceAtMost(RecoRules.maxSetsFor(exercise, fbCtx.level, fbCtx.age, sessionMinutes = duration)),
                reps = ptRec?.reps ?: "10-12",
                rest = ptRec?.restSeconds ?: 60,
                order = index + 1,
                suggestedWeight = if (isWeightlessExercise(exercise)) null else ptRec?.weight,
                targetMuscles = getExerciseTargetMuscles(exercise, locale),
                equipmentNeeded = localizeEquipment(exercise.equipment?.name, locale).ifBlank { null },
                difficultyLevel = localizeDifficulty(null, locale)
            )
        }
        return fitToDuration(prescribed, minRestById, duration, maxSetsById, byIdFb, fbFocus)
    }

    /** 추천 목표 부위 → AI 후보를 보탤 카테고리 */
    internal fun categoriesForTarget(target: String?): List<ExerciseCategory> = when (target?.lowercase()) {
        "chest", "push" -> listOf(ExerciseCategory.CHEST, ExerciseCategory.SHOULDERS, ExerciseCategory.ARMS)
        "back", "pull" -> listOf(ExerciseCategory.BACK, ExerciseCategory.ARMS)
        "legs", "lower" -> listOf(ExerciseCategory.LEGS, ExerciseCategory.CORE)
        "upper" -> listOf(ExerciseCategory.CHEST, ExerciseCategory.BACK, ExerciseCategory.SHOULDERS, ExerciseCategory.ARMS)
        "shoulders" -> listOf(ExerciseCategory.SHOULDERS, ExerciseCategory.ARMS)
        "arms" -> listOf(ExerciseCategory.ARMS, ExerciseCategory.SHOULDERS)
        "core" -> listOf(ExerciseCategory.CORE)
        else -> listOf(ExerciseCategory.LEGS, ExerciseCategory.CHEST, ExerciseCategory.BACK, ExerciseCategory.SHOULDERS, ExerciseCategory.CORE)
    }

    /** 세션 시간별 목표 종목 수 — 기본 추천(WorkoutRecommendationServiceV2)과 같은 표. 90분 이상은 9~10종목(예전 상한 8은 120분을 절반밖에 못 채웠다). */
    internal fun targetExerciseCount(durationMinutes: Int): Int = when {
        durationMinutes <= 30 -> 4
        durationMinutes <= 45 -> 5
        durationMinutes <= 60 -> 6
        durationMinutes <= 75 -> 7
        durationMinutes <= 90 -> 8
        durationMinutes <= 105 -> 9
        else -> 10
    }

    /** 이미 고른 종목이 target 보다 적으면 후보 풀에서 코어가 아닌, 아직 안 쓴 카테고리부터 채운다. 집중 부위 운동이 있으면 먼저. */
    internal fun topUpPicks(
        chosen: Map<Long, Exercise>,
        pool: List<Exercise>,
        target: Int,
        availableEquipment: Set<String>,
        suitable: (Exercise) -> Boolean,
        focus: List<FocusArea> = emptyList(),
    ): List<Exercise> {
        val need = target - chosen.size
        if (need <= 0 || pool.isEmpty()) return emptyList()
        val available = normalizeAvailableEquipment(availableEquipment)
        val usedNames = chosen.values.map { it.name.trim().lowercase() }.toMutableSet()
        val usedCategories = chosen.values.map { it.category }.toMutableList()
        val candidates = pool.filter { c ->
            c.id !in chosen.keys && c.name.trim().lowercase() !in usedNames && c.category != ExerciseCategory.CORE &&
                c.category != ExerciseCategory.CARDIO && equipmentUsable(c, available) && suitable(c)
        }.distinctBy { it.id }
        val out = mutableListOf<Exercise>()
        // 덜 쓴 카테고리 우선, 같으면 집중 부위 우선, 그다음 후보 순서(벡터 유사도순)
        repeat(need) {
            val pick = candidates.filter { it !in out }
                .minWithOrNull(compareBy<Exercise>({ c -> usedCategories.count { it == c.category } }, { c -> if (focus.any { it.hits(c) }) 0 else 1 }))
                ?: return out
            out += pick; usedCategories += pick.category; usedNames += pick.name.trim().lowercase()
        }
        return out
    }

    /**
     * 첫 세션처럼 종목 수를 자를 때 집중 부위마다 하나는 남긴다 — 정렬(복합 먼저)대로 자르면 팔 고립 종목이 늘 잘렸다(11-22).
     * 빠진 부위가 있으면 잘린 쪽에서 그 부위 종목을 가져오고, 남은 쪽 뒤에서 집중 아닌 종목(없으면 같은 부위가 2개 이상인 종목)과 바꾼다.
     */
    internal fun takeKeepingFocus(sorted: List<AIExerciseDetail>, n: Int, areas: List<FocusArea>, exOf: (AIExerciseDetail) -> Exercise?): List<AIExerciseDetail> {
        if (sorted.size <= n || areas.isEmpty()) return sorted.take(n)
        val head = sorted.take(n).toMutableList()
        fun hits(d: AIExerciseDetail, a: FocusArea) = exOf(d)?.let { a.hits(it) } == true
        for (area in areas) {
            if (head.any { hits(it, area) }) continue
            val add = sorted.drop(n).firstOrNull { d -> hits(d, area) && d !in head } ?: continue
            val idx = head.indices.reversed().firstOrNull { i -> areas.none { hits(head[i], it) } }
                ?: head.indices.reversed().firstOrNull { i -> areas.filter { hits(head[i], it) }.all { a -> head.count { hits(it, a) } > 1 } }
                ?: continue
            head[idx] = add
        }
        return head.sortedBy { sorted.indexOf(it) }.mapIndexed { i, d -> d.copy(order = i + 1) }
    }

    /** 오늘 집중 부위 몫: 허락된 부위와 최소 종목 수 */
    internal data class FocusShare(val areas: List<FocusArea>, val quota: Int)

    /**
     * 집중 부위 몫(11-22): 오늘 목표(전신·하체 날의 글루트, 상체·밀기·당기기 날의 팔 …)가 그 부위를 허락하면
     * 종목 수의 35%(반올림, 허락된 부위 수 이상, 종목 수 − 1 이하), 허락하지 않으면 예전처럼 하나.
     * 예: 30분 4종목 → 1, 45~75분 5~7종목 → 2, 90분 8종목 → 3. 실측: 60분 글루트 집중 사용자에게 글루트 1종목(complex_r4 심사).
     */
    internal fun focusShare(focus: List<FocusArea>, targetMuscle: String?, exerciseCount: Int): FocusShare {
        if (focus.isEmpty() || exerciseCount <= 0) return FocusShare(emptyList(), 0)
        val today = WorkoutTargetResolver.resolveFocus(targetMuscle) ?: WorkoutFocus.FULL_BODY
        val allowed = focus.filter { allowsFocus(it, today) }
        if (allowed.isEmpty()) return FocusShare(focus, 1)
        val quota = maxOf(allowed.size, kotlin.math.round(exerciseCount * 0.35).toInt(), 1).coerceAtMost(maxOf(1, exerciseCount - 1))
        return FocusShare(allowed, quota)
    }

    private fun allowsFocus(area: FocusArea, today: WorkoutFocus): Boolean = when (today) {
        WorkoutFocus.FULL_BODY -> true
        else -> when (area) {
            FocusArea.GLUTES, FocusArea.LEGS -> today in setOf(WorkoutFocus.LEGS, WorkoutFocus.LOWER)
            FocusArea.ARMS -> today in setOf(WorkoutFocus.ARMS, WorkoutFocus.UPPER, WorkoutFocus.PUSH, WorkoutFocus.PULL)
            FocusArea.CHEST -> today in setOf(WorkoutFocus.CHEST, WorkoutFocus.PUSH, WorkoutFocus.UPPER)
            FocusArea.BACK -> today in setOf(WorkoutFocus.BACK, WorkoutFocus.PULL, WorkoutFocus.UPPER)
            FocusArea.SHOULDERS -> today in setOf(WorkoutFocus.SHOULDERS, WorkoutFocus.PUSH, WorkoutFocus.UPPER)
            FocusArea.CORE -> true
        }
    }

    /**
     * 집중 부위 종목이 몫보다 적으면 후보에서 채운다 — 가장 덜 채운 부위부터, 이미 고른 것과 다른 동작 패턴, 대표(ESSENTIAL)·인기순.
     * 밀기 날의 팔은 삼두, 당기기 날의 팔은 이두([FocusArea.fitsExerciseOnDay]).
     */
    internal fun ensureFocusPicks(
        chosen: Map<Long, Exercise>,
        pool: List<Exercise>,
        share: FocusShare,
        availableEquipment: Set<String>,
        suitable: (Exercise) -> Boolean,
        targetMuscle: String? = null,
    ): List<Exercise> {
        if (share.quota <= 0 || share.areas.isEmpty()) return emptyList()
        val dayType = (WorkoutTargetResolver.resolveFocus(targetMuscle) ?: WorkoutFocus.FULL_BODY).name
        val available = normalizeAvailableEquipment(availableEquipment)
        val picks = mutableListOf<Exercise>()
        fun current() = chosen.values + picks
        fun total() = current().count { ex -> share.areas.any { it.hits(ex) } }
        val candidates = pool.filter { c ->
            c.id !in chosen.keys && c.category != ExerciseCategory.CARDIO && equipmentUsable(c, available) && suitable(c)
        }.distinctBy { it.id }
        // 몫을 채우고, 부위마다 하나씩도 — 팔·글루트 집중인데 글루트 2개로 몫이 차서 팔 0이던 것(11-22 운영 스모크)
        while (total() < share.quota || share.areas.any { a -> current().none { a.hits(it) } }) {
            val usedNames = current().map { it.name.trim().lowercase() }.toSet()
            val usedPatterns = current().mapNotNull { it.movementPattern }.filter { it != "OTHER" }.toSet()
            val missing = share.areas.filter { a -> current().none { a.hits(it) } }
            val order = if (total() >= share.quota) missing else share.areas.sortedBy { area -> current().count { area.hits(it) } }
            val pick = order.firstNotNullOfOrNull { area ->
                candidates.filter { it !in picks && it.name.trim().lowercase() !in usedNames && area.hits(it) && area.fitsExerciseOnDay(it, dayType) }
                    .minWithOrNull(compareBy<Exercise>({ if (it.movementPattern in usedPatterns) 1 else 0 },
                        { if (it.recommendationTier == RecommendationTier.ESSENTIAL) 0 else 1 }, { -it.popularity }, { it.id }))
            } ?: break
            picks += pick
        }
        return picks
    }

    /**
     * 세트·휴식을 요청한 세션 시간(85~110%)에 맞춘다. 종목별 세트 상한을 지키고(초보 주력 복합 3세트 등),
     * 줄여야 하면 복합·집중 부위·대표 운동이 아닌 종목부터 뺀다.
     * 골든셋 2026-09-25: 맞춤 추천 60건 중 51건이 요청 시간을 20% 넘게 벗어났다(30분 요청에 56~62분).
     */
    internal fun fitToDuration(
        exercises: List<AIExerciseDetail>,
        minRestById: Map<String, Int>,
        durationMinutes: Int,
        maxSetsById: Map<String, Int> = emptyMap(),
        exerciseById: Map<Long, Exercise> = emptyMap(),
        focus: List<FocusArea> = emptyList(),
        /** 시간 때문에 빼더라도 집중 부위 종목은 이만큼 남긴다(11-22 집중 부위 몫) */
        focusKeep: Int = 0,
    ): List<AIExerciseDetail> {
        fun isFocus(i: Int) = exerciseById[exercises[i].exerciseId.toLongOrNull() ?: 0L]?.let { ex -> focus.any { it.hits(ex) } } ?: false
        val slots = exercises.map {
            val ex = exerciseById[it.exerciseId.toLongOrNull() ?: 0L]
            val restUp = if (ex != null) RecoRules.maxRestFor(ex, RecoRules.isCompound(ex), it.reps.substringBefore('-').trim().toIntOrNull() ?: 10) else 90
            SessionFit.Slot(
                sets = it.sets, reps = it.reps, restSeconds = it.rest,
                minRestSeconds = minRestById[it.exerciseId] ?: minOf(it.rest, 45),
                maxRestSeconds = restUp.coerceAtLeast(it.rest), maxSets = (maxSetsById[it.exerciseId] ?: 5).coerceAtLeast(it.sets),
            )
        }
        val result = SessionFit.fit(slots, durationMinutes, minExercises = 3, pickDrop = { kept, _ ->
            val all = (1 until kept.size).toList()
            val focusKept = kept.count { isFocus(it) }
            fun exAt(i: Int) = exerciseById[exercises[i].exerciseId.toLongOrNull() ?: 0L]
            // 그 부위의 마지막 종목이면 지킨다(부위마다 하나), 집중 종목이 몫 이하로 남았으면 그것들도 지킨다 — 다른 종목이 없을 때만 예외
            fun guarded(pos: Int): Boolean {
                val ex = exAt(kept[pos]) ?: return false
                val areasHit = focus.filter { it.hits(ex) }
                if (areasHit.isEmpty()) return false
                if (focusKeep > 0 && focusKept <= focusKeep) return true
                return areasHit.any { a -> kept.count { k -> exAt(k)?.let { a.hits(it) } == true } <= 1 }
            }
            val candidates = all.filterNot { guarded(it) }.ifEmpty { all }
            candidates.minWithOrNull(compareBy<Int>({ pos ->
                val d = exercises[kept[pos]]
                val ex = exerciseById[d.exerciseId.toLongOrNull() ?: 0L]
                if (ex == null) -1.0 else RecoRules.keepValue(ex, RecoRules.isCompound(ex), focus)
            }, { pos -> -pos }))
        })
        return result.keptIndices.mapIndexed { pos, orig ->
            exercises[orig].copy(sets = result.slots[pos].sets, rest = result.slots[pos].restSeconds, order = pos + 1)
        }
    }

    private fun generateWorkoutName(duration: Int?, targetMuscle: String?, locale: String): String {
        val focus = WorkoutTargetResolver.resolveFocus(targetMuscle) ?: WorkoutFocus.FULL_BODY
        val muscleText = WorkoutTargetResolver.displayName(focus, locale)
        val durationText = WorkoutLocalization.durationLabel(duration ?: 30, locale)
        return WorkoutLocalization.message("ai.workout.name", locale, durationText, muscleText)
    }

    private fun calculateCalories(duration: Int): Int {
        return duration * 7 // 분당 약 7칼로리
    }

    private fun getTargetMuscles(targetMuscle: String?, locale: String): List<String> {
        return when (WorkoutTargetResolver.resolveFocus(targetMuscle)) {
            WorkoutFocus.CHEST -> listOf("chest", "triceps", "shoulders")
            WorkoutFocus.BACK, WorkoutFocus.PULL -> listOf("back", "biceps", "rear_delts")
            WorkoutFocus.LEGS, WorkoutFocus.LOWER -> listOf("quadriceps", "hamstrings", "glutes", "calves")
            WorkoutFocus.SHOULDERS -> listOf("shoulders", "traps")
            WorkoutFocus.ARMS -> listOf("biceps", "triceps", "forearms")
            WorkoutFocus.CORE -> listOf("abs", "obliques", "lower_back")
            WorkoutFocus.UPPER -> listOf("chest", "back", "shoulders", "biceps", "triceps")
            else -> listOf("full_body")
        }.map { target -> localizeTargetLabel(target, locale) }.distinct()
    }

    private fun generateAIAlternatives(
        duration: Int?,
        equipment: String?,
        targetMuscle: String?,
        locale: String
    ): List<AIAlternativeWorkout> {
        val alternatives = mutableListOf<AIAlternativeWorkout>()
        val baseDuration = duration ?: 30

        if (baseDuration > 20) {
            alternatives.add(AIAlternativeWorkout(
                workoutId = "ai_alt_short_${System.currentTimeMillis()}",
                name = WorkoutLocalization.message("ai.alt.short.name", locale, baseDuration - 10),
                duration = baseDuration - 10,
                reason = WorkoutLocalization.message("ai.alt.short.reason", locale)
            ))
        }

        if (baseDuration < 45) {
            alternatives.add(AIAlternativeWorkout(
                workoutId = "ai_alt_long_${System.currentTimeMillis()}",
                name = WorkoutLocalization.message("ai.alt.long.name", locale, baseDuration + 15),
                duration = baseDuration + 15,
                reason = WorkoutLocalization.message("ai.alt.long.reason", locale)
            ))
        }

        if (targetMuscle != "full_body") {
            alternatives.add(AIAlternativeWorkout(
                workoutId = "ai_alt_fullbody_${System.currentTimeMillis()}",
                name = WorkoutLocalization.message("ai.alt.full_body.name", locale, baseDuration),
                duration = baseDuration,
                reason = WorkoutLocalization.message("ai.alt.full_body.reason", locale),
                targetFocus = WorkoutTargetResolver.displayName(WorkoutFocus.FULL_BODY, locale)
            ))
        }

        return alternatives.take(2)
    }

    /**
     * 기본 인사이트 생성 (AI가 제공하지 않은 경우)
     */
    private fun generateDefaultInsights(jsonResponse: Map<String, Any>, locale: String): AIWorkoutInsights {
        val coachingMessage = jsonResponse["coaching_message"] as? String
        val workoutFocus = jsonResponse["workout_focus"] as? String
        val progressionNote = jsonResponse["progression_note"] as? String
        val tips = (jsonResponse["tips"] as? List<String>)?.firstOrNull()

        return AIWorkoutInsights(
            workoutRationale = coachingMessage ?: WorkoutLocalization.message("ai.default_insight.rationale", locale),
            keyPoint = workoutFocus ?: tips ?: WorkoutLocalization.message("ai.default_insight.key_point", locale),
            nextStep = progressionNote ?: WorkoutLocalization.message("ai.default_insight.next", locale)
        )
    }

    /**
     * AI 응답에서 인사이트 파싱
     */
    /**
     * AI 응답에서 ai_insights 를 뽑는다. 응답이 잘리거나(JSON 미완성) JSON 이 아니어도 추천 자체는 나가야 하므로
     * 어떤 경우에도 예외를 던지지 않는다 — 전체 파싱 실패 시 정규식으로 필드만 건지고, 그것도 없으면 기본 인사이트.
     * (로컬 e2e 2026-09-14: "Unexpected end-of-input within/between Object entries" 가 매 요청 println 으로 찍혔다)
     */
    private fun parseAIInsights(aiResponse: String, locale: String): AIWorkoutInsights? {
        val cleanedResponse = aiResponse
            .replace("```json", "")
            .replace("```", "")
            .trim()

        val jsonResponse: Map<String, Any>? = try {
            objectMapper.readValue<Map<String, Any>>(cleanedResponse)
        } catch (e: Exception) {
            log.warn("[AI-RECO] insights JSON parse failed (len={}): {}", cleanedResponse.length, e.message?.take(160))
            null
        }

        return try {
            val aiInsightsMap = jsonResponse?.get("ai_insights") as? Map<*, *>
            val insights = if (aiInsightsMap != null) {
                AIWorkoutInsights(
                    workoutRationale = aiInsightsMap["workout_rationale"] as? String,
                    keyPoint = aiInsightsMap["key_point"] as? String,
                    nextStep = aiInsightsMap["next_step"] as? String
                )
            } else {
                // 잘린 응답에서라도 문자열 필드는 건질 수 있다
                salvageInsightsFromText(cleanedResponse)
            }
            if (insights != null && (insights.workoutRationale != null || insights.keyPoint != null || insights.nextStep != null)) {
                insights
            } else {
                log.debug("[AI-RECO] ai_insights missing — generating defaults")
                generateDefaultInsights(jsonResponse ?: emptyMap(), locale)
            }
        } catch (e: Exception) {
            log.warn("[AI-RECO] insights build failed: {}", e.message?.take(160))
            null
        }
    }

    /** "workout_rationale": "..." 형태의 문자열 필드를 정규식으로 추출한다(잘린 JSON 대비). */
    internal fun salvageInsightsFromText(text: String): AIWorkoutInsights? {
        fun field(name: String): String? {
            // "name" : "value" — value 안의 이스케이프된 따옴표를 허용한다
            val regex = Regex("\"" + Regex.escape(name) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
            return regex.find(text)?.groupValues?.get(1)
                ?.replace("\\\"", "\"")?.replace("\\n", "\n")?.trim()?.takeIf { it.isNotEmpty() }
        }
        val r = field("workout_rationale"); val k = field("key_point"); val n = field("next_step")
        if (r == null && k == null && n == null) return null
        return AIWorkoutInsights(workoutRationale = r, keyPoint = k, nextStep = n)
    }

    private fun resolveLocale(userId: Long, localeOverride: String?): String {
        if (!localeOverride.isNullOrBlank()) {
            return exerciseCatalogLocalizationService.normalizeLocale(localeOverride)
        }

        return exerciseCatalogLocalizationService.normalizeLocale(
            userSettingsRepository.findByUser_Id(userId).orElse(null)?.language
        )
    }

    private fun translationMap(exercises: Collection<Exercise>, locale: String): Map<Long, ExerciseTranslation> {
        return exerciseCatalogLocalizationService.translationMap(exercises, locale)
    }


    /**
     * 맨몸·밴드 운동은 바벨처럼 무게를 지정할 수 없다.
     * 2026-09 실사용 로그에서 "푸시업 - 권장 무게 7.5kg", "맨몸 스쿼트 - 권장 무게 12.5kg" 처럼
     * 말이 안 되는 추천이 나가 사용자 신뢰를 깎았다. 이런 종목은 무게를 비워 표시 자체를 없앤다.
     */
    private fun isWeightlessExercise(exercise: com.richjun.liftupai.domain.workout.entity.Exercise): Boolean {
        val eq = exercise.equipment
        if (eq == com.richjun.liftupai.domain.workout.entity.Equipment.BODYWEIGHT ||
            eq == com.richjun.liftupai.domain.workout.entity.Equipment.RESISTANCE_BAND) return true
        val name = exercise.name.lowercase()
        return listOf("맨몸", "bodyweight", "플랭크", "plank", "버피", "burpee",
                      "마운틴 클라이머", "mountain climber", "점핑잭", "jumping jack")
            .any { name.contains(it) }
    }

    private fun localizedExerciseName(
        exercise: Exercise,
        locale: String,
        translations: Map<Long, ExerciseTranslation>
    ): String {
        return exerciseCatalogLocalizationService.displayName(exercise, locale, translations)
    }

    private fun localizeEquipment(rawEquipment: String?, locale: String): String {
        return WorkoutLocalization.equipmentName(rawEquipment, locale)
    }

    private fun responseLanguage(locale: String): String {
        return when (locale.substringBefore('-')) {
            "ko" -> "Korean"
            "ja" -> "Japanese"
            "fr" -> "French"
            "de" -> "German"
            "es" -> "Spanish"
            "zh" -> "Chinese"
            else -> "English"
        }
    }

    private fun isKorean(locale: String): Boolean = locale.substringBefore('-') == "ko"

    // 근육 부위별 운동 빈도 분석
    private fun analyzeMuscleFrequency(workouts: List<com.richjun.liftupai.domain.workout.entity.WorkoutSession>): Map<String, Int> {
        val frequency = mutableMapOf<String, Int>()
        workouts.forEach { session ->
            when (session.workoutType) {
                WorkoutType.PUSH -> {
                    frequency["Chest"] = frequency.getOrDefault("Chest", 0) + 1
                    frequency["Shoulders"] = frequency.getOrDefault("Shoulders", 0) + 1
                    frequency["Triceps"] = frequency.getOrDefault("Triceps", 0) + 1
                }
                WorkoutType.PULL -> {
                    frequency["Back"] = frequency.getOrDefault("Back", 0) + 1
                    frequency["Biceps"] = frequency.getOrDefault("Biceps", 0) + 1
                }
                WorkoutType.LEGS -> {
                    frequency["Legs"] = frequency.getOrDefault("Legs", 0) + 1
                }
                WorkoutType.UPPER -> {
                    frequency["Upper Body"] = frequency.getOrDefault("Upper Body", 0) + 1
                }
                WorkoutType.LOWER -> {
                    frequency["Lower Body"] = frequency.getOrDefault("Lower Body", 0) + 1
                }
                WorkoutType.CHEST -> {
                    frequency["Chest"] = frequency.getOrDefault("Chest", 0) + 1
                }
                WorkoutType.BACK -> {
                    frequency["Back"] = frequency.getOrDefault("Back", 0) + 1
                }
                WorkoutType.SHOULDERS -> {
                    frequency["Shoulders"] = frequency.getOrDefault("Shoulders", 0) + 1
                }
                WorkoutType.ARMS -> {
                    frequency["Arms"] = frequency.getOrDefault("Arms", 0) + 1
                }
                else -> {
                    frequency["Full Body"] = frequency.getOrDefault("Full Body", 0) + 1
                }
            }
        }
        return frequency
    }

    // 부족한 근육 부위 파악
    private fun identifyUndertrainedMuscles(frequency: Map<String, Int>): String {
        val mainMuscles = listOf("Chest", "Back", "Legs", "Shoulders")
        val underTrained = mainMuscles.filter {
            frequency.getOrDefault(it, 0) < 1
        }

        return if (underTrained.isNotEmpty()) {
            underTrained.joinToString(", ")
        } else {
            "Training is currently balanced"
        }
    }

    // 연속 운동일 계산
    private fun calculateStreak(workouts: List<com.richjun.liftupai.domain.workout.entity.WorkoutSession>): Int {
        if (workouts.isEmpty()) return 0

        // 날짜별로 그룹화 (같은 날 여러 운동은 하나의 날로 처리)
        val workoutDates = workouts
            .map { it.startTime.toLocalDate() }
            .distinct()
            .sortedDescending()  // 최근 날짜부터

        // 가장 최근 운동일이 오늘 또는 어제가 아니면 연속 끊김
        val today = java.time.LocalDate.now()
        val lastWorkoutDate = workoutDates.first()
        val daysSinceLastWorkout = java.time.temporal.ChronoUnit.DAYS.between(lastWorkoutDate, today)

        if (daysSinceLastWorkout > 1) {
            return 0  // 연속 운동이 끊김
        }

        var streak = 1

        // 연속된 날짜 카운트
        for (i in 1 until workoutDates.size) {
            val daysBetween = java.time.temporal.ChronoUnit.DAYS.between(
                workoutDates[i],
                workoutDates[i - 1]
            )

            if (daysBetween == 1L) {  // 정확히 하루 차이
                streak++
            } else {
                break
            }
        }

        return streak
    }

    /**
     * 벡터 검색을 활용한 대체 운동 찾기
     * - 절대 null을 반환하지 않음 (보장됨)
     * - 벡터 검색 -> 기존 방식 폴백 -> 카테고리 기본 운동 순으로 시도
     */
    private fun findAlternativeExerciseByVector(
        exerciseName: String,
        targetMuscle: String? = null,
        equipment: String? = null
    ): Exercise {
        return try {
            // 운동명을 포함한 검색 쿼리 생성
            val queryText = buildString {
                append("exercise: $exerciseName")
                targetMuscle?.let { append(". target muscle: $it") }
                equipment?.let { append(". equipment: $it") }
            }

            // 벡터 임베딩 생성
            val exerciseVectorService = com.richjun.liftupai.domain.workout.service.vector.ExerciseVectorService(objectMapper)
            val embedding = exerciseVectorService.generateEmbedding(queryText)

            // Qdrant 서비스 가져오기 (이미 빈으로 등록됨)
            val qdrantService = com.richjun.liftupai.domain.workout.service.vector.ExerciseQdrantService(
                com.richjun.liftupai.global.config.QdrantConfig().qdrantClient()
            )

            // 1차 시도: 벡터 검색 (임계값 0.1로 낮춰서 더 많은 매칭 허용)
            var results = qdrantService.searchSimilarExercises(
                queryVector = embedding,
                limit = 5,
                scoreThreshold = 0.1f
            )

            // 2차 시도: 임계값을 더 낮춰서 재시도
            if (results.isEmpty()) {
                println("Initial vector lookup failed; retrying with threshold 0.05")
                results = qdrantService.searchSimilarExercises(
                    queryVector = embedding,
                    limit = 5,
                    scoreThreshold = 0.05f
                )
            }

            // 결과가 있으면 첫 번째 반환
            results.firstOrNull()?.let { (exerciseId, score) ->
                exerciseRepository.findById(exerciseId).orElse(null)?.also {
                    println("Vector lookup matched '$exerciseName' -> '${it.name}' (score: $score)")
                    return it
                }
            }

            // 3차 시도: 기존 방식으로 폴백
            println("Vector lookup failed; falling back to legacy matching")
            val fallbackExercise = findAlternativeExercise(exerciseName, targetMuscle, equipment)
            if (fallbackExercise != null) {
                println("Fallback matching found alternative: '$exerciseName' -> '${fallbackExercise.name}'")
                return fallbackExercise
            }

            // 4차 시도: 카테고리 기반 기본 운동 (최후의 보루)
            println("All matching methods failed; returning category-based default exercise")
            return getDefaultExerciseByCategory(targetMuscle, equipment)

        } catch (e: Exception) {
            println("Vector lookup error: ${e.message}")
            e.printStackTrace()

            // 오류 발생 시에도 기본 운동 반환
            try {
                return findAlternativeExercise(exerciseName, targetMuscle, equipment)
                    ?: getDefaultExerciseByCategory(targetMuscle, equipment)
            } catch (e2: Exception) {
                println("Fallback matching also failed: ${e2.message}")
                return getDefaultExerciseByCategory(targetMuscle, equipment)
            }
        }
    }

    /**
     * 카테고리 기반 기본 운동 반환 (최후의 보루)
     * 절대 null을 반환하지 않음
     */
    private fun getDefaultExerciseByCategory(targetMuscle: String?, equipment: String?): Exercise {
        val exercise = fallbackCandidates(targetMuscle, equipment).firstOrNull()
            ?: exerciseRepository.findAll()
                .sortedWith(RecommendationExerciseRanking.displayOrderComparator())
                .firstOrNull()

        if (exercise != null) {
            println("Returning default exercise for '$targetMuscle' -> '${exercise.name}' (id: ${exercise.id})")
            return exercise
        }

        // 정말 극단적인 경우: DB가 완전히 비어있으면 에러
        val errorMsg = "Critical error: the exercise catalog is empty."
        println(errorMsg)
        throw IllegalStateException(errorMsg)
    }

    /**
     * 대체 운동을 찾는 메서드 (기존 방식 - 폴백용)
     * 운동 매칭에 실패했을 때 유사한 운동을 찾아 추천
     */
    private fun findAlternativeExercise(
        exerciseName: String,
        targetMuscle: String? = null,
        equipment: String? = null
    ): Exercise? {
        println("Searching alternative exercise: original='$exerciseName', target='$targetMuscle', equipment='$equipment'")

        val referenceExercise = findMatchingExerciseByName(exerciseName)
        val referenceMuscles = referenceExercise?.muscleGroups?.toSet().orEmpty()
        val targetMuscles = resolveTargetMuscleGroups(targetMuscle)
        val desiredMuscles = if (referenceMuscles.isNotEmpty()) referenceMuscles else targetMuscles
        val referenceCategory = referenceExercise?.category ?: resolveTargetCategory(targetMuscle)
        val equipmentFilter = parseEquipmentFilter(equipment)

        val baseCandidates = exerciseRepository.findAll()
            .asSequence()
            .filter { candidate -> referenceExercise == null || candidate.id != referenceExercise.id }
            .filter { candidate -> equipmentFilter == null || candidate.equipment == equipmentFilter || candidate.equipment == null }
            .toList()

        val rankedCandidates = listOf(
            baseCandidates.filter { candidate ->
                (referenceCategory == null || candidate.category == referenceCategory) &&
                    (desiredMuscles.isEmpty() || candidate.muscleGroups.any { it in desiredMuscles })
            },
            baseCandidates.filter { candidate ->
                referenceCategory == null || candidate.category == referenceCategory
            },
            baseCandidates.filter { candidate ->
                desiredMuscles.isEmpty() || candidate.muscleGroups.any { it in desiredMuscles }
            },
            fallbackCandidates(targetMuscle, equipment)
        ).firstOrNull { it.isNotEmpty() }
            ?.sortedWith(RecommendationExerciseRanking.displayOrderComparator())
            .orEmpty()

        val selected = rankedCandidates.firstOrNull()
        if (selected != null) {
            println("Found alternative exercise: '$exerciseName' -> '${selected.name}'")
            return selected
        }

        println("Failed to find alternative exercise for '$exerciseName'")
        return null
    }

    private fun fallbackCandidates(
        targetMuscle: String?,
        equipment: String?,
        excludeExerciseId: Long? = null
    ): List<Exercise> {
        val targetMuscles = resolveTargetMuscleGroups(targetMuscle)
        val targetCategory = resolveTargetCategory(targetMuscle)
        val equipmentFilter = parseEquipmentFilter(equipment)

        return exerciseRepository.findAll()
            .asSequence()
            .filter { exercise -> excludeExerciseId == null || exercise.id != excludeExerciseId }
            .filter { exercise -> equipmentFilter == null || exercise.equipment == equipmentFilter || exercise.equipment == null }
            .filter { exercise ->
                targetCategory == null || exercise.category == targetCategory || targetMuscles.isEmpty()
            }
            .filter { exercise ->
                targetMuscles.isEmpty() || exercise.muscleGroups.any { it in targetMuscles }
            }
            .sortedWith(RecommendationExerciseRanking.displayOrderComparator())
            .toList()
    }

    private fun resolveTargetMuscleGroups(targetMuscle: String?): Set<MuscleGroup> {
        val normalized = targetMuscle?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return emptySet()

        WorkoutTargetResolver.resolveMuscleGroup(normalized)?.let { return setOf(it) }

        return when (WorkoutTargetResolver.resolveFocus(normalized)) {
            WorkoutFocus.CHEST -> setOf(MuscleGroup.CHEST, MuscleGroup.TRICEPS, MuscleGroup.SHOULDERS)
            WorkoutFocus.BACK, WorkoutFocus.PULL -> setOf(MuscleGroup.BACK, MuscleGroup.LATS, MuscleGroup.BICEPS)
            WorkoutFocus.LEGS, WorkoutFocus.LOWER -> setOf(MuscleGroup.LEGS, MuscleGroup.QUADRICEPS, MuscleGroup.HAMSTRINGS, MuscleGroup.GLUTES, MuscleGroup.CALVES)
            WorkoutFocus.SHOULDERS -> setOf(MuscleGroup.SHOULDERS, MuscleGroup.TRAPS)
            WorkoutFocus.ARMS -> setOf(MuscleGroup.BICEPS, MuscleGroup.TRICEPS, MuscleGroup.FOREARMS)
            WorkoutFocus.CORE -> setOf(MuscleGroup.CORE, MuscleGroup.ABS)
            WorkoutFocus.UPPER -> setOf(MuscleGroup.CHEST, MuscleGroup.BACK, MuscleGroup.LATS, MuscleGroup.SHOULDERS, MuscleGroup.BICEPS, MuscleGroup.TRICEPS)
            else -> emptySet()
        }
    }

    private fun resolveTargetCategory(targetMuscle: String?): ExerciseCategory? {
        return when (WorkoutTargetResolver.resolveFocus(targetMuscle)) {
            WorkoutFocus.CHEST, WorkoutFocus.PUSH -> ExerciseCategory.CHEST
            WorkoutFocus.BACK, WorkoutFocus.PULL -> ExerciseCategory.BACK
            WorkoutFocus.LEGS, WorkoutFocus.LOWER -> ExerciseCategory.LEGS
            WorkoutFocus.SHOULDERS -> ExerciseCategory.SHOULDERS
            WorkoutFocus.ARMS -> ExerciseCategory.ARMS
            WorkoutFocus.CORE -> ExerciseCategory.CORE
            else -> null
        }
    }

    private fun parseEquipmentFilter(equipment: String?): Equipment? {
        val normalized = equipment?.trim()?.uppercase()?.replace(" ", "_") ?: return null
        return runCatching { Equipment.valueOf(normalized) }.getOrNull()
    }

    /**
     * 운동명에서 근육 그룹 추출
     */
    private fun extractMuscleGroupsFromName(exerciseName: String, targetMuscle: String?): List<MuscleGroup> {
        return exerciseNameNormalizer.inferMuscleGroups(exerciseName, targetMuscle)
    }

    /**
     * 운동명에서 카테고리 추출
     */
    private fun extractCategoryFromName(exerciseName: String, targetMuscle: String?): ExerciseCategory? {
        return exerciseNameNormalizer.inferCategory(exerciseName, targetMuscle)
    }

    // ========================================
    // 헬스 트레이너 관점 공통 유틸리티 메서드
    // ========================================

    /**
     * 복합운동 여부 판별
     * 2개 이상의 관절이 움직이거나 여러 근육군이 함께 사용되는 운동
     */
    private fun isCompoundExercise(exercise: Exercise): Boolean {
        // 여러 근육군 사용
        if (exercise.muscleGroups.size >= 2) return true

        // 운동명으로 판별
        val name = exercise.name.lowercase()
        return exerciseNameNormalizer.isCompoundHint(name)
    }

    /**
     * 운동 우선순위 정렬
     * 1. 큰 근육 → 작은 근육
     * 2. 복합운동 → 고립운동
     */
    private fun orderExercisesByPriority(exercises: List<Exercise>): List<Exercise> {
        return exercises.sortedWith(
            compareBy<Exercise> { exercise ->
                // 카테고리별 우선순위 (큰 근육 먼저)
                when (exercise.category) {
                    ExerciseCategory.LEGS -> 1      // 하체 (가장 큰 근육군)
                    ExerciseCategory.BACK -> 2      // 등
                    ExerciseCategory.CHEST -> 3     // 가슴
                    ExerciseCategory.SHOULDERS -> 4 // 어깨
                    ExerciseCategory.ARMS -> 5      // 팔
                    ExerciseCategory.CORE -> 6      // 코어 (마지막)
                    else -> 7
                }
            }.thenBy { exercise ->
                // 같은 카테고리 내에서는 복합운동 우선
                if (isCompoundExercise(exercise)) 0 else 1
            }
        )
    }

    /**
     * 최근 N시간 이내에 운동한 근육군 조회
     */
    private fun getRecentlyWorkedMuscles(user: com.richjun.liftupai.domain.auth.entity.User, hours: Int): Set<MuscleGroup> {
        val cutoffTime = AppTime.utcNow().minusHours(hours.toLong())

        return workoutSessionRepository
            .findByUserAndStartTimeAfter(user, cutoffTime)
            .flatMap { session ->
                workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id)
                    .flatMap { it.exercise.muscleGroups }
            }
            .toSet()
    }

    /**
     * 회복 중인 근육군 조회 (회복률 80% 미만)
     * MuscleRecovery 엔티티 활용
     */
    private fun getRecoveringMuscles(user: com.richjun.liftupai.domain.auth.entity.User): Set<MuscleGroup> {
        return try {
            muscleRecoveryRepository.findByUser(user)
                .filter { it.recoveryPercentage < 80 }
                .flatMap { recovery -> WorkoutTargetResolver.muscleGroupsFor(recovery.muscleGroup) }
                .toSet()
        } catch (e: Exception) {
            println("Failed to load MuscleRecovery data: ${e.message}")
            emptySet()
        }
    }

    /**
     * 특정 근육군의 주간 볼륨 계산 (주간 총 세트 수)
     */
    private fun calculateWeeklyVolume(user: com.richjun.liftupai.domain.auth.entity.User, muscleGroup: MuscleGroup): Int {
        val oneWeekAgo = AppTime.utcNow().minusDays(7)

        return workoutSessionRepository
            .findByUserAndStartTimeAfter(user, oneWeekAgo)
            .flatMap { session ->
                workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id)
                    .filter { it.exercise.muscleGroups.contains(muscleGroup) }
            }
            .sumOf { exerciseSetRepository.findRecordedByWorkoutExerciseId(it.id).size }
    }

    /**
     * 모든 주요 근육군의 주간 볼륨 맵
     */
    private fun getWeeklyVolumeMap(user: com.richjun.liftupai.domain.auth.entity.User): Map<String, Int> {
        val majorMuscleGroups = listOf(
            MuscleGroup.CHEST, MuscleGroup.BACK, MuscleGroup.LEGS,
            MuscleGroup.SHOULDERS, MuscleGroup.BICEPS, MuscleGroup.TRICEPS,
            MuscleGroup.CORE
        )

        return majorMuscleGroups.associate { muscleGroup ->
            WorkoutTargetResolver.displayName(muscleGroup, "en") to calculateWeeklyVolume(user, muscleGroup)
        }
    }

    /**
     * 길항근 균형 체크
     * 가슴:등 = 1:1.5, 대퇴사두:햄스트링 = 1:1 권장
     */
    private fun checkMuscleBalance(user: com.richjun.liftupai.domain.auth.entity.User): List<String> {
        val weeklyVolume = getWeeklyVolumeMap(user)
        val warnings = mutableListOf<String>()

        // 가슴:등 비율 체크
        val chestVolume = weeklyVolume["Chest"] ?: 0
        val backVolume = weeklyVolume["Back"] ?: 0

        if (backVolume > 0) {
            val chestToBackRatio = chestVolume.toDouble() / backVolume
            if (chestToBackRatio > 0.8) { // 등이 가슴의 1.25배 미만
                warnings.add("Chest-to-back balance is off (${String.format("%.1f", chestToBackRatio)}:1, target about 1:1.5).")
                warnings.add("  -> Add more back work to reduce posture imbalance risk.")
            }
        }

        // 이두:삼두 비율 체크 (큰 의미는 없지만 참고)
        val bicepsVolume = weeklyVolume["Biceps"] ?: 0
        val tricepsVolume = weeklyVolume["Triceps"] ?: 0

        if (tricepsVolume > 0 && bicepsVolume > tricepsVolume * 1.5) {
            warnings.add("Biceps volume is much higher than triceps volume. Restore arm balance.")
        }

        return warnings
    }

    /**
     * 정체기 정보 데이터 클래스
     */
    data class PlateauInfo(
        val exercise: Exercise,
        val weeks: Int,
        val currentWeight: Double,
        val recommendation: String
    )

    /**
     * 특정 운동의 정체기 탐지 (3주 이상 무게 변화 < 2.5kg)
     */
    private fun detectPlateau(user: com.richjun.liftupai.domain.auth.entity.User, exercise: Exercise): PlateauInfo? {
        val threeWeeksAgo = AppTime.utcNow().minusDays(21)

        val recentSets = workoutSessionRepository
            .findByUserAndStartTimeAfter(user, threeWeeksAgo)
            .flatMap { session ->
                workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id)
                    .filter { it.exercise.id == exercise.id }
                    .flatMap { exerciseSetRepository.findRecordedByWorkoutExerciseId(it.id) }
            }
            .sortedBy { it.completedAt }

        if (recentSets.size < 9) return null // 최소 9세트 (3주 * 3세트) 필요

        // 주차별 최대 무게 계산
        val weeklyMaxWeights = recentSets
            .groupBy {
                java.time.Duration.between(threeWeeksAgo, it.completedAt ?: AppTime.utcNow()).toDays() / 7
            }
            .mapValues { (_, sets) -> sets.maxOfOrNull { it.weight } ?: 0.0 }
            .values
            .toList()

        if (weeklyMaxWeights.size < 3) return null

        // 주차별 무게 변화 체크
        val weightChanges = weeklyMaxWeights.zipWithNext { prev, next ->
            kotlin.math.abs(next - prev)
        }

        val isStagnant = weightChanges.all { it < 2.5 } // 모든 주차 변화가 2.5kg 미만

        return if (isStagnant) {
            val currentWeight = weeklyMaxWeights.last()
            PlateauInfo(
                exercise = exercise,
                weeks = 3,
                currentWeight = currentWeight,
                recommendation = "Increase load by about 5kg if appropriate, or swap to a close variation (for example barbell -> dumbbell or angle change)."
            )
        } else null
    }

    /**
     * 모든 정체기 운동 조회
     */
    private fun getAllPlateaus(user: com.richjun.liftupai.domain.auth.entity.User): List<PlateauInfo> {
        val oneMonthAgo = AppTime.utcNow().minusDays(30)

        // 최근 한 달간 한 운동들
        val recentExercises = workoutSessionRepository
            .findByUserAndStartTimeAfter(user, oneMonthAgo)
            .flatMap { session ->
                workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id)
                    .map { it.exercise }
            }
            .distinctBy { it.id }

        return recentExercises.mapNotNull { exercise ->
            detectPlateau(user, exercise)
        }
    }

    /**
     * 운동 다양성 보장 (최근 N주 동안 하지 않은 운동 우선)
     */
    private fun ensureExerciseVariety(
        user: com.richjun.liftupai.domain.auth.entity.User,
        candidates: List<Exercise>,
        weeks: Int = 4
    ): List<Exercise> {
        val cutoffDate = AppTime.utcNow().minusDays((weeks * 7).toLong())

        // 최근 N주간 한 운동 ID 목록
        val recentExerciseIds = workoutSessionRepository
            .findByUserAndStartTimeAfter(user, cutoffDate)
            .flatMap { session ->
                workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id)
                    .map { it.exercise.id }
            }
            .toSet()

        // 1순위: 최근 N주 동안 하지 않은 운동
        val freshExercises = candidates.filter { it.id !in recentExerciseIds }

        // 2순위: 최근 한 운동 중 같은 카테고리지만 다른 변형
        val recentExerciseNames = workoutSessionRepository
            .findByUserAndStartTimeAfter(user, cutoffDate)
            .flatMap { session ->
                workoutExerciseRepository.findBySessionIdOrderByOrderInSession(session.id)
                    .map { it.exercise.name }
            }
            .toSet()

        val variations = candidates.filter { candidate ->
            val baseName = candidate.name.split(" ").lastOrNull() ?: candidate.name
            !recentExerciseNames.any { recent ->
                recent.contains(baseName) || baseName in recent
            }
        }

        // 신선한 운동 우선, 그 다음 변형, 마지막으로 최근 한 운동
        return (freshExercises + variations + candidates).distinctBy { it.id }
    }

    /**
     * AI가 제안한 reps 문자열과 PT 시스템의 reps 기준값을 병합.
     * 시간 기반이면 PT 우선, 범위 중간값 차이가 ±3 이내면 AI 값 존중.
     */
    private fun mergeReps(aiReps: String?, ptReps: String): String {
        if (aiReps == null) return ptReps
        // 시간 기반이면 PT 우선
        if (ptReps.contains("s") || ptReps == "time-based") return ptReps

        val ptRange = parseRepRange(ptReps) ?: return ptReps
        val aiRange = parseRepRange(aiReps) ?: return ptReps

        // AI 범위가 PT 범위 ±3 이내면 AI 값 존중
        val ptMid = (ptRange.first + ptRange.second) / 2
        val aiMid = (aiRange.first + aiRange.second) / 2
        return if (kotlin.math.abs(aiMid - ptMid) <= 3) aiReps else ptReps
    }

    /**
     * "10-12", "8", "6-10" 같은 reps 문자열을 (low, high) 쌍으로 파싱.
     */
    private fun parseRepRange(reps: String): Pair<Int, Int>? {
        val parts = reps.split("-")
        return when (parts.size) {
            1 -> parts[0].trim().toIntOrNull()?.let { it to it }
            2 -> {
                val low = parts[0].trim().toIntOrNull() ?: return null
                val high = parts[1].trim().toIntOrNull() ?: return null
                low to high
            }
            else -> null
        }
    }
}
