package com.nyx.nyxchat.data.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the device tells the call state machine on its own (`docs/protocols/calls.md`, "State machine"): the screen and the
 * keyguard changing (screen on and off, and the user unlocking; `KeyguardLockedStateListener` needs a
 * system-only permission), so a ring or a call turns generic the moment the phone locks, and the default
 * network changing, which starts an ICE restart. Registered once, with the runtime, and
 * kept for the life of the process: a receiver and two callbacks that hold no call state.
 */
@Singleton
class AndroidCallDeviceSignals @Inject constructor(
    @ApplicationContext private val context: Context,
) : CallDeviceSignals {
    private var started = false

    @Synchronized
    override fun start(scope: CoroutineScope, send: suspend (CallEvent) -> Unit) {
        if (started) return
        started = true
        watchLock(scope, send)
        watchNetwork(scope, send)
    }

    private fun watchLock(scope: CoroutineScope, send: suspend (CallEvent) -> Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                scope.launch { send(CallEvent.LockStateChanged) }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        try {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Lock state not watched: ${e.javaClass.simpleName}")
        }
    }

    private fun watchNetwork(scope: CoroutineScope, send: suspend (CallEvent) -> Unit) {
        val changes = DefaultNetworkChanges()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (changes.onAvailable(network.networkHandle)) scope.launch { send(CallEvent.NetworkChanged) }
            }
        }
        try {
            context.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(callback)
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Network not watched: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "CallDeviceSignals"
    }
}

/**
 * Tells a new default network from the one the first callback reports on registration: the first
 * network seen is the starting point, every different one after it is a change.
 */
internal class DefaultNetworkChanges {
    private var seen = false
    private var last = 0L

    @Synchronized
    fun onAvailable(handle: Long): Boolean {
        val changed = seen && handle != last
        seen = true
        last = handle
        return changed
    }
}
