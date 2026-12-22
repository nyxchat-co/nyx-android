package com.nyx.nyxchat.domain.auth.model

/**
 * PIN attempt information and lockout status, as `SecurityRepository.getPinAttemptInfo` reports it.
 *
 * @property failedAttempts Number of failed attempts in current cycle
 * @property remainingAttempts Number of attempts remaining before lockout
 * @property isLockedOut Whether the app is currently locked out
 * @property remainingLockoutSeconds Seconds remaining in lockout (0 if not locked out)
 */
data class PinAttemptInfo(
    val failedAttempts: Int = 0,
    val remainingAttempts: Int = 6,
    val isLockedOut: Boolean = false,
    val remainingLockoutSeconds: Long = 0,
)
