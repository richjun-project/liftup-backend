package com.richjun.liftupai.domain.subscription.dto

import com.richjun.liftupai.domain.subscription.entity.SubscriptionStatus
import jakarta.validation.constraints.NotBlank

data class SubscriptionStatusResponse(
    val plan: String,
    val status: String,
    val expiryDate: String?,
    val features: List<String>,
    val autoRenew: Boolean
)

data class CancelSubscriptionResponse(
    val success: Boolean,
    val cancelDate: String,
    val message: String? = null
)

data class ValidateReceiptRequest(
    @field:NotBlank
    val platform: String,

    @field:NotBlank
    val receiptData: String,

    val productId: String? = null
)

data class ValidateReceiptResponse(
    val valid: Boolean,
    val productId: String?,
    val transactionId: String?,
    val expiryDate: String?,
    val message: String? = null
)