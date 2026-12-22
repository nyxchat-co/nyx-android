package com.nyx.nyxchat.domain.model

/**
 * Represents the current state of camera permission
 */
enum class CameraPermissionState {
    GRANTED,
    DENIED,
    NOT_REQUESTED,
    PERMANENTLY_DENIED,
}
