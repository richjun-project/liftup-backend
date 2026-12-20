package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.user.repository.UserProfileRepository
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.workout.dto.request.RecommendTemplateRequest
import com.richjun.liftupai.domain.workout.dto.response.TemplateDayExerciseResponse
import com.richjun.liftupai.domain.workout.dto.response.TemplateDayResponse
import com.richjun.liftupai.domain.workout.dto.response.TemplateRecommendationResponse
import com.richjun.liftupai.domain.workout.repository.ExerciseTranslationRepository
import com.richjun.liftupai.domain.workout.util.WorkoutLocalization
import com.richjun.liftupai.domain.workout.entity.PlanSourceType
import com.richjun.liftupai.domain.workout.repository.TemplateDayExerciseRepository
import com.richjun.liftupai.domain.workout.repository.TemplateDayRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutPlanTemplateRepository
import com.richjun.liftupai.domain.workout.search.ExerciseCatalogChangedEvent
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import java.util.concurrent.atomic.AtomicLong
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * POST /api/v2/templates/recommend — 온보딩 답변에 맞는 프리셋 템플릿을 고른다.
 * 템플릿 구조와 플랜 후보 풀은 사실상 정적이라 메모리에 잠깐 캐시하고, 사람마다 달라지는 부상·장비 필터만 요청마다 적용한다.
 * 기동 직후 미리 만들고(엔진도 한 번 돌려 JIT 를 데움), TTL 만 지났으면 지금 것을 쓰고 뒤에서 다시 만든다(2026-12-08) —
 * 이 요청은 온보딩 끝에서 앱이 3초만 기다리는데, 사용자가 드물어 매번 캐시가 식어 있었고 12-08 실가입자는 6초가 걸려 로컬 대체 선택으로 떨어졌다.
 */
