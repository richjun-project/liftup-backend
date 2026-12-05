package com.richjun.liftupai.domain.reco3.facade

import com.richjun.liftupai.global.common.ApiResponse
import com.richjun.liftupai.global.exception.ResourceNotFoundException
import com.richjun.liftupai.global.security.CustomUserDetails
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * 추천 v3 전용 API. v3 가 아닌 사용자(v2·shadow)에게는 404 — 앱은 404 를 보고 기능을 숨긴다(로그 없이 바로 돌려준다).
 */
@RestController
@RequestMapping("/api/v2/reco")
class Reco3Controller(
    private val switch: Reco3Switch,
    private val facade: Reco3Facade,
    private val assembler: Reco3DayAssembler,
    private val store: Reco3Store,
) {
    private val log = LoggerFactory.getLogger(Reco3Controller::class.java)

    private fun disabled(): ResponseEntity<Any> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error<Any>("NOT_FOUND", "reco v3 is not enabled for this user"))

    private fun <T> ok(data: T): ResponseEntity<Any> = ResponseEntity.ok(ApiResponse.success(data))

    /** 교체·추가한 종목의 처방(처방을 남기고 prescription_id 를 준다) */
    @GetMapping("/exercises/{exerciseId}/rx")
    fun exerciseRx(
        @AuthenticationPrincipal user: CustomUserDetails,
        @PathVariable exerciseId: Long,
        @RequestParam(required = false) locale: String?,
        @RequestHeader(name = "Accept-Language", required = false) acceptLanguage: String?,
    ): ResponseEntity<Any> {
        if (!switch.isV3(user.getId())) return disabled()
        val result = facade.exercise(user.getId(), exerciseId, locale ?: acceptLanguage, record = true)
            ?: throw ResourceNotFoundException("Exercise $exerciseId not found")
        return ok(assembler.exerciseRx(result))
    }

    /** 내 무게: 기록이 있는 무게 종목마다 엔진이 기준으로 삼는 무게 */
    @GetMapping("/strength")
    fun strength(
        @AuthenticationPrincipal user: CustomUserDetails,
        @RequestParam(required = false) locale: String?,
        @RequestHeader(name = "Accept-Language", required = false) acceptLanguage: String?,
    ): ResponseEntity<Any> {
        if (!switch.isV3(user.getId())) return disabled()
        return ok(assembler.strength(facade.strength(user.getId(), locale ?: acceptLanguage)))
    }

    /** 내 무게 고치기 — 가장 센 근거가 된다. 응답에 그 값으로 다시 계산한 처방을 담는다(실패하면 rx 만 null). */
    @PutMapping("/working-weights/{exerciseId}")
    fun setWorkingWeight(
        @AuthenticationPrincipal user: CustomUserDetails,
        @PathVariable exerciseId: Long,
        @RequestBody(required = false) request: Reco3WorkingWeightRequest?,
        @RequestParam(required = false) locale: String?,
        @RequestHeader(name = "Accept-Language", required = false) acceptLanguage: String?,
    ): ResponseEntity<Any> {
        if (!switch.isV3(user.getId())) return disabled()
        val saved = store.setWorkingWeight(user.getId(), exerciseId, request?.loadKg, request?.reps)
        val rx = try {
            facade.exercise(user.getId(), exerciseId, locale ?: acceptLanguage, record = false)?.let { assembler.exerciseRx(it) }
        } catch (e: Exception) {
            log.warn("[RECO3] rx after working weight failed user={} exercise={}: {}", user.getId(), exerciseId, e.toString())
            null
        }
        return ok(Reco3WorkingWeightResponse(saved.exerciseId, saved.loadKg, saved.reps, saved.setDate.toString(), rx))
    }

    /** 쉬움/적당/힘듦(첫 세트 확인 또는 종목 끝). 세션을 못 찾아도 200 — 다음 저장 때 연결한다. */
    @PostMapping("/feedback")
    fun feedback(
        @AuthenticationPrincipal user: CustomUserDetails,
        @RequestBody(required = false) request: Reco3FeedbackRequest?,
    ): ResponseEntity<Any> {
        if (!switch.isV3(user.getId())) return disabled()
        val r = store.feedback(user.getId(), request ?: Reco3FeedbackRequest())
        return ok(Reco3FeedbackResponse(r.row.id, r.applied, r.row.sessionId))
    }

    /** 오늘 보충 종목 빼기. 같은 날 다시 눌러도 한 줄. */
    @PostMapping("/catch-up/dismiss")
    fun dismissCatchUp(
        @AuthenticationPrincipal user: CustomUserDetails,
        @RequestBody(required = false) request: Reco3CatchUpDismissRequest?,
    ): ResponseEntity<Any> {
        if (!switch.isV3(user.getId())) return disabled()
        val exerciseId = request?.exerciseId
        val date = store.dismissCatchUp(user.getId(), exerciseId)
        return ok(Reco3CatchUpDismissResponse(requireNotNull(exerciseId), date.toString()))
    }
}
