package com.nyx.nyxchat.domain.model

/**
 * What the app knows of the user before the PIN opens the data keys: the one fact the login screen
 * draws on. The display name and avatar are in the encrypted database and never reach the lock
 * screen.
 *
 * @property biometricsEnabled Whether biometric authentication is enabled
 */
data class LockScreenProfile(
    val biometricsEnabled: Boolean,
)
