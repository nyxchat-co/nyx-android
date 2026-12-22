package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.utils.logging.Logger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The bridge choice in the encrypted preferences file (the one the other per-person settings use):
 * the webtunnel lines the person pasted, one per row. It also
 * keeps one bit of memory: direct was blocked and a bridge worked, which is what lets a pass of the
 * closed app go straight to the bridge. The bit names no network. Read and written by the
 * Tor controller in any process state, the closed app's wake pass included.
 *
 * Lines that no longer parse make an unreadable choice, logged without their content: they are never taken for no lines.
 */
@Singleton
class TorBridgeStore @Inject constructor(
    private val preferences: AutoDownloadPreferences,
) {
    fun choice(): TorBridgeChoice {
        val lines = savedLines()
        var unreadable = false
        val webtunnel = if (lines.isBlank()) {
            null
        } else {
            try {
                TorBridgeSetting.Webtunnel.parse(lines)
            } catch (e: InvalidBridgeLineException) {
                Logger.w(TAG, "The saved bridge lines cannot be read")
                unreadable = true
                null
            }
        }
        return TorBridgeChoice(webtunnel = webtunnel, unreadableLines = unreadable)
    }

    /** The saved text as it is, readable or not, so the screen can show it. */
    fun savedLines(): String = preferences.getString(KEY_LINES).orEmpty()

    fun save(choice: TorBridgeChoice) {
        preferences.putString(KEY_LINES, choice.webtunnel?.lines?.joinToString("\n").orEmpty())
    }

    /** Whether direct was blocked and a bridge worked since the last time direct worked. */
    fun bridgeNeeded(): Boolean = try {
        preferences.getString(KEY_NEEDED) == TRUE
    } catch (e: RuntimeException) {
        Logger.w(TAG, "The bridge memory cannot be read: ${e.javaClass.simpleName}")
        false
    }

    fun rememberBridgeNeeded(needed: Boolean) {
        try {
            if (bridgeNeeded() != needed) preferences.putString(KEY_NEEDED, if (needed) TRUE else FALSE)
        } catch (e: RuntimeException) {
            Logger.w(TAG, "The bridge memory cannot be written: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "TorBridgeStore"
        const val KEY_LINES = "tor_bridge_lines"
        const val KEY_NEEDED = "tor_bridge_needed"
        const val TRUE = "true"
        const val FALSE = "false"
    }
}
