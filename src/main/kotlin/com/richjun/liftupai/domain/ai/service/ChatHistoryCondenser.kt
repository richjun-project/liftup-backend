package com.richjun.liftupai.domain.ai.service

/**
 * 대화 히스토리를 프롬프트용으로 압축한다.
 *
 * 예전: 최근 10턴을 각 400자로 잘라 넣었다 → 긴 답변(루틴)이 중간에 잘려서
 * "그거 몇 세트야?" 같은 후속 질문에 세트 수를 못 찾고 되물었다.
 * 지금: 최근 [recentTurns]턴은 원문(각 [recentLimit]자, 잘릴 때는 뒤가 아니라 앞을 보존하고 '…'),
 *       그보다 오래된 턴은 한 줄 요약(질문 요지 → 답변 첫 문장)으로 남긴다. 별도 모델 호출 없음.
 */
object ChatHistoryCondenser {

    /** [recentTimes] 는 [recent] 와 같은 순서의 현지 시각(모르면 null 또는 빈 목록) */
    data class Condensed(
        val summaryLines: List<String>,
        val recent: List<Pair<String, String>>,
        val recentTimes: List<java.time.LocalDateTime?> = emptyList(),
        /** 사용자가 마지막으로 말한 턴의 현지 시각(모르면 null) */
        val lastUserTurnAt: java.time.LocalDateTime? = null,
    )

    /** [timeline] 이 있으면 요약 줄 앞에 날짜를, 최근 턴에 시각을 붙인다(2026-12-22 — 전날 대화를 방금 한 말로 읽던 것) */
    fun condense(
        history: List<Pair<String, String>>,
        recentTurns: Int = 4,
        recentLimit: Int = 800,
        summaryUserLimit: Int = 120,
        summaryAiLimit: Int = 160,
        timeline: ChatTimeline? = null,
    ): Condensed {
        val times = timeline?.turns?.takeIf { it.size == history.size }
        val clean = history.indices
            .filter { i -> history[i].first.isNotBlank() || history[i].second.isNotBlank() }
            .map { i -> history[i] to times?.get(i) }
        val older = clean.dropLast(recentTurns)
        val recentRows = clean.takeLast(recentTurns)
        val recent = recentRows.map { (turn, _) -> cut(turn.first, recentLimit) to cut(turn.second, recentLimit) }
        val summaries = older.map { (turn, at) ->
            val q = oneLine(turn.first).let { cut(it, summaryUserLimit) }
            val ans = firstSentence(turn.second).let { cut(it, summaryAiLimit) }
            val stamp = if (at != null && timeline != null) "[${timeline.turnLabel(at)}] " else ""
            if (q.isEmpty()) "${stamp}You wrote first: \"$ans\""
            else "${stamp}User asked: \"$q\" → You answered: \"$ans\""
        }
        val lastUserAt = clean.lastOrNull { (turn, _) -> turn.first.isNotBlank() }?.second
        return Condensed(summaries, recent, if (times != null) recentRows.map { it.second } else emptyList(), lastUserAt)
    }

    fun promptBlock(c: Condensed, timeline: ChatTimeline? = null): String {
        if (c.summaryLines.isEmpty() && c.recent.isEmpty()) return ""
        return buildString {
            appendLine("## Conversation so far")
            if (c.summaryLines.isNotEmpty()) {
                appendLine("Earlier (summarized, oldest first):")
                c.summaryLines.forEach { appendLine("- $it") }
                appendLine()
            }
            if (c.recent.isNotEmpty()) {
                appendLine("Most recent turns (verbatim, oldest first${if (c.recentTimes.isNotEmpty() && timeline != null) ", [user's local time]" else ""}):")
                c.recent.forEachIndexed { i, (u, a) ->
                    val at = c.recentTimes.getOrNull(i)
                    val stamp = if (at != null && timeline != null) " [${timeline.turnLabel(at)}]" else ""
                    if (u.isNotBlank()) appendLine("User$stamp: $u")
                    else if (stamp.isNotEmpty()) appendLine("(You wrote first$stamp)")
                    if (a.isNotBlank()) appendLine("You: $a")
                }
            }
            appendLine()
            timeline?.gapNote(c.lastUserTurnAt ?: timeline.turns.lastOrNull())?.let { appendLine(it); appendLine() }
            appendLine("Follow-up rule: \"this\", \"that routine\", \"저거\", \"그거\", \"それ\" refer to YOUR most recent answer above. " +
                "If the question can be answered from the history (sets, reps, calories, exercise names), answer it directly — never ask what they mean.")
        }.trim()
    }

    private fun cut(s: String, limit: Int): String {
        val t = s.trim()
        return if (t.length <= limit) t else t.take(limit - 1) + "…"
    }

    private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ").trim()

    private fun firstSentence(s: String): String {
        val one = oneLine(s).replace(Regex("\\*\\*|__|#+ "), "")
        val m = Regex("^(.+?[.!?。！？])(\\s|$)").find(one)
        return m?.groupValues?.get(1) ?: one
    }
}
