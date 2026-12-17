package com.richjun.liftupai.domain.subscription.service

import com.richjun.liftupai.domain.auth.repository.UserRepository
import com.richjun.liftupai.domain.subscription.dto.*
import com.richjun.liftupai.domain.subscription.entity.*
import com.richjun.liftupai.domain.subscription.repository.SubscriptionRepository
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.global.exception.ResourceNotFoundException
import com.richjun.liftupai.global.i18n.ErrorLocalization
import com.richjun.liftupai.global.time.AppTime
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 구독 상태 읽기·해지 표시. **유료 플랜을 주는 길은 여기 없다** — RevenueCat 웹훅([RevenueCatWebhookService])만 준다.
 * 예전 POST /api/subscription/subscribe 는 영수증 확인 없이 요청한 플랜(PRO 포함)을 한 달 주었다. 부르는 앱이 없어 없앴다(2026-12-17).
 */
@Service
@Transactional
class SubscriptionService(
    private val userRepository: UserRepository,
    private val subscriptionRepository: SubscriptionRepository,
    private val userSettingsRepository: UserSettingsRepository
) {

    @Transactional
    fun getSubscriptionStatus(userId: Long): SubscriptionStatusResponse {
        val subscription = subscriptionRepository.findByUser_Id(userId)
            .orElse(createDefaultSubscription(userId))

        checkAndUpdateExpiredSubscription(subscription)

        return SubscriptionStatusResponse(
            plan = subscription.plan.displayName,
            status = subscription.status.name,
            expiryDate = AppTime.formatUtc(subscription.expiryDate),
            features = subscription.plan.features,
            autoRenew = subscription.autoRenew
        )
    }

    fun cancelSubscription(userId: Long): CancelSubscriptionResponse {
        val locale = resolveLocale(userId)
        val subscription = subscriptionRepository.findByUser_Id(userId)
            .orElseThrow { ResourceNotFoundException(ErrorLocalization.message("subscription.not_found", locale)) }

        if (subscription.status != SubscriptionStatus.ACTIVE) {
            throw IllegalStateException(ErrorLocalization.message("subscription.only_active_cancel", locale))
        }

        subscription.status = SubscriptionStatus.CANCELLED
        subscription.cancelledAt = AppTime.utcNow()
        subscription.autoRenew = false

        subscriptionRepository.save(subscription)

        return CancelSubscriptionResponse(
            success = true,
            cancelDate = AppTime.formatUtcRequired(subscription.cancelledAt!!),
            message = ErrorLocalization.message("subscription.cancelled", locale)
        )
    }

    fun validateReceipt(request: ValidateReceiptRequest): ValidateReceiptResponse {
        return when (request.platform.uppercase()) {
            "GOOGLE", "ANDROID" -> validateGooglePlayReceipt(request)
            "APPLE", "IOS" -> validateAppStoreReceipt(request)
            else -> ValidateReceiptResponse(
                valid = false,
                productId = null,
                transactionId = null,
                expiryDate = null,
                message = ErrorLocalization.message("subscription.unsupported_platform")
            )
        }
    }

    private fun createDefaultSubscription(userId: Long): Subscription {
        val locale = resolveLocale(userId)
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException(ErrorLocalization.message("error.user_not_found", locale)) }

        return Subscription(
            user = user,
            plan = SubscriptionPlan.FREE,
            status = SubscriptionStatus.ACTIVE,
            startDate = AppTime.utcNow()
        )
    }

    private fun checkAndUpdateExpiredSubscription(subscription: Subscription) {
        if (subscription.expiryDate != null &&
            subscription.expiryDate!!.isBefore(AppTime.utcNow()) &&
            subscription.status == SubscriptionStatus.ACTIVE) {

            subscription.status = SubscriptionStatus.EXPIRED
            subscription.plan = SubscriptionPlan.FREE
            subscriptionRepository.save(subscription)
        }
    }

    private fun validateGooglePlayReceipt(request: ValidateReceiptRequest): ValidateReceiptResponse {
        // RevenueCat이 영수증 검증을 처리하므로 직접 검증하지 않음
        // 이 엔드포인트는 클라이언트에서 호출하지 않아야 함
        return ValidateReceiptResponse(
            valid = false,
            productId = request.productId,
            transactionId = null,
            expiryDate = null,
            message = "Use RevenueCat SDK for receipt validation"
        )
    }

    private fun validateAppStoreReceipt(request: ValidateReceiptRequest): ValidateReceiptResponse {
        return ValidateReceiptResponse(
            valid = false,
            productId = request.productId,
            transactionId = null,
            expiryDate = null,
            message = "Use RevenueCat SDK for receipt validation"
        )
    }

    @Transactional(readOnly = true)
    fun hasActiveSubscription(userId: Long): Boolean {
        val subscription = subscriptionRepository.findByUser_Id(userId).orElse(null)
            ?: return false

        return subscription.status == SubscriptionStatus.ACTIVE &&
               subscription.plan != SubscriptionPlan.FREE
    }

    @Transactional(readOnly = true)
    fun getCurrentPlan(userId: Long): SubscriptionPlan {
        val subscription = subscriptionRepository.findByUser_Id(userId).orElse(null)
            ?: return SubscriptionPlan.FREE

        if (subscription.status != SubscriptionStatus.ACTIVE) {
            return SubscriptionPlan.FREE
        }

        return subscription.plan
    }

    private fun resolveLocale(userId: Long): String {
        return userSettingsRepository.findByUser_Id(userId).orElse(null)?.language ?: "en"
    }
}