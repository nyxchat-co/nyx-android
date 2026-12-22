package com.nyx.nyxchat.domain.security

/**
 * Whether this phone has a secure lock screen: a PIN, pattern or password the system asks for.
 * Without one, whoever holds the phone is past the system lock, and the keys the system keeps for
 * Nyx are not behind anything. A warning, never a block.
 */
interface DeviceLockState {
    /** True when the phone has a secure lock screen; also true when the system cannot say. */
    fun hasSecureLockScreen(): Boolean
}
