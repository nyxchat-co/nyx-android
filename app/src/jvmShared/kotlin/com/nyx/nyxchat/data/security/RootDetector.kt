package com.nyx.nyxchat.data.security

/** Whether the device runs with root, by whatever signs the platform leaves. */
interface RootDetector {
    fun isDeviceRooted(): RootDetectionResult

    /**
     * Root detection result
     */
    data class RootDetectionResult(
        val isRooted: Boolean,
        val detectionMethods: List<DetectionMethod>,
        val confidence: Float,
    )

    /**
     * Individual detection method result
     */
    data class DetectionMethod(
        val name: String,
        val detected: Boolean,
        val details: String,
    )
}
