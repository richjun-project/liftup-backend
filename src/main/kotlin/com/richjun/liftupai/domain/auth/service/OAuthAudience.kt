package com.richjun.liftupai.domain.auth.service

import org.slf4j.LoggerFactory

/**
 * 소셜 토큰의 대상(aud · app_id) 확인. 운영 값이 확인되기 전까지는 enforce=false 로 두고 로그만 본다(2026-12-23).
 * client id·app id 는 공개 값이라 로그에 남겨도 된다. 토큰은 남기지 않는다.
 */
object OAuthAudience {
    private val log = LoggerFactory.getLogger(OAuthAudience::class.java)

    fun parse(list: String): Set<String> = list.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    /** 통과시키면 true. 안 맞아도 enforce 가 아니면 true */
    fun allows(provider: String, audience: String?, allowed: Set<String>, enforce: Boolean): Boolean {
        if (audience != null && audience in allowed) return true
        if (enforce) {
            log.warn("[AUTH-AUD] provider={} aud={} (rejected)", provider, audience)
            return false
        }
        log.warn("[AUTH-AUD] provider={} aud={} (would reject)", provider, audience)
        return true
    }
}
