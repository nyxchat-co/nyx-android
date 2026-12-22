package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.CameraPermissionState
import com.nyx.nyxchat.domain.model.QrScanResult
import com.nyx.nyxchat.domain.model.Result
import kotlinx.coroutines.flow.Flow

/**
 * Repository interface for QR code scanning operations
 * Handles camera access, permissions, and QR code detection
 */
interface QrScanRepository {

    /**
     * Checks the current camera permission state
     */
    suspend fun getCameraPermissionState(): CameraPermissionState

    /**
     * Requests camera permission from the user
     */
    suspend fun requestCameraPermission(): CameraPermissionState

    /**
     * Starts QR code scanning and returns a flow of scan results
     * Requires camera permission to be granted
     */
    fun startScanning(): Flow<Result<QrScanResult>>

    /**
     * Stops QR code scanning and releases camera resources
     */
    suspend fun stopScanning()

    /**
     * Validates if a QR code string is a valid connection code
     */
    suspend fun validateConnectionCode(code: String): Result<Boolean>

    /**
     * Checks if the device has camera hardware available.
     * Essential for Chrome OS compatibility and devices without cameras.
     */
    suspend fun hasCameraHardware(): Boolean
}
