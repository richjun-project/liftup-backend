package com.richjun.liftupai.global.ratelimit

import com.richjun.liftupai.global.security.CustomUserDetails
import jakarta.servlet.DispatcherType
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** AI 를 부르는 요청의 사용자별 속도 제한(1분·1시간·24시간). 적용 경로는 WebMvcConfig. 넘으면 429 + Retry-After(초) + WARN 로그. */
@Component
class RateLimitInterceptor(
    private val rateLimitProperties: RateLimitProperties
) : HandlerInterceptor {

    private data class UserBucket(
        val timestamps: ArrayDeque<Long> = ArrayDeque(),
        val lock: ReentrantLock = ReentrantLock()
    )

    private val log = LoggerFactory.getLogger(javaClass)

    /** (사용자, 종류)별 — 식단·플랜은 채팅 한도를 깎지 않고 채팅도 그 한도를 깎지 않는다 */
    private val buckets = ConcurrentHashMap<Pair<Long, String>, UserBucket>()

    override fun preHandle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any
    ): Boolean {
        if (request.method == "OPTIONS") return true
        // 비동기 응답(SSE)의 재디스패치는 같은 요청이다
        if (request.dispatcherType == DispatcherType.ASYNC) return true

        val userId = getCurrentUserId() ?: return true
        val (kind, limit) = when {
            request.requestURI.endsWith("/api/nutrition/analyze-meal") -> "meal" to rateLimitProperties.meal
            request.requestURI.contains("/api/v2/plans/generate-ai") -> "plan" to rateLimitProperties.plan
            else -> "chat" to rateLimitProperties.chat
        }
        val bucket = buckets.computeIfAbsent(userId to kind) { UserBucket() }

        return bucket.lock.withLock {
            val now = System.currentTimeMillis()
            val timestamps = bucket.timestamps

            // 24시간 이상 된 기록 제거 (앞에서부터 제거 — 시간순 정렬)
            val oneDayAgo = now - 86_400_000L
            while (timestamps.isNotEmpty() && timestamps.peekFirst() < oneDayAgo) {
                timestamps.pollFirst()
            }

            val oneMinuteAgo = now - 60_000L
            val oneHourAgo = now - 3_600_000L

            val countLastMinute = timestamps.count { it >= oneMinuteAgo }
            val countLastHour = timestamps.count { it >= oneHourAgo }
            val countLastDay = timestamps.size

            val retryAfterSeconds = when {
                countLastMinute >= limit.perMinute -> {
                    val oldest = timestamps.first { it >= oneMinuteAgo }
                    ((oldest + 60_000L - now) / 1000).coerceAtLeast(1)
                }
                countLastHour >= limit.perHour -> {
                    val oldest = timestamps.first { it >= oneHourAgo }
                    ((oldest + 3_600_000L - now) / 1000).coerceAtLeast(1)
                }
                countLastDay >= limit.perDay -> {
                    val oldest = timestamps.peekFirst()!!
                    ((oldest + 86_400_000L - now) / 1000).coerceAtLeast(1)
                }
                else -> null
            }

            if (retryAfterSeconds != null) {
                log.warn(
                    "[RATE-LIMIT] user={} {} blocked for {}s (1m={}, 1h={}, 24h={})",
                    userId, request.requestURI, retryAfterSeconds, countLastMinute, countLastHour, countLastDay
                )
                response.setHeader("Retry-After", retryAfterSeconds.toString())
                response.setHeader("X-RateLimit-Remaining", "0")
                response.status = HttpStatus.TOO_MANY_REQUESTS.value()
                response.contentType = "application/json;charset=UTF-8"
                response.writer.write(
                    """{"success":false,"error":{"code":"RATE_LIMIT","message":"${rateLimitMessage(request)}"}}"""
                )
                return@withLock false
            }

            timestamps.addLast(now)

            val remaining = minOf(
                limit.perMinute - countLastMinute - 1,
                limit.perHour - countLastHour - 1,
                limit.perDay - countLastDay - 1
            ).coerceAtLeast(0)
            response.setHeader("X-RateLimit-Remaining", remaining.toString())

            true
        }
    }

    /** 1시간마다 비활성 사용자 버킷 정리 */
    @Scheduled(fixedRate = 3_600_000)
    fun evictStaleBuckets() {
        val cutoff = System.currentTimeMillis() - 86_400_000L
        buckets.entries.removeIf { (_, bucket) ->
            bucket.lock.withLock {
                bucket.timestamps.isEmpty() || (bucket.timestamps.peekLast() ?: 0) < cutoff
            }
        }
    }

    private fun getCurrentUserId(): Long? {
        val auth = SecurityContextHolder.getContext().authentication ?: return null
        val principal = auth.principal
        if (principal is CustomUserDetails) {
            return principal.getId()
        }
        return null
    }
}
