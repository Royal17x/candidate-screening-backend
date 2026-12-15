package com.aicodescreening.contracts.error

import kotlinx.serialization.Serializable

@Serializable
data class ApiError(
    val code: String,
    val message: String,
    val retryable: Boolean,
    val requestId: String,
    val fieldErrors: List<FieldError>
)

@Serializable
data class FieldError(
    val field: String,
    val message: String
)
