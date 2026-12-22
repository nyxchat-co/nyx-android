package com.nyx.nyxchat.domain.security

/**
 * What the app leaves in the system outside its own files and Keystore entries: notifications,
 * scheduled jobs, the lock alarm, document grants and runtime permissions. The duress erase clears
 * them with [clear] before the wipe; [clearAppData] is its fallback when the wipe throws.
 *
 * Every step is best effort and silent: nothing is thrown, and nothing is logged, since the erase
 * must leave no sign of itself.
 */
interface DeviceTraces {
    /** Clears the traces above; each one is tried whatever the one before did. */
    fun clear()

    /**
     * Asks the system to erase the app's data itself (`ActivityManager.clearApplicationUserData`),
     * which also ends the process.
     *
     * @return false when the request could not be made
     */
    fun clearAppData(): Boolean
}
