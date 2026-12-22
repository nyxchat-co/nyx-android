package com.nyx.nyxchat.data.security

import android.app.KeyguardManager
import android.content.Context
import com.nyx.nyxchat.domain.security.DeviceLockState
import com.nyx.nyxchat.utils.logging.Logger

/**
 * [DeviceLockState] from [KeyguardManager.isDeviceSecure]: true when a PIN, pattern, password or a
 * secure SIM lock protects the device. A system that cannot answer reads as secure, so a failed
 * read never raises a warning the user cannot clear.
 */
class KeyguardDeviceLockState(private val context: Context) : DeviceLockState {
    override fun hasSecureLockScreen(): Boolean = try {
        context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure ?: true
    } catch (e: RuntimeException) {
        Logger.w(TAG, "Lock screen state unreadable: ${e.javaClass.simpleName}")
        true
    }

    private companion object {
        const val TAG = "DeviceLockState"
    }
}
