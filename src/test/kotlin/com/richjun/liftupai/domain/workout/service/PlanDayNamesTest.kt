package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.workout.util.WorkoutLocalization
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 템플릿 Day 이름은 그 날의 주 종목을 부른다. 주 종목이 빠진 날은 종목 부분을 뗀 이름을 쓴다(2026-12-20, 활성 템플릿 플랜 72개 중 37개).
 */
class PlanDayNamesTest {

    private val locales = listOf("ko", "ja", "en")

    /** 템플릿 Day 이름에 나오는 종목·동작 낱말(세 언어) — 떼고 난 이름에 남으면 안 된다 */
    private val EXERCISE_WORDS = listOf(
        "스쿼트", "벤치", "데드", "런지", "레그프레스", "로우", "풀다운", "프레스", "힙쓰러스트", "푸시업", "인클라인", "디클라인",
        "오버헤드", "힌지", "코사크", "루마니안", "레이즈",
        "スクワット", "ベンチ", "デッドリフト", "ランジ", "レッグプレス", "ロウ", "プルダウン", "プレス", "ヒップスラスト", "プッシュアップ",
        "腕立て", "インクライン", "デクライン", "オーバーヘッド", "ヒンジ", "コサック", "ルーマニアン", "サイドレイズ", "押す", "引く",
        "Squat", "Bench", "Deadlift", "Lunge", "Leg Press", "Row", "Pulldown", "Hip Thrust", "Push-up", "Incline", "Decline",
        "Overhead", "Hinge", "Cossack", "RDL", "Romanian", "Lateral Raise",
    )

    private fun allNames(): List<Triple<PresetTemplate, PresetDay, Map<String, String>>> =
        PresetTemplates.ALL.flatMap { t ->
            t.days.map { d ->
                Triple(t, d, locales.associateWith { loc ->
                    WorkoutLocalization.maybeMessage("template.${t.code}.day.${d.dayNumber}.name", loc) ?: d.dayName
                })
            }
        }

    @Test
    fun `종목 부분 떼기 - 실제 사례`() {
        // 494: 하체 날인데 스쿼트가 없었다
        assertEquals("하체", PlanDayNames.withoutDetail("하체 스쿼트·레그프레스"))
        assertEquals("下半身", PlanDayNames.withoutDetail("下半身 スクワット・レッグプレス"))
        assertEquals("Lower Body", PlanDayNames.withoutDetail("Lower Body: Squat & Leg Press"))
        // 561: 맨몸 전신 A 에 스쿼트가 없었다
        assertEquals("맨몸 전신 A", PlanDayNames.withoutDetail("맨몸 전신 A (스쿼트·밀기)"))
        assertEquals("自重全身A", PlanDayNames.withoutDetail("自重全身A（スクワット・押す）"))
        assertEquals("Bodyweight Full Body A", PlanDayNames.withoutDetail("Bodyweight Full Body A (Squat & Push)"))
        // 567: 초급 전신(스쿼트·벤치·풀다운)이 맨몸·부상으로 브리지·레그 레이즈가 됐다
        assertEquals("全身基礎", PlanDayNames.withoutDetail("全身基礎(スクワット・ベンチ・プルダウン)"))
        // 종목과 부위가 섞이면 뗀다
        assertEquals("상체", PlanDayNames.withoutDetail("상체 벤치·로우·어깨"))
        assertEquals("Upper", PlanDayNames.withoutDetail("Upper: Bench, Row, Shoulders (Volume)"))
        assertEquals("상체·코어", PlanDayNames.withoutDetail("상체·코어 (풀다운·푸시업)"))
        // 부위·꼬리표만이면 종목이 바뀌어도 맞는 말이라 남긴다(다 떼면 '맨몸'·'홈트'만 남는다)
        assertEquals("당기기 등·이두·후면 (고중량)", PlanDayNames.withoutDetail("당기기 등·이두·후면 (고중량)"))
        assertEquals("Push: Chest, Shoulders, Triceps (Heavy)", PlanDayNames.withoutDetail("Push: Chest, Shoulders, Triceps (Heavy)"))
        assertEquals("맨몸 둔근·코어", PlanDayNames.withoutDetail("맨몸 둔근·코어"))
        assertEquals("ホーム 上半身・体幹", PlanDayNames.withoutDetail("ホーム 上半身・体幹"))
        // 종목을 부르지 않는 이름은 그대로
        assertEquals("맨몸 전신 서킷", PlanDayNames.withoutDetail("맨몸 전신 서킷"))
        assertEquals("Bodyweight Glutes & Core", PlanDayNames.withoutDetail("Bodyweight Glutes & Core"))
        assertEquals("Home Upper Body & Core", PlanDayNames.withoutDetail("Home Upper Body & Core"))
    }

