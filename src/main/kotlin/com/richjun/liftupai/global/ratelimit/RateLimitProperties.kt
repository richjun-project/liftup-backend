package com.richjun.liftupai.global.ratelimit

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "rate-limit")
class RateLimitProperties {
    var chat: ChatRateLimit = ChatRateLimit()
    var search: SearchRateLimit = SearchRateLimit()
    var meal: ChatRateLimit = ChatRateLimit(5, 20, 40)
    var plan: ChatRateLimit = ChatRateLimit(4, 12, 30)

    /** 운동 검색·제안·추천·대체 운동: 사용자별 분당 요청 수 */
    class SearchRateLimit {
        var perMinute: Int = 120
    }

    /** AI 를 부르는 요청의 사용자별 한도. chat: 채팅·자세 분석·맞춤 추천, meal: 식단 사진 분석, plan: AI 플랜 만들기 */
    class ChatRateLimit(var perMinute: Int = 20, var perHour: Int = 120, var perDay: Int = 300)
}
