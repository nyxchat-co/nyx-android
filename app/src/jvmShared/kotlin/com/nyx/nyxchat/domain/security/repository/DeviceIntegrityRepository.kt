package com.nyx.nyxchat.domain.security.repository

import com.nyx.nyxchat.domain.security.model.DeviceIntegrity
import kotlinx.coroutines.flow.Flow

/**
 * Root detection, app integrity checks and the policy that decides what the app does about
 * their findings.
 */
interface DeviceIntegrityRepository {
    /**
     * The result of every completed check, starting with the latest one (a clean
     * [DeviceIntegrity] before the first check completes). A new check emits even when its
     * findings equal the previous ones.
     */
    fun observeDeviceIntegrity(): Flow<DeviceIntegrity>

    /**
     * Runs root detection and the app integrity checks off the caller's thread and publishes the
     * result through [observeDeviceIntegrity] before returning. A call within the check interval
     * of the previous check returns without checking again. Safe to call from the main thread.
     */
    suspend fun checkDeviceIntegrity()

    /**
     * Whether the security policy lets the user keep using the app with the latest findings.
     *
     * Debug builds always allow it. Release builds allow [DeviceIntegrity.ThreatLevel.NONE] and
     * [DeviceIntegrity.ThreatLevel.LOW], allow [DeviceIntegrity.ThreatLevel.MEDIUM] once the user
     * has acknowledged the risk ([acknowledgeRisk]), and withhold it for
     * [DeviceIntegrity.ThreatLevel.HIGH] and [DeviceIntegrity.ThreatLevel.CRITICAL].
     */
    fun isAppUsageAllowed(): Boolean

    /**
     * Records that the user accepted the risk of running on this device. The acknowledgement is
     * persisted, outlives the process and covers every later medium-level finding.
     */
    fun acknowledgeRisk()
}
