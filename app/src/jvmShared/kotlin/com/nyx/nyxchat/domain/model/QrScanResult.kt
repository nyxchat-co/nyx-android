package com.nyx.nyxchat.domain.model

/**
 * Represents the result of a QR code scan operation
 */
data class QrScanResult(
    val code: String,
    val timestamp: Long = System.currentTimeMillis(),
)
