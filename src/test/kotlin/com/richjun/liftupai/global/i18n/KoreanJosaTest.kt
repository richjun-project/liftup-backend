package com.richjun.liftupai.global.i18n

import com.richjun.liftupai.domain.notification.util.NotificationLocalization
import com.richjun.liftupai.domain.workout.util.WorkoutLocalization
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class KoreanJosaTest {

    @Test
    fun `받침에 맞춰 병기 조사를 하나로 고른다`() {
        assertEquals("초급자 2일 전신을 추천해요", KoreanJosa.resolve("초급자 2일 전신을(를) 추천해요"))
        assertEquals("다이어트 서킷을 추천해요", KoreanJosa.resolve("다이어트 서킷을(를) 추천해요"))
        assertEquals("하체·둔근 집중을 추천해요", KoreanJosa.resolve("하체·둔근 집중을(를) 추천해요"))
        assertEquals("맨몸 홈트 상급 상하체를 추천해요", KoreanJosa.resolve("맨몸 홈트 상급 상하체을(를) 추천해요"))
        assertEquals("코치가", KoreanJosa.resolve("코치이(가)"))
        assertEquals("플랜은", KoreanJosa.resolve("플랜은(는)"))
        assertEquals("하체와", KoreanJosa.resolve("하체과(와)"))
    }

    @Test
    fun `(으)로 - ㄹ 받침과 받침 없음은 '로', 그 밖의 받침은 '으로'`() {
        assertEquals("저녁으로", KoreanJosa.resolve("저녁(으)로"))
        assertEquals("상하체 분할로", KoreanJosa.resolve("상하체 분할(으)로"))
        assertEquals("스파르타로", KoreanJosa.resolve("스파르타(으)로"))
        assertEquals("18:30으로", KoreanJosa.resolve("18:30(으)로"))
        assertEquals("7시 1로", KoreanJosa.resolve("7시 1(으)로"))
    }

    @Test
    fun `받침을 모르는 글자 뒤와 다른 언어는 건드리지 않는다`() {
        assertEquals("PPL을(를) 추천해요", KoreanJosa.resolve("PPL을(를) 추천해요"))
        assertEquals("Spartan(으)로", KoreanJosa.resolveFor("en", "Spartan(으)로"))
        assertEquals("괄호(메모) 그대로", KoreanJosa.resolve("괄호(메모) 그대로"))
    }

    @Test
    fun `메시지 함수가 한국어 서식 결과에 적용된다`() {
        val reason = WorkoutLocalization.message("template.reco.reason", "ko", "초급자 2일 전신", "")
        assertEquals("초급자 2일 전신을 추천해요.", reason.trim())
        assertEquals("플랜을 상하체 분할로 바꿨어요.", WorkoutLocalization.message("coach.action.plan_changed", "ko", "상하체 분할"))
        assertFalse(NotificationLocalization.message("pt.schedule.updated", "ko", "스파르타").contains("(으)"))
        // 일본어·영어 문구는 그대로
        assertEquals(WorkoutLocalization.message("template.reco.reason", "ja", "X", "").contains("おすすめ"), true)
    }
}
