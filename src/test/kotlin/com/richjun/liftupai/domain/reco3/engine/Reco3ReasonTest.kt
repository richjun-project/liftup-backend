package com.richjun.liftupai.domain.reco3.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 이유 문장(DESIGN 7.5): 14개 코드 × ko / en / ja. */
class Reco3ReasonTest {
    private val params = mapOf(
        "load" to "42.5kg", "prevLoad" to "40kg", "base" to "45kg", "reps" to "12", "target" to "10", "hi" to "13", "lo" to "10",
        "weeks" to "6", "pct" to "10", "source" to "바벨 벤치프레스", "sourceLoad" to "40kg", "exercise" to "무릎 푸시업", "part" to "하체를",
    )
    private val variants = listOf(null, "bw", "hold", "bw_top", "hold_top", "quiet", "top", "bw_tempo", "bw_up", "hold_up", "by_reps", "no_lower",
        "bw_down", "bw_tempo_off", "working", "working_max", "plan_time", "same", "partial")
    private val langs = listOf("ko", "en", "ja")

    private fun text(code: ReasonCode, variant: String?, lang: String) =
        ReasonText.build(code, if (variant == null) params else params + ("variant" to variant), lang).text

    @Test
    fun `모든 코드와 변형이 세 언어에서 빈 곳 없는 문장이 된다`() {
        for (code in ReasonCode.values()) for (v in variants) for (lang in langs) {
            val t = text(code, v, lang)
            assertTrue(t.isNotBlank(), "$code/$v/$lang")
            assertTrue(!t.contains("null") && !t.contains("{") && !t.contains("$") && !t.contains("  "), "$code/$v/$lang: $t")
            assertTrue(t.length <= 110, "$code/$v/$lang: $t")
        }
    }

    @Test
    fun `코드는 정확히 14개`() {
        assertEquals(14, ReasonCode.values().size)
    }

    @Test
    fun `한국어는 한글, 일본어는 가나가 들어 있고 영어에는 없다`() {
        for (code in ReasonCode.values()) {
            assertTrue(text(code, null, "ko").any { it in '가'..'힣' }, "$code ko")
            assertTrue(text(code, null, "ja").any { it in '぀'..'ヿ' }, "$code ja")
            val en = ReasonText.build(code, params + mapOf("source" to "Barbell Bench Press", "exercise" to "Knee Push-up", "part" to "lower-body work"), "en").text
            assertTrue(en.none { it in '가'..'힣' || it in '\u3040'..'\u30ff' }, "$code en: $en")
        }
    }

    @Test
    fun `언어 판정 — 지역이 붙어도 되고 모르는 언어는 영어`() {
        assertEquals("ko", ReasonText.lang("ko-KR"))
        assertEquals("ja", ReasonText.lang("JA"))
        assertEquals("en", ReasonText.lang("en-GB"))
        assertEquals("en", ReasonText.lang("es-MX"))
        assertEquals("en", ReasonText.lang(null))
        assertEquals(text(ReasonCode.EASY_UP, null, "en"), text(ReasonCode.EASY_UP, null, "de"))
    }

    @Test
    fun `설계 문서의 문장 그대로`() {
        assertEquals("지난번에 힘들었으니 같은 무게로 한 번 더", text(ReasonCode.HARD_HOLD, null, "ko"))
        assertEquals("3번 연속 막혔어요 → 10% 낮춰 다시 쌓아 올려요", text(ReasonCode.STALL_RESET, null, "ko"))
        assertEquals("지난번 12회까지 했어요. 오늘 10회에 다시 도전", text(ReasonCode.RETRY, null, "ko"))
        assertEquals("지난번 42.5kg × 12회 성공 → 오늘은 10회", text(ReasonCode.PROGRESS_REPS, null, "ko"))
    }

    @Test
    fun `숫자는 엔진이 정한 값이 그대로 문장과 params 에 들어간다`() {
        val r = ReasonText.build(ReasonCode.PROGRESS_LOAD, params, "ko")
        assertEquals(ReasonCode.PROGRESS_LOAD, r.code)
        assertEquals(params, r.params)
        assertTrue(r.text.contains("42.5kg") && r.text.contains("13회") && r.text.contains("10회"), r.text)
        assertTrue(text(ReasonCode.RETURN_AFTER_BREAK, null, "ko").let { it.contains("6주") && it.contains("10%") && it.contains("45kg") })
        assertTrue(text(ReasonCode.TRANSFER, null, "ko").let { it.contains("바벨 벤치프레스") && it.contains("40kg") })
        assertTrue(text(ReasonCode.CATCH_UP, null, "ko").let { it.contains("하체를") && it.contains("6주") && it.contains("무릎 푸시업") })
    }

    @Test
    fun `버티기 동작은 회가 아니라 초로 말한다`() {
        assertTrue(text(ReasonCode.PROGRESS_REPS, "hold", "ko").contains("초"))
        assertTrue(text(ReasonCode.PROGRESS_REPS, "bw", "ko").contains("회"))
        assertNotEquals(text(ReasonCode.PROGRESS_REPS, "hold", "en"), text(ReasonCode.PROGRESS_REPS, "bw", "en"))
    }

    @Test
    fun `Day 이유도 세 언어로 나온다`() {
        for (code in DayReasonCode.values()) for (lang in langs) {
            val r = ReasonText.day(code, lang, day = "하체 A", other = "상체 A")
            assertEquals(code, r.code)
            assertTrue(r.text.isNotBlank() && !r.text.contains("null"), "$code/$lang")
        }
        assertEquals("지난번 상체 A 다음 순서예요", ReasonText.day(DayReasonCode.NEXT_IN_ROTATION, "ko", "하체 A", "상체 A").text)
    }

    @Test
    fun `부위 이름`() {
        assertEquals("하체를", ReasonText.part("LOWER", "ko"))
        assertEquals("하체를", ReasonText.part("legs", "ko"))
        assertEquals("상체를", ReasonText.part("UPPER", "ko"))
        assertEquals("下半身を", ReasonText.part("LOWER", "ja"))
        assertEquals("pull work", ReasonText.part("PULL", "en"))
        assertTrue(ReasonText.part("ARMS", "ko").isNotBlank())
    }

    @Test
    fun `엔진이 내는 모든 처방의 이유에는 코드와 문장이 있다(대표 기록 전 구간)`() {
        val seen = HashSet<ReasonCode>()
        for (sid in CeoHistory.sessionDates.keys.sorted()) for (lang in langs) {
            val input = CeoHistory.inputBefore(sid).let { it.copy(profile = it.profile.copy(locale = lang)) }
            for (exId in CeoHistory.sets.filter { it.sessionId == sid }.map { it.exerciseId }.distinct()) {
                val r = Reco3.exercise(input, exId).reason
                seen += r.code
                assertTrue(r.text.isNotBlank() && !r.text.contains("null") && !r.text.contains("kg ×  "), "$sid/$exId/$lang: ${r.text}")
                assertTrue(Regex("\\d").containsMatchIn(r.text) || r.code in setOf(ReasonCode.COLD_START, ReasonCode.HARD_HOLD, ReasonCode.RETURN_UP), "$sid/$exId: ${r.text}")
            }
        }
        assertTrue(seen.containsAll(listOf(ReasonCode.COLD_START, ReasonCode.PROGRESS_REPS, ReasonCode.RETURN_AFTER_BREAK)), "$seen")
    }
}
