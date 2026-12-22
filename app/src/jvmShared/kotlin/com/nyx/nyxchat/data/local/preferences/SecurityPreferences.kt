package com.nyx.nyxchat.data.local.preferences

import javax.inject.Singleton

/**
 * Encrypted preferences for the user's acknowledgement of a device-integrity warning
 */
@Singleton
class SecurityPreferences(
    private val sharedPreferences: KeyValueStore,
) {
    companion object {
        private const val KEY_USER_ACKNOWLEDGED_RISK = "user_acknowledged_risk"
    }

    /**
     * Check if user has acknowledged security risk
     */
    fun hasUserAcknowledgedRisk(): Boolean = sharedPreferences.getBoolean(KEY_USER_ACKNOWLEDGED_RISK, false)

    /**
     * Set user risk acknowledgment
     */
    fun setUserAcknowledgedRisk(acknowledged: Boolean) {
        sharedPreferences.edit()
            .putBoolean(KEY_USER_ACKNOWLEDGED_RISK, acknowledged)
            .apply()
    }
}
