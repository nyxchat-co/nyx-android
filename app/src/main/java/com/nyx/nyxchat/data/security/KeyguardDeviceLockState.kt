package com.nyx.nyxchat.data.security

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.domain.security.DeviceLockState
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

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

    override fun isKeyguardLocked(): Boolean = try {
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: true
    } catch (e: RuntimeException) {
        Logger.w(TAG, "Lock screen state unreadable: ${e.javaClass.simpleName}")
        true
    }

    // The phone says when the person got past its lock, and when the screen turns off or on; the lock is read again at each
    override fun keyguardLocked(): Flow<Boolean> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(isKeyguardLocked())
            }
        }
        val events = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(context, receiver, events, ContextCompat.RECEIVER_NOT_EXPORTED)
        // Read after the registration, so that no change falls between the two
        trySend(isKeyguardLocked())
        awaitClose { context.unregisterReceiver(receiver) }
    }.distinctUntilChanged()

    private companion object {
        const val TAG = "DeviceLockState"
    }
}
