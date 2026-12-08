package com.richjun.liftupai.domain.workout.service

import com.richjun.liftupai.domain.workout.entity.PlanSourceType
import com.richjun.liftupai.domain.workout.repository.WorkoutPlanTemplateRepository
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.concurrent.Executor

/**
 * 2026-12-08 — 템플릿 추천·운동 카탈로그 캐시가 TTL 이 지나면 요청 안에서 다시 만들어, 사용자가 드문 지금은 거의 모든 첫 요청이
 * 재빌드를 기다렸다(실가입자 온보딩 끝 추천 6초 → 앱 3초 제한에 끊김). TTL 만 지났으면 지금 것을 바로 쓰고 뒤에서 한 번만 다시 만든다.
 * 카탈로그가 바뀐 뒤(무효화)엔 전처럼 그 자리에서 다시 만든다.
 */
class WarmCacheRefreshTest {

    /** 뒤에서 돌 일을 붙잡아 두는 실행기 — 테스트가 원하는 때 돌린다 */
    private class Captured : Executor {
        val queued = mutableListOf<Runnable>()
        override fun execute(command: Runnable) { queued += command }
        fun runAll() { val q = queued.toList(); queued.clear(); q.forEach { it.run() } }
    }

    @Test
    @DisplayName("템플릿 스냅샷: TTL 뒤 첫 요청은 기다리지 않고 지금 것을, 재빌드는 뒤에서 한 번만")
    fun templateSnapshotRefreshesInBackground() {
        var builds = 0
        val templates = mockk<WorkoutPlanTemplateRepository>()
        every { templates.findByIsActiveTrueAndSourceTypeOrderBySortOrder(PlanSourceType.PRESET) } answers { builds++; emptyList() }
        val svc = TemplateRecommendationService(
            templates, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), RecoTestKit.injuryFilter(),
            mockk(relaxed = true), mockk(relaxed = true),
        )
        var now = 1_000_000L
        val bg = Captured()
        svc.clock = { now }
        svc.refresherOverride = bg

        val first = svc.snapshot()
        assertEquals(1, builds, "처음엔 그 자리에서 만든다")
        assertSame(first, svc.snapshot())
        assertEquals(1, builds, "TTL 안에서는 다시 안 만든다")

        now += TemplateRecommendationService.TTL_MILLIS + 1
        assertSame(first, svc.snapshot(), "TTL 이 지나도 요청은 지금 것을 바로 받는다")
        assertSame(first, svc.snapshot())
        assertEquals(1, builds, "요청 안에서는 다시 만들지 않는다")
        assertEquals(1, bg.queued.size, "뒤에서 다시 만드는 일은 한 번만 건다")

        bg.runAll()
        assertEquals(2, builds)
        val refreshed = svc.snapshot()
        assertNotSame(first, refreshed, "다음 요청부터 새 스냅샷")
        assertEquals(0, bg.queued.size)

        svc.invalidate()
        assertNotSame(refreshed, svc.snapshot(), "카탈로그가 바뀌면 그 자리에서 다시 만든다(낡은 종목을 내지 않게)")
        assertEquals(3, builds)
    }

    @Test
    @DisplayName("운동 카탈로그: TTL 뒤엔 지금 것을 바로, 뒤에서 다시 읽고 실패하면 이전 것을 계속 쓴다 — 변경 뒤엔 그 자리에서")
    fun catalogRefreshesInBackground() {
        var reads = 0
        var fail = false
        val repo = RecoTestKit.exerciseRepository()
        every { repo.findAllWithMuscleGroups() } answers { reads++; if (fail) error("db down") else RecoTestKit.catalog }
        val cache = ExerciseCatalogCache(repo)
        var now = 5_000_000L
        val bg = Captured()
        cache.clock = { now }
        cache.refresherOverride = bg

        val first = cache.get()
        assertEquals(1, reads)
        now += ExerciseCatalogCache.TTL_MILLIS + 1
        assertSame(first, cache.get(), "TTL 이 지나도 요청은 기다리지 않는다")
        assertSame(first, cache.get())
        assertEquals(1, reads)
        assertEquals(1, bg.queued.size)

        fail = true
        bg.runAll()
        assertEquals(2, reads)
        assertSame(first, cache.get(), "뒤에서 다시 읽기가 실패하면 이전 스냅샷을 계속 쓴다")

        fail = false
        now += 60_000 // 실패 뒤 잠깐 쉬는 시간(30초)이 지나야 다시 읽는다
        cache.get()
        bg.runAll()
        val refreshed = cache.get()
        assertNotSame(first, refreshed)
        assertEquals(3, reads)

        cache.invalidate()
        assertNotSame(refreshed, cache.get(), "카탈로그 변경 뒤엔 그 자리에서 다시 읽는다")
        assertEquals(4, reads)
        assertEquals(0, bg.queued.size)
    }
}
