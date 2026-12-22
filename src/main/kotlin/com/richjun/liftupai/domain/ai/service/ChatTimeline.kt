package com.richjun.liftupai.domain.ai.service

import com.richjun.liftupai.global.time.AppTime
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * 채팅 프롬프트의 '지금'과 지난 대화 시각(둘 다 사용자 현지 시각).
 *
 * 2026-12-22 첫 유료 사용자 524(일본어): 전날 19:14 JST "プロテイン飲みます タンパク質20"(기록됨) → 이튿날 06:50
 * "プロテイン飲みました" 에 코치가 "직전에 말한 프로틴은 이미 기록됐다 … 今夜はしっかり寝て" 라고 답했다.
 * 프롬프트에 지금 시각도 대화 시각도 없어 11시간 전 대화를 방금 한 말로 읽은 것 — 사용자가 "日付変わったよ朝" 라고
 * 고쳐 줘도 한 번 더 "어젯밤 것"이라 반박하고 세 번째에야 기록했다.
 *
 * [turns] 는 대화 기록과 같은 순서(오래된 것부터)의 현지 시각. 모르면 null.
 */
data class ChatTimeline(val now: LocalDateTime, val turns: List<LocalDateTime?> = emptyList()) {

    /** 'Tue 2026-12-22 06:50 (morning)' */
    fun nowLabel(): String = "${weekday(now)} ${now.toLocalDate()} ${hm(now)} (${partOfDay(now.hour)})"

    /** 대화 줄 앞에 붙는 시각 — 오늘이면 'today 19:14', 아니면 'Mon 12-21 19:14' */
    fun turnLabel(t: LocalDateTime): String =
        if (t.toLocalDate() == now.toLocalDate()) "today ${hm(t)}"
        else "${weekday(t)} ${"%02d-%02d".format(t.monthValue, t.dayOfMonth)} ${hm(t)}"

    /**
     * 지난 대화와 지금 사이가 '다른 때'인지 — 날짜가 바뀌었거나 [GAP_HOURS] 시간 넘게 지났으면 안내 문장, 아니면 null.
     * 같은 자리에서 이어지는 대화(몇 분 간격)에는 아무 말도 붙이지 않는다.
     * [last] 는 사용자가 마지막으로 말한 때 — 그 사이 코치가 먼저 보낸 알림 글(사용자 말 없음)은 '대화가 이어짐'이 아니다.
     */
    fun gapNote(last: LocalDateTime? = turns.lastOrNull()): String? {
        if (last == null) return null
        val gap = Duration.between(last, now)
        if (gap.isNegative) return null
        val newDay = last.toLocalDate() != now.toLocalDate()
        if (!newDay && gap.toHours() < GAP_HOURS) return null
        val ago = if (gap.toHours() >= 1) "${gap.toHours()} h" else "${gap.toMinutes()} min"
        val whenLabel = if (newDay) "on an earlier day (${turnLabel(last)})" else "earlier today (${hm(last)})"
        return buildString {
            append("Time gap: the last message above was $ago ago, $whenLabel. ")
            if (newDay) append("It is a NEW DAY now. ")
            append("Whatever the user says now (ate, drank, trained, slept, feels) is about NOW unless they clearly point back to it — ")
            append("it is not the thing they mentioned before. Never answer \"that is already logged\" because of an earlier message: ")
            append("only meals listed under today's nutrition are logged today. Do not repeat or continue the earlier conversation's plans as if it were still then.")
        }
    }

    companion object {
        /** 이만큼 지나면 같은 날이라도 '다른 때'로 본다 — 서버의 같은 끼니 중복 막기(3시간)와 같은 길이 */
        const val GAP_HOURS = 3L

        /** UTC 저장 시각들 → 사용자 현지 시각의 타임라인 */
        fun of(nowUtc: LocalDateTime, turnsUtc: List<LocalDateTime?>, zone: ZoneId): ChatTimeline =
            ChatTimeline(
                now = AppTime.toUserLocalDateTime(nowUtc, zone),
                turns = turnsUtc.map { t -> t?.let { AppTime.toUserLocalDateTime(it, zone) } },
            )

        private fun weekday(t: LocalDateTime) = t.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        private fun hm(t: LocalDateTime) = "%02d:%02d".format(t.hour, t.minute)

        internal fun partOfDay(hour: Int): String = when (hour) {
            in 5..10 -> "morning"
            in 11..13 -> "midday"
            in 14..17 -> "afternoon"
            in 18..22 -> "evening"
            else -> "night"
        }
    }
}
