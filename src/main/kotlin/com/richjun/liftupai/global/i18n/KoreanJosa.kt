package com.richjun.liftupai.global.i18n

/**
 * 한국어 문구의 병기 조사 '을(를)'·'이(가)'·'은(는)'·'과(와)'·'(으)로' 를 앞 글자 받침에 맞게 하나로 고른다.
 *
 * 문구 파일은 `{0}을(를) 추천해요` 처럼 자리표시자 뒤 조사를 병기해 두었는데, 서식 결과가 그대로 사용자에게 나갔다
 * (2026-12-13 온보딩 끝 결과 화면 "초급자 2일 전신을(를) 추천해요" — 결제 화면 바로 앞).
 * 앞 글자가 한글 음절이나 숫자일 때만 바꾸고, 영문 등 받침을 모르는 글자 뒤에서는 병기를 그대로 둔다.
 */
object KoreanJosa {

    private val PAIRED = Regex("""([가-힣0-9])(을\(를\)|를\(을\)|이\(가\)|가\(이\)|은\(는\)|는\(은\)|과\(와\)|와\(과\)|\(으\)로)""")

    /** 숫자를 한국어로 읽었을 때의 받침(0 영·1 일·3 삼·6 육·7 칠·8 팔 = 받침, 2·4·5·9 = 없음), ㄹ 받침 여부 */
    private fun digitFinal(c: Char): Pair<Boolean, Boolean> = when (c) {
        '0', '3', '6' -> true to false
        '1', '7', '8' -> true to true
        else -> false to false
    }

    /** (받침 있음, 받침이 ㄹ) */
    private fun finalOf(c: Char): Pair<Boolean, Boolean> {
        if (c in '0'..'9') return digitFinal(c)
        val jong = (c.code - 0xAC00) % 28
        return (jong != 0) to (jong == 8)
    }

    fun resolve(text: String): String {
        if (!text.contains('(')) return text
        return PAIRED.replace(text) { m ->
            val prev = m.groupValues[1][0]
            val (hasFinal, isRieul) = finalOf(prev)
            val josa = when (m.groupValues[2]) {
                "을(를)", "를(을)" -> if (hasFinal) "을" else "를"
                "이(가)", "가(이)" -> if (hasFinal) "이" else "가"
                "은(는)", "는(은)" -> if (hasFinal) "은" else "는"
                "과(와)", "와(과)" -> if (hasFinal) "과" else "와"
                else -> if (hasFinal && !isRieul) "으로" else "로" // (으)로: ㄹ 받침 뒤는 '로'
            }
            "${m.groupValues[1]}$josa"
        }
    }

    /** 한국어 로캘일 때만 고른다 — ja·en 문구는 건드리지 않는다. */
    fun resolveFor(locale: String, text: String): String =
        if (locale.lowercase().startsWith("ko")) resolve(text) else text
}