@Service
class TemplateRecommendationService(
    private val templateRepository: WorkoutPlanTemplateRepository,
    private val templateDayRepository: TemplateDayRepository,
    private val templateDayExerciseRepository: TemplateDayExerciseRepository,
    private val catalogCache: ExerciseCatalogCache,
    private val injuryFilterService: InjuryFilterService,
    private val userSettingsRepository: UserSettingsRepository,
    private val userProfileRepository: UserProfileRepository,
    /** 장비·부상·경험·나이·세션 시간의 단일 출처 — recommend 와 apply 가 같은 사람을 같게 읽는다 */
    private val trainingContext: UserTrainingContextResolver = UserTrainingContextResolver(userSettingsRepository, userProfileRepository),
    /** 뒤에서 다시 만들 때(요청 트랜잭션 밖) 읽기 전용 트랜잭션을 연다 — 없으면(단위 테스트) 그냥 읽는다 */
    private val transactionManager: PlatformTransactionManager? = null,
    /** 미리보기(preview_days) 종목 이름 번역 — 없으면(단위 테스트) 영어 원문 */
    private val exerciseTranslationRepository: ExerciseTranslationRepository? = null,
) {
    private val log = LoggerFactory.getLogger(TemplateRecommendationService::class.java)

    internal class Snapshot(
        val templates: List<TemplateRecommendationEngine.RecoTemplate>,
        val builtAtMillis: Long,
        val generation: Long,
    )

    @Volatile
    private var snapshot: Snapshot? = null
    private val lock = Any()
    /** 카탈로그 변경 세대 — 변경 이벤트가 빌드 도중에 오면 그 빌드 결과는 캐시에 남기지 않는다(검색 인덱스와 같은 규칙) */
    private val generation = AtomicLong()

    internal var clock: () -> Long = System::currentTimeMillis
    private val refreshing = AtomicBoolean(false)
    /** 테스트가 동기 실행기로 바꿔 끼운다 */
    internal var refresherOverride: Executor? = null
    private val defaultRefresher by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "template-reco-refresh").apply { isDaemon = true } }
    }
    private val refresher: Executor get() = refresherOverride ?: defaultRefresher

    /** 앱이 요청을 받기 시작하면 스냅샷을 만들고 대표 프로필로 엔진을 한 번 돌린다(첫 실가입자가 식은 경로를 밟지 않게) */
    @EventListener(ApplicationReadyEvent::class)
    fun warmUp() {
        try {
            val snap = snapshot()
            val pool = catalogCache.get().planPool
            val adapter = TemplatePlanAdapter(poolByCategory = { pool[it].orEmpty() }, isRestricted = { false })
            WARM_PROFILES.forEach { TemplateRecommendationEngine(snap.templates, adapter).recommend(toProfile(it)) }
        } catch (e: Exception) {
            log.warn("Template recommendation warm-up failed (will build on first request): {}", e.message)
        }
    }

    /** 커밋된 뒤에만 무효화한다 — 커밋 전 데이터로 다시 만든 스냅샷이 TTL 동안 남는 경합을 막는다 */
    @TransactionalEventListener(classes = [ExerciseCatalogChangedEvent::class], phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun invalidate() {
        generation.incrementAndGet()
        snapshot = null
    }

    @Transactional(readOnly = true)
    fun recommend(user: User, request: RecommendTemplateRequest, localeOverride: String? = null): TemplateRecommendationResponse {
        val ctx = trainingContext.resolve(user.id, overridesOf(request))
        val locale = resolveLocale(ctx, localeOverride)
        val profile = toProfile(request, ctx)
        val snap = snapshot()
        val pool = catalogCache.get().planPool
        val adapter = TemplatePlanAdapter(
            poolByCategory = { pool[it].orEmpty() },
            isRestricted = injuryFilterService.restrictionChecker(profile.injuries),
        )
        val outcome = TemplateRecommendationEngine(snap.templates, adapter).recommend(profile)
        val alternatives = outcome.ranked.drop(1).take(MAX_ALTERNATIVES).map { it.template.code }
        // 사용자 식별자·부상 같은 건강 정보는 INFO 로그에 남기지 않는다(운영 로그 개인정보 최소화)
        log.info(
            "Template recommended: {} (score={}, survival={}, days={}/{})",
            outcome.best.template.code, "%.1f".format(outcome.best.total), "%.2f".format(outcome.best.survival),
            outcome.best.template.totalDays, profile.weeklyDays
        )
        return TemplateRecommendationResponse(
            templateCode = outcome.best.template.code,
            reason = TemplateRecoReason.compose(outcome, profile, locale),
            alternatives = alternatives,
            previewDays = previewDays(outcome.best.template, outcome.adapted, locale),
        )
    }

    /**
     * 추천 템플릿을 이 사람에게 적용한 Day 목록([TemplateRecommendationEngine.Outcome.adapted] — apply 와 같은 규칙)을
     * 템플릿 상세(GET /templates/{code})와 같은 모양으로. 이름·시간은 상세·적용과 같은 출처(번역 키·SessionFit)를 쓴다.
     * 미리보기는 부가 정보라 실패해도 추천은 그대로 돌려준다(앱은 비어 있으면 원본 템플릿을 보여 준다).
     */
    internal fun previewDays(
        template: TemplateRecommendationEngine.RecoTemplate,
        adapted: List<TemplatePlanAdapter.AdaptedDay>,
        locale: String,
    ): List<TemplateDayResponse> = try {
        val names = translatedNames(adapted.flatMap { d -> d.exercises.map { it.exercise.id } }.distinct(), locale)
        val byNumber = template.days.associateBy { it.dayNumber }
        adapted.map { day ->
            val source = byNumber[day.dayNumber]
            TemplateDayResponse(
                dayNumber = day.dayNumber,
                // 이 사람에게 맞추며 이름이 부르는 주 종목이 빠졌으면 종목 부분을 뗀다(결과 화면이 '스쿼트' 날 아래 브리지만 보여 주지 않게)
                dayName = PlanDayNames.forDay(
                    template.code, day.dayNumber,
                    WorkoutLocalization.maybeMessage("template.${template.code}.day.${day.dayNumber}.name", locale) ?: source?.name.orEmpty(),
                    day.exercises.map { it.exercise.slug },
                ),
                workoutType = day.workoutType,
                estimatedDurationMinutes = if (day.exercises.isEmpty()) source?.estimatedMinutes ?: 0 else day.estimatedMinutes(),
                exercises = day.exercises.mapIndexed { i, planned ->
                    val src = planned.source
                    TemplateDayExerciseResponse(
                        exerciseId = src.exercise.id,
                        exerciseName = names[src.exercise.id] ?: src.exercise.name,
                        category = src.exercise.category.name,
                        equipment = src.exercise.equipment?.name,
                        imageUrl = null,
                        orderInDay = i + 1,
                        sets = src.sets,
                        minReps = src.minReps,
                        maxReps = src.maxReps,
                        restSeconds = src.restSeconds,
                        isCompound = src.isCompound,
                        notes = src.notes,
                    )
                },
            )
        }
    } catch (e: Exception) {
        log.warn("Template preview build failed for {}: {}", template.code, e.message)
        emptyList()
    }

    private fun translatedNames(ids: List<Long>, locale: String): Map<Long, String> {
        val repo = exerciseTranslationRepository ?: return emptyMap()
        if (locale == "en" || ids.isEmpty()) return emptyMap()
        return repo.findByExerciseIdInAndLocale(ids, locale).associate { it.exercise.id to it.displayName }
    }

    /**
     * 지금 이 사람(저장된 장비·부상·나이 + [request])에게 [templateCode] 가 더는 '그 템플릿'이 아니면 — 헬스장 기구가 없고
     * 원래 종목이 절반도 안 남으면 — 그 생존율을, 아니면 null 을 돌려준다. 추천의 생존 하한과 같은 판단이다.
     * [EquipmentPlanFitService] 가 '장비로는 다 할 수 있게 채워졌지만 날 이름과 내용이 따로 노는' 헬스장 템플릿 플랜을 찾는 데 쓴다.
     */
    @Transactional(readOnly = true)
    fun unfitSurvival(user: User, templateCode: String, request: RecommendTemplateRequest): Double? {
        val profile = toProfile(request, trainingContext.resolve(user.id, overridesOf(request)))
        if (TemplateRecommendationEngine.hasGymAccess(profile.equipment)) return null
        val pool = catalogCache.get().planPool
        val adapter = TemplatePlanAdapter(
            poolByCategory = { pool[it].orEmpty() },
            isRestricted = injuryFilterService.restrictionChecker(profile.injuries),
        )
        val survival = TemplateRecommendationEngine(snapshot().templates, adapter).survivalOf(templateCode, profile) ?: return null
        return survival.takeIf { it < TemplateRecommendationEngine.SURVIVAL_FLOOR }
    }

    internal fun overridesOf(request: RecommendTemplateRequest) = UserTrainingContextResolver.Overrides(
        equipment = request.equipment, injuries = request.injuries, experience = request.experienceLevel,
        focusGoals = null, sessionMinutes = request.sessionDuration, age = request.age, gender = request.gender, locale = request.locale,
    )

    /** 요청만으로 만든 프로필(저장값 없음). 테스트·비로그인 호출용 */
    internal fun toProfile(request: RecommendTemplateRequest): TemplateRecommendationEngine.RecoProfile =
        toProfile(request, UserTrainingContextResolver.of(null, null, overridesOf(request)))

    /** 요청 + 저장된 온보딩 값(장비는 요청 우선, 부상은 합집합, 나이·경험·시간은 요청 우선)으로 만든 프로필 */
    internal fun toProfile(request: RecommendTemplateRequest, ctx: UserTrainingContextResolver.Context): TemplateRecommendationEngine.RecoProfile {
        val goals = request.goals.orEmpty().map { it.trim().lowercase().replace('-', '_').replace(' ', '_') }.filter { it.isNotEmpty() }
        // 집중 부위: 요청(goals·focus_areas) → 저장된 집중 목표. applyTemplate 과 같은 순서
        val requested = FocusArea.resolve(goals, request.focusAreas)
        val focus = requested.ifEmpty { ctx.focusAreas }
        return TemplateRecommendationEngine.RecoProfile(
            experience = ctx.experience ?: "beginner",
            goals = goals,
            weeklyDays = (request.weeklyDays ?: DEFAULT_DAYS).coerceIn(1, 7),
            sessionDuration = ctx.sessionMinutes ?: DEFAULT_MINUTES,
            equipment = ctx.equipment,
            injuries = ctx.injuries,
            focus = focus,
            age = ctx.age,
        )
    }

    private fun resolveLocale(ctx: UserTrainingContextResolver.Context, override: String?): String =
        UserTrainingContextResolver.normalizeLanguage(override?.takeIf { it.isNotBlank() } ?: ctx.language)

    /** 테스트가 캐시 동작(빌드 횟수·만료 뒤 즉시 응답)을 본다 */
    internal fun snapshot(): Snapshot {
        val current = snapshot
        if (current != null && current.generation == generation.get()) {
            if (clock() - current.builtAtMillis >= TTL_MILLIS) refreshInBackground()
            return current
        }
        return rebuild(force = false)
    }

    private fun refreshInBackground() {
        if (!refreshing.compareAndSet(false, true)) return
        try {
            refresher.execute {
                try {
                    rebuild(force = true)
                } catch (e: Exception) {
                    log.warn("Template recommendation snapshot background refresh failed, keeping previous: {}", e.message)
                } finally {
                    refreshing.set(false)
                }
            }
        } catch (e: Exception) {
            refreshing.set(false)
        }
    }

    /** [force] = TTL 재빌드(뒤에서) — 이미 새것이면 건너뛴다. 아니면 세대가 맞는 스냅샷이 있을 때만 그대로 쓴다 */
    private fun rebuild(force: Boolean): Snapshot {
        synchronized(lock) {
            val again = snapshot
            if (again != null && again.generation == generation.get() && (!force || clock() - again.builtAtMillis < TTL_MILLIS)) return again
            val startedAt = generation.get()
            val built = inReadTx { build(startedAt) }
            // 빌드 중에 카탈로그가 바뀌었으면 이번 결과는 이 요청에만 쓰고 캐시하지 않는다
            if (generation.get() == startedAt) snapshot = built
            return built
        }
    }

    private fun <T> inReadTx(block: () -> T): T {
        val tm = transactionManager ?: return block()
        return TransactionTemplate(tm).apply { isReadOnly = true }.execute { block() } as T
    }

    private fun build(startedGeneration: Long): Snapshot {
        val byId = catalogCache.get().byId
        val templates = templateRepository.findByIsActiveTrueAndSourceTypeOrderBySortOrder(PlanSourceType.PRESET).map { t ->
            val days = templateDayRepository.findByTemplateIdOrderByDayNumber(t.id).map { d ->
                val items = templateDayExerciseRepository.findByTemplateDayIdOrderByOrderInDay(d.id).mapNotNull { te ->
                    byId[te.exercise.id]?.let { ex ->
                        TemplatePlanAdapter.SourceExercise(ex, te.sets, te.minReps, te.maxReps, te.restSeconds, te.isCompound, te.targetRPE, te.notes)
                    }
                }
                TemplateRecommendationEngine.RecoDay(d.dayNumber, d.workoutType.name, d.estimatedDurationMinutes, items, d.dayName)
            }
            TemplateRecommendationEngine.RecoTemplate(
                code = t.code, targetGoal = t.targetGoal, targetExperience = t.targetExperience,
                totalDays = t.totalDays, sortOrder = t.sortOrder, days = days,
            )
        }.filter { it.days.isNotEmpty() }
        log.info("Template recommendation snapshot built: {} templates", templates.size)
        return Snapshot(templates, clock(), startedGeneration)
    }

    companion object {
        internal const val TTL_MILLIS = 5 * 60 * 1000L
        /** 예열용 대표 답 — 초보 헬스장·맨몸 홈트·중급 근비대(실가입자 답 분포의 큰 덩어리) */
        private val WARM_PROFILES = listOf(
            RecommendTemplateRequest(experienceLevel = "beginner", goals = listOf("muscle_gain"), weeklyDays = 3, equipment = listOf("barbell", "dumbbell", "machine", "cable")),
            RecommendTemplateRequest(experienceLevel = "beginner", goals = listOf("weight_loss"), weeklyDays = 3, equipment = listOf("bodyweight")),
            RecommendTemplateRequest(experienceLevel = "intermediate", goals = listOf("muscle_gain"), weeklyDays = 4, equipment = listOf("barbell", "dumbbell", "machine", "cable")),
        )
        private const val MAX_ALTERNATIVES = 3
        private const val DEFAULT_DAYS = 3
        private const val DEFAULT_MINUTES = 45
    }
}
