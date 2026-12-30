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
     * has acknowledged every one of its findings ([acknowledgeRisk]), and withhold it for
     * [DeviceIntegrity.ThreatLevel.HIGH] and [DeviceIntegrity.ThreatLevel.CRITICAL].
     */
    fun isAppUsageAllowed(): Boolean

    /** The findings the user has accepted. */
    fun acknowledgedFindings(): Set<DeviceIntegrity.Finding>

    /**
     * Records that the user accepted the risk of [finding], which covers that finding alone. It
     * outlives the process, except for [DeviceIntegrity.Finding.INJECTED_TOOL] and
     * [DeviceIntegrity.Finding.DEBUGGER], which are asked about again at the next start.
     */
    fun acknowledgeRisk(finding: DeviceIntegrity.Finding)
}
