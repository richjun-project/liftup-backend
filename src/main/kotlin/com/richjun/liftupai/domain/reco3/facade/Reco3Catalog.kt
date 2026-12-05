package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.reco3.engine.BwLadder
import com.richjun.liftupai.domain.reco3.engine.LoadCatalog
import org.springframework.stereotype.Component

/** catalog/exercise-load.json 을 한 번만 읽어 둔다(엔진의 종목 속성 사전). */
@Component
class Reco3Catalog {
    val catalog: LoadCatalog by lazy {
        val json = requireNotNull(javaClass.classLoader.getResourceAsStream(RESOURCE)) { "missing $RESOURCE" }
            .use { String(it.readBytes(), Charsets.UTF_8) }
        LoadCatalog.fromJson(json)
    }

    /** 맨몸 단계 종목 slug — 엔진이 "더 쉬운/어려운 동작"을 권할 때 이름·id 를 찾을 수 있게 입력에 넣는다. */
    val bodyweightStepSlugs: Set<String> by lazy {
        BwLadder.values().flatMap { catalog.bwSteps(it) }.map { it.slug }.toSet()
    }

    companion object {
        const val RESOURCE = "catalog/exercise-load.json"
    }
}
