package com.nyx.nyxchat.data.local.preferences

import com.nyx.nyxchat.domain.security.model.DeviceIntegrity.Finding
import com.nyx.nyxchat.utils.logging.Logger
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Singleton

/**
 * Encrypted preferences for the device-integrity findings the user has accepted
 */
@Singleton
class SecurityPreferences(
    private val sharedPreferences: KeyValueStore,
) {
    companion object {
        private const val TAG = "SecurityPreferences"
        private const val KEY_ACKNOWLEDGED_FINDINGS = "acknowledged_findings"
        private const val SEPARATOR = ","

        // One yes for everything, which does not say what it answered
        private const val KEY_LEGACY_ACKNOWLEDGED_RISK = "user_acknowledged_risk"
    }

    // Kept for the life of the process, so a failed write does not bring a warning back in the same run
    private val acceptedThisRun: MutableSet<Finding> = ConcurrentHashMap.newKeySet()

    /** The findings accepted in this run or stored by an earlier one. A store that cannot be read gives none. */
    fun acknowledgedFindings(): Set<Finding> = acceptedThisRun + storedFindings()

    private fun storedFindings(): Set<Finding> = try {
        if (sharedPreferences.contains(KEY_LEGACY_ACKNOWLEDGED_RISK)) {
            sharedPreferences.edit().remove(KEY_LEGACY_ACKNOWLEDGED_RISK).apply()
        }
        val names = storedNames()
        Finding.entries.filterTo(mutableSetOf()) { it.storedName in names }
    } catch (e: Exception) {
        Logger.w(TAG, "The acknowledgements were not read: ${e.javaClass.simpleName}")
        emptySet()
    }

    fun acknowledge(finding: Finding) {
        acceptedThisRun += finding
        val name = finding.storedName ?: return
        try {
            val names = storedNames() + name
            sharedPreferences.edit()
                .putString(KEY_ACKNOWLEDGED_FINDINGS, names.joinToString(SEPARATOR))
                .apply()
        } catch (e: Exception) {
            Logger.w(TAG, "The acknowledgement was not stored: ${e.javaClass.simpleName}")
        }
    }

    private fun storedNames(): Set<String> = sharedPreferences.getString(KEY_ACKNOWLEDGED_FINDINGS, null)?.split(SEPARATOR)?.toSet().orEmpty()

    // Written to disk, so these do not follow a rename of the enum. A tool or a debugger has no name:
    // it is never stored, and the next start asks again.
    private val Finding.storedName: String?
        get() = when (this) {
            Finding.ROOTED -> "rooted"
            Finding.APP_CHANGED -> "app_changed"
            Finding.TEST_BUILD -> "test_build"
            Finding.EMULATOR -> "emulator"
            Finding.INJECTED_TOOL, Finding.DEBUGGER -> null
        }
}
