package com.richjun.liftupai.domain.user.service

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

/**
 * 온보딩 저장 직후 앱이 보내는 '빈 부상 목록'을 무시한다(2026-12-10).
 *
 * 앱(2026-03 ~ 1.1.65)은 온보딩 저장(POST /api/users/onboarding · POST /api/auth/device/register) 1초 뒤
 * PUT /api/users/profile 을 한 번 더 보낸다. 그 본문의 injuries 는 기기에 만든 프로필 값인데, 그 프로필을 만들 때
 * 부상 답을 빠뜨려 늘 [] 였다 → 서버가 방금 저장한 부상을 지웠고, 곧이어 적용되는 템플릿 플랜(`injuries=[]`)·
 * 추천 필터·트레이너 안전 규칙이 모두 부상을 몰랐다. 90일 동안 온보딩에서 부상을 고른 실사용자 10명 중 9명이 이랬다.
 *
 * 온보딩 저장 뒤 [WINDOW_MS] 안의 PUT 이 부상을 **전부 비우는** 경우만 무시한다 — 부상을 바꾸는(비어 있지 않은) 요청,
 * 창 밖 요청, AI 트레이너 도구(서비스를 직접 부름)는 그대로 반영된다. 서버 1대·창이 짧아 메모리로 충분하다.
 */
@Component
class OnboardingInjuryGuard {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val onboardedAt = ConcurrentHashMap<Long, Long>()

    internal var clock: () -> Long = System::currentTimeMillis

    fun markOnboarded(userId: Long) {
        val now = clock()
        onboardedAt.entries.removeIf { now - it.value > WINDOW_MS }
        onboardedAt[userId] = now
    }

    /** 온보딩 직후의 '부상 전부 비우기'면 true — 호출한 쪽은 부상을 건드리지 않는다. */
    fun shouldIgnoreInjuryClear(userId: Long, requested: List<String>?): Boolean {
        if (requested == null || requested.isNotEmpty()) return false
        val at = onboardedAt[userId] ?: return false
        val ignore = clock() - at <= WINDOW_MS
        if (ignore) logger.info("[Onboarding] kept onboarding injuries: empty injuries in profile PUT right after onboarding ignored user={}", userId)
        return ignore
    }

    companion object {
        const val WINDOW_MS = 10 * 60 * 1000L
    }
}
