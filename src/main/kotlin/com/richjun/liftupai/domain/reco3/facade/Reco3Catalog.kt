package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.domain.reco3.engine.BwLadder
import com.richjun.liftupai.domain.reco3.engine.LoadCatalog
import com.richjun.liftupai.domain.workout.util.BodyweightLadder
import org.springframework.stereotype.Component

/** catalog/exercise-load.json 을 한 번만 읽어 둔다(엔진의 종목 속성 사전). */
@Component
class Reco3Catalog {
    val catalog: LoadCatalog by lazy {
        val json = requireNotNull(javaClass.classLoader.getResourceAsStream(RESOURCE)) { "missing $RESOURCE" }
            .use { String(it.readBytes(), Charsets.UTF_8) }
        LoadCatalog.fromJson(json)
    }

    /** 채팅에만 있는 변형도 함께 읽어 모든 맨몸 후보에 같은 부상·장비 제한을 적용한다. */
    val bodyweightStepSlugs: Set<String> by lazy {
        BwLadder.values().flatMap { catalog.bwSteps(it) }.map { it.slug }.toSet() + BodyweightLadder.LADDERS.values.flatten()
    }

    companion object {
        const val RESOURCE = "catalog/exercise-load.json"
    }
}
