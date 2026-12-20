package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.config.TestConfig
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.workout.dto.request.RecommendTemplateRequest
import com.richjun.liftupai.domain.workout.entity.PlanSourceType
import com.richjun.liftupai.domain.workout.repository.ExerciseRepository
import com.richjun.liftupai.domain.workout.repository.TemplateDayExerciseRepository
import com.richjun.liftupai.domain.workout.repository.TemplateDayRepository
import com.richjun.liftupai.domain.workout.repository.WorkoutPlanTemplateRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.ActiveProfiles

/**
 * 프리셋 템플릿 시드(PresetTemplates → DB)와 추천 서비스의 통합 검증.
 * 운영 DB 에는 기존 8개가 이미 있으므로, 부트스트랩은 멱등이어야 하고 새 코드만 추가해야 한다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestConfig::class)
class TemplateBootstrapIntegrationTest {

    @Autowired private lateinit var bootstrap: TemplateBootstrapService
    @Autowired private lateinit var templateRepository: WorkoutPlanTemplateRepository
    @Autowired private lateinit var dayRepository: TemplateDayRepository
    @Autowired private lateinit var dayExerciseRepository: TemplateDayExerciseRepository
    @Autowired private lateinit var recommendationService: TemplateRecommendationService
    @Autowired private lateinit var templateService: TemplateService

    @Autowired private lateinit var exerciseRepo: ExerciseRepository

    private fun presets() = templateRepository.findByIsActiveTrueAndSourceTypeOrderBySortOrder(PlanSourceType.PRESET)

    private fun slugsOf(ids: List<Long>): List<String> = exerciseRepo.findAllById(ids).map { it.slug }

    @Test
    fun `모든 프리셋 템플릿이 시드되고 종목이 빠짐없이 들어간다`() {
        val seeded = presets().associateBy { it.code }
        assertEquals(PresetTemplates.ALL.map { it.code }.toSet(), seeded.keys)
        PresetTemplates.ALL.forEach { def ->
            val t = seeded.getValue(def.code)
            val days = dayRepository.findByTemplateIdOrderByDayNumber(t.id)
            assertEquals(def.totalDays, days.size, def.code)
            days.forEach { d ->
                val expected = def.days.first { it.dayNumber == d.dayNumber }.exercises.size
                assertEquals(expected, dayExerciseRepository.findByTemplateDayIdOrderByOrderInDay(d.id).size, "${def.code} day ${d.dayNumber}")
            }
        }
    }

    @Test
    fun `부트스트랩을 다시 돌려도 기존 템플릿은 그대로다 (운영 DB 멱등)`() {
        val before = presets().associate { it.code to it.id }
        val exerciseRowsBefore = presets().sumOf { t -> dayRepository.findByTemplateIdOrderByDayNumber(t.id).sumOf { dayExerciseRepository.findByTemplateDayIdOrderByOrderInDay(it.id).size } }
        bootstrap.run(DefaultApplicationArguments())
        val after = presets().associate { it.code to it.id }
        assertEquals(before, after)
        val exerciseRowsAfter = presets().sumOf { t -> dayRepository.findByTemplateIdOrderByDayNumber(t.id).sumOf { dayExerciseRepository.findByTemplateDayIdOrderByOrderInDay(it.id).size } }
        assertEquals(exerciseRowsBefore, exerciseRowsAfter)
    }

    @Test
    fun `서비스 추천 - 홈트 초보 일본어 사용자는 바벨 서킷이 아니고 이유가 현지화된다`() {
        val user = User(id = 207L, email = "ja@example.com", nickname = "チキンレッグ")
        val request = RecommendTemplateRequest(
            experienceLevel = "beginner",
            goals = listOf("weight_loss", "thick_legs", "glutes"),
            weeklyDays = 3, sessionDuration = 45,
            equipment = listOf("DUMBBELL", "BODYWEIGHT"),
            injuries = emptyList(), focusAreas = listOf("legs", "glutes"),
        )
        val ja = recommendationService.recommend(user, request, "ja")
        assertNotEquals("diet_circuit", ja.templateCode)
        assertTrue(ja.reason.contains("日"), ja.reason)
        assertEquals(3, ja.alternatives.size)
        assertEquals(presets().first { it.code == ja.templateCode }.totalDays, ja.previewDays.size)
        assertTrue(ja.templateCode !in ja.alternatives)
        val ko = recommendationService.recommend(user, request, "ko")
        assertEquals(ja.templateCode, ko.templateCode)
        assertTrue(ko.reason.contains("추천"), ko.reason)
    }

    @Test
    fun `서비스 추천 - 미리보기는 원본 템플릿이 아니라 이 사람에게 적용한 Day 목록이다 (567)`() {
        // 2026-12-18 567(한국어·iOS·초보·주 2일): 로그 'beginner_2day (survival=0.10)' — 엔진 복원으로 어깨(+무릎) 부상·집 장비.
        // 결과 화면은 원본 beginner_2day(헬스장 종목)를 보여 줬고, 그중 90%는 실제 플랜에 들어가지 않는 종목이었다.
        val user = User(id = 567L, email = "kr@example.com", nickname = "567")
        val request = RecommendTemplateRequest(
            experienceLevel = "beginner", goals = listOf("general_fitness"),
            weeklyDays = 2, sessionDuration = 45,
            equipment = listOf("BODYWEIGHT"), injuries = listOf("shoulder", "knee"),
        )
        val out = recommendationService.recommend(user, request, "ko")
        val template = presets().first { it.code == out.templateCode }
        assertEquals(template.totalDays, out.previewDays.size, "Day 수는 템플릿과 같다")
        val gym = setOf("BARBELL", "MACHINE", "CABLE", "DUMBBELL")
        out.previewDays.forEach { day ->
            assertTrue(day.dayName.isNotBlank(), "Day ${day.dayNumber} 이름")
            assertTrue(day.exercises.isNotEmpty(), "Day ${day.dayNumber} 종목")
            assertTrue(day.estimatedDurationMinutes > 0, "Day ${day.dayNumber} 시간")
            day.exercises.forEach { ex -> assertTrue(ex.equipment !in gym, "맨몸 사용자에게 ${ex.exerciseName}(${ex.equipment})") }
            assertEquals((1..day.exercises.size).toList(), day.exercises.map { it.orderInDay })
        }
        // 원본 상세와 다르다 — 앱이 원본을 보여 주면 이 차이가 그대로 거짓말이 된다
        val raw = templateService.getTemplateDetail(out.templateCode, "ko").days.flatMap { d -> d.exercises.map { it.exerciseId } }.toSet()
        val preview = out.previewDays.flatMap { d -> d.exercises.map { it.exerciseId } }.toSet()
        assertNotEquals(raw, preview)
        // 이름도 실제 종목을 따른다 — '전신 기초 (스쿼트·벤치·풀다운)' 아래 브리지·레그 레이즈를 보여 주지 않는다
        out.previewDays.forEach { day ->
            val rawName = templateService.getTemplateDetail(out.templateCode, "ko").days.first { it.dayNumber == day.dayNumber }.dayName
            val keeps = PlanDayNames.keepsLeadLifts(out.templateCode, day.dayNumber, slugsOf(day.exercises.map { it.exerciseId }))
            assertEquals(if (keeps) rawName else PlanDayNames.withoutDetail(rawName), day.dayName, "Day ${day.dayNumber}")
        }
        assertTrue(out.previewDays.any { !it.dayName.contains("(") && !it.dayName.contains("·") }, "567 형은 주 종목이 빠진 날이 있다: ${out.previewDays.map { it.dayName }}")
    }

    @Test
    fun `서비스 추천 - 제한 없는 헬스장 사용자의 미리보기는 원본 템플릿과 Day 구성이 같다`() {
        val user = User(id = 2L, email = "gym@example.com", nickname = "gym")
        val request = RecommendTemplateRequest(
            experienceLevel = "beginner", goals = listOf("muscle_gain"), weeklyDays = 3, sessionDuration = 60,
            equipment = listOf("BARBELL", "DUMBBELL", "MACHINE", "CABLE"),
        )
        val out = recommendationService.recommend(user, request, "en")
        val raw = templateService.getTemplateDetail(out.templateCode, "en")
        assertEquals(raw.days.map { it.dayNumber }, out.previewDays.map { it.dayNumber })
        // 이름은 원본 그대로 — 단, 이 사람에게 맞추며 그 날의 주 종목이 빠졌으면(초보는 데드리프트 변형이 빠진다) 종목 부분을 뗀 이름
        raw.days.zip(out.previewDays).forEach { (r, p) ->
            val keeps = PlanDayNames.keepsLeadLifts(out.templateCode, p.dayNumber, slugsOf(p.exercises.map { it.exerciseId }))
            assertEquals(if (keeps) r.dayName else PlanDayNames.withoutDetail(r.dayName), p.dayName, "Day ${p.dayNumber}")
        }
        assertTrue(out.previewDays.all { it.exercises.size >= 3 })
    }

    @Test
    fun `서비스 추천 - 입력이 비어 있어도 기본값으로 동작한다`() {
        val user = User(id = 1L, email = "x@example.com", nickname = "x")
        val out = recommendationService.recommend(user, RecommendTemplateRequest(), null)
        assertTrue(out.templateCode.isNotBlank())
    }
}
