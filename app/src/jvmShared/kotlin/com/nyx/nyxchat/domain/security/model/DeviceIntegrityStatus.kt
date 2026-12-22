package com.nyx.nyxchat.domain.security.model

/**
 * One device integrity check as the app-wide security warning sees it.
 *
 * @property integrity what the check found.
 * @property requiresWarning true when the device is insecure and the security policy withholds
 *   use of the app for these findings, so the warning has to be raised.
 */
data class DeviceIntegrityStatus(
    val integrity: DeviceIntegrity,
    val requiresWarning: Boolean,
)
