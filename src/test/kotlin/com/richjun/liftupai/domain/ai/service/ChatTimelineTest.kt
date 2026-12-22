package com.richjun.liftupai.domain.ai.service

import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.user.entity.PTStyle
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 2026-12-22 첫 유료 사용자 524(일본어, Asia/Tokyo): 12-21 19:14 JST "プロテイン飲みます タンパク質20"(기록됨) →
 * 12-22 06:50 JST "プロテイン飲みました" 에 코치가 "직전에 말한 프로틴은 이미 기록됐다 … 今夜はしっかり寝て".
 * 프롬프트에 지금 시각도 대화 시각도 없었다 — 이 테스트들은 그 정보가 프롬프트에 들어가는지 지킨다.
 */
class ChatTimelineTest {

    private val tokyo = ZoneId.of("Asia/Tokyo")
    // 운영 저장 시각(UTC) 그대로
    private val eveningProteinUtc = LocalDateTime.of(2026, 12, 21, 10, 14, 52)
    private val nextMorningUtc = LocalDateTime.of(2026, 12, 21, 21, 50, 7)

    private val history = listOf(
        "これで記録して" to "白米抜きの定食を約710 kcalとして記録したぞ。",
        "プロテイン飲みますタンパク質20" to "プロテイン（タンパク質20g、約100 kcal）を間食として記録したぞ！しっかり休養を取れ！",
    )
    private val historyAtUtc = listOf(LocalDateTime.of(2026, 12, 21, 10, 3, 40), eveningProteinUtc)

    @Test
    @DisplayName("UTC 저장 시각을 사용자 현지 시각으로 — 지금 줄은 요일·날짜·시각·때")
    fun nowInUserZone() {
        val t = ChatTimeline.of(nextMorningUtc, historyAtUtc, tokyo)
        assertThat(t.nowLabel()).isEqualTo("Tue 2026-12-22 06:50 (morning)")
        assertThat(t.turnLabel(t.turns.last()!!)).isEqualTo("Mon 12-21 19:14")
        assertThat(t.turnLabel(LocalDateTime.of(2026, 12, 22, 6, 30))).isEqualTo("today 06:30")
    }

    @Test
    @DisplayName("524 형: 날이 바뀌었으면 '새 날 — 지금 말한 것은 지금 일, 예전 말로 이미 기록됐다고 하지 말 것'")
    fun newDayGapNote() {
        val t = ChatTimeline.of(nextMorningUtc, historyAtUtc, tokyo)
        val note = t.gapNote()
        assertThat(note).isNotNull
        assertThat(note).contains("11 h ago").contains("NEW DAY").contains("Mon 12-21 19:14")
            .contains("Never answer \"that is already logged\" because of an earlier message")
    }

    @Test
    @DisplayName("같은 자리에서 이어지는 대화(몇 분 간격)엔 간격 안내가 없다, 같은 날이라도 3시간 넘으면 있다")
    fun gapThresholds() {
        val lastUtc = LocalDateTime.of(2026, 12, 21, 10, 0)
        assertThat(ChatTimeline.of(lastUtc.plusMinutes(20), listOf(lastUtc), tokyo).gapNote()).isNull()
        val later = ChatTimeline.of(lastUtc.plusHours(4), listOf(lastUtc), tokyo).gapNote()
        assertThat(later).contains("4 h ago").contains("earlier today (19:00)").doesNotContain("NEW DAY")
        // 시각을 모르면(옛 호출) 아무것도 안 붙는다
        assertThat(ChatTimeline.of(lastUtc, emptyList(), tokyo).gapNote()).isNull()
    }

    @Test
    @DisplayName("대화 기록의 각 턴 앞에 현지 시각, 끝에 간격 안내 — 시각이 없으면 예전과 똑같다")
    fun historyBlockStamps() {
        val t = ChatTimeline.of(nextMorningUtc, historyAtUtc, tokyo)
        val block = ChatHistoryCondenser.promptBlock(ChatHistoryCondenser.condense(history, timeline = t), t)
        assertThat(block).contains("User [Mon 12-21 19:14]: プロテイン飲みますタンパク質20")
            .contains("User [Mon 12-21 19:03]: これで記録して")
            .contains("Time gap: the last message above was 11 h ago")
        assertThat(block.indexOf("Time gap")).isGreaterThan(block.indexOf("プロテイン飲みますタンパク質20"))

        val old = ChatHistoryCondenser.promptBlock(ChatHistoryCondenser.condense(history))
        assertThat(old).contains("User: プロテイン飲みますタンパク質20").doesNotContain("Time gap").doesNotContain("[Mon")
    }

    @Test
    @DisplayName("사이에 코치가 먼저 보낸 아침 알림이 있어도 간격은 '사용자가 마지막으로 말한 때'로 잰다")
    fun proactiveMessageDoesNotHideGap() {
        val proactiveUtc = LocalDateTime.of(2026, 12, 21, 21, 30) // 06:30 JST 코치 알림(사용자 말 없음)
        val h = history + ("" to "おはよう、ナブラ。今日は休養日だ。")
        val t = ChatTimeline.of(nextMorningUtc, historyAtUtc + proactiveUtc, tokyo)
        val block = ChatHistoryCondenser.promptBlock(ChatHistoryCondenser.condense(h, timeline = t), t)
        assertThat(block).contains("(You wrote first [today 06:30])").contains("NEW DAY")
    }

    @Test
    @DisplayName("요약된 옛 턴에도 날짜가 붙는다")
    fun summarizedTurnsStamped() {
        val long = (1..6).map { "질문$it" to "답$it." }
        val times = (1..6).map { LocalDateTime.of(2026, 12, 20, 1, it) }
        val t = ChatTimeline.of(nextMorningUtc, times, tokyo)
        val c = ChatHistoryCondenser.condense(long, timeline = t)
        assertThat(c.summaryLines.first()).startsWith("[Sun 12-20 10:01] User asked")
        assertThat(c.recentTimes).hasSize(4)
    }

    @Test
    @DisplayName("채팅 프롬프트 맨 앞(하드 규칙 앞)에 '## Now' — 시각이 없으면 그 절이 없다")
    fun promptHasNowSection() {
        val service = GeminiAIService(
            mock(com.fasterxml.jackson.databind.ObjectMapper::class.java),
            mock(com.richjun.liftupai.domain.user.repository.UserProfileRepository::class.java),
            mock(com.richjun.liftupai.domain.user.repository.UserSettingsRepository::class.java),
            mock(com.richjun.liftupai.domain.nutrition.service.NutritionContextService::class.java),
        )
        val user = User(id = 524L, email = "t@example.com", nickname = "ナブラ")
        val t = ChatTimeline.of(nextMorningUtc, historyAtUtc, tokyo)
        val p = service.buildChatPrompt("プロテイン飲みました", user.nickname, PTStyle.SPARTAN, "ja", null, history = history, timeline = t)
        assertThat(p).contains("## Now").contains("User's local time now: Tue 2026-12-22 06:50 (morning).")
            .contains("User [Mon 12-21 19:14]: プロテイン飲みますタンパク質20").contains("NEW DAY")
        assertThat(p.indexOf("## Now")).isLessThan(p.indexOf("## User Profile"))

        val without = service.buildChatPrompt("プロテイン飲みました", user.nickname, PTStyle.SPARTAN, "ja", null, history = history)
        assertThat(without).doesNotContain("## Now").doesNotContain("Time gap")
    }
}
