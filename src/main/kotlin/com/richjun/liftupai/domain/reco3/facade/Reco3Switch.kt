package com.richjun.liftupai.domain.reco3.facade

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/** 운동 추천 엔진 모드. V2 = 지금 그대로, SHADOW = 응답은 v2 + v3 비교 기록, V3 = 엔진 처방. */
enum class Reco3Mode { V2, SHADOW, V3 }

/**
 * 추천 엔진 스위치(application.yml `reco.engine`, `reco.v3.users`).
 * - 기본은 v2. 모르는 값도 v2 로 본다(WARN 한 번) — 설정 실수로 v3 가 켜지는 일은 없다.
 * - `reco.v3.users` 에 적힌 사용자는 engine 이 v2/shadow 여도 v3.
 * - 되돌리기 = RECO_ENGINE=v2, RECO_V3_USERS 비우고 재시작. v2 경로는 v3 테이블·컬럼을 읽지 않는다.
 */
@Component
class Reco3Switch(
    @Value("\${reco.engine:v2}") private val configuredEngine: String,
    @Value("\${reco.v3.users:}") private val configuredUsers: String,
) {
    private val log = LoggerFactory.getLogger(Reco3Switch::class.java)

    @Volatile private var engine: Reco3Mode = parseEngine(configuredEngine)
    @Volatile private var users: Set<Long> = parseUsers(configuredUsers)

    init {
        if (engine != Reco3Mode.V2 || users.isNotEmpty()) log.info("[RECO3] engine={} v3Users={}", engine, users.size)
    }

    /** 이 사용자에게 적용할 모드. 사용자를 모르면(null) 전체 모드. */
    fun modeFor(userId: Long?): Reco3Mode = if (userId != null && userId in users) Reco3Mode.V3 else engine

    fun isV3(userId: Long?): Boolean = modeFor(userId) == Reco3Mode.V3

    fun globalMode(): Reco3Mode = engine

    /** 테스트 전용: 설정을 바꿔 끼운다. 반드시 [reset] 으로 되돌린다. */
    internal fun override(engineValue: String, usersValue: String = "") {
        engine = parseEngine(engineValue)
        users = parseUsers(usersValue)
    }

    internal fun reset() {
        engine = parseEngine(configuredEngine)
        users = parseUsers(configuredUsers)
    }

    private fun parseEngine(raw: String?): Reco3Mode = when (raw?.trim()?.lowercase().orEmpty()) {
        "", "v2" -> Reco3Mode.V2
        "shadow" -> Reco3Mode.SHADOW
        "v3" -> Reco3Mode.V3
        else -> {
            log.warn("[RECO3] unknown reco.engine '{}' — using v2", raw)
            Reco3Mode.V2
        }
    }

    private fun parseUsers(raw: String?): Set<Long> = raw.orEmpty().split(',', ' ', ';')
        .mapNotNull { it.trim().takeIf { s -> s.isNotEmpty() }?.toLongOrNull() }
        .toSet()
}
