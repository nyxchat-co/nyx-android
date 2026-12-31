package com.nyx.nyxchat.domain.security

import kotlinx.coroutines.flow.Flow

/**
 * Whether this phone has a secure lock screen: a PIN, pattern or password the system asks for.
 * Without one, whoever holds the phone is past the system lock, and the keys the system keeps for
 * Nyx are not behind anything. A warning, never a block.
 */
interface DeviceLockState {
    /** True when the phone has a secure lock screen; also true when the system cannot say. */
    fun hasSecureLockScreen(): Boolean

    /** `KeyguardManager.isKeyguardLocked()`: the phone's lock stands over the screen. Never on a desktop; true where the system cannot say. */
    fun isKeyguardLocked(): Boolean

    /** [isKeyguardLocked] now, and again each time the phone may have locked or unlocked. */
    fun keyguardLocked(): Flow<Boolean>
}