    @Test
    fun `종목 부분 떼기 - 모든 템플릿 Day 이름 세 언어가 비지 않고 괄호·목록이 남지 않는다`() {
        allNames().forEach { (t, d, names) ->
            names.forEach { (loc, name) ->
                val short = PlanDayNames.withoutDetail(name)
                val where = "${t.code} Day ${d.dayNumber} $loc '$name' → '$short'"
                assertTrue(short.isNotBlank(), where)
                assertTrue(short.length <= name.length, where)
                // 종목 이름은 하나도 남지 않는다(부위 이름은 남아도 된다)
                EXERCISE_WORDS.forEach { w -> assertFalse(short.contains(w, ignoreCase = true), "'$w' 가 남음: $where") }
                assertTrue(short.length >= 2, where)
                assertEquals(short, PlanDayNames.withoutDetail(short), "두 번 떼도 같다: $where")
            }
        }
    }

    @Test
    fun `주 종목 판정 - 템플릿 그대로면 이름을 그대로 쓴다`() {
        allNames().forEach { (t, d, names) ->
            val slugs = d.exercises.map { it.slug }
            assertTrue(PlanDayNames.keepsLeadLifts(t.code, d.dayNumber, slugs), "${t.code} Day ${d.dayNumber}")
            names.values.forEach { assertEquals(it, PlanDayNames.forDay(t.code, d.dayNumber, it, slugs)) }
        }
    }

    @Test
    fun `주 종목 판정 - 복합 운동이 빠지면 떼고, 보조 운동만 빠지면 그대로`() {
        val t = PresetTemplates.ALL.first { it.code == "home_bodyweight_intermediate" }
        val day1 = t.days.first { it.dayNumber == 1 }
        val name = "Bodyweight Full Body A (Squat & Push)"
        // 561(허리 부상): 불가리안 스플릿 스쿼트가 빠지고 덤벨 카프 레이즈가 들어왔다
        val noSquat = day1.exercises.map { it.slug }.filter { it != "bulgarian-split-squat" } + "dumbbell-standing-calf-raise"
        assertEquals("Bodyweight Full Body A", PlanDayNames.forDay(t.code, 1, name, noSquat))
        // 시간 맞춤으로 보조 운동(dead-bug)만 빠졌으면 이름은 여전히 맞다
        val noAccessory = day1.exercises.map { it.slug }.filter { it != "dead-bug" }
        assertEquals(name, PlanDayNames.forDay(t.code, 1, name, noAccessory))
        // 순서·중복은 상관없다
        assertEquals(name, PlanDayNames.forDay(t.code, 1, name, day1.exercises.map { it.slug }.reversed() + "dead-bug"))
    }

    @Test
    fun `모르는 템플릿·Day·종목 목록 없음이면 이름을 건드리지 않는다`() {
        assertEquals("Leg Day (Squat)", PlanDayNames.forDay("no_such_template", 1, "Leg Day (Squat)", emptyList()))
        assertEquals("Leg Day (Squat)", PlanDayNames.forDay("home_bodyweight_intermediate", 9, "Leg Day (Squat)", emptyList()))
        assertEquals("Leg Day (Squat)", PlanDayNames.forDay("home_bodyweight_intermediate", 1, "Leg Day (Squat)", null))
        assertEquals("Leg Day (Squat)", PlanDayNames.forDay(null, 1, "Leg Day (Squat)", emptyList()))
    }
}
