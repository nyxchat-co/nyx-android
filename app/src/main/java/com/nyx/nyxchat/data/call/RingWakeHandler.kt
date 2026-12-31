package com.nyx.nyxchat.data.call

import android.os.Build
import android.os.SystemClock
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.DismissToken
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The hook for push kind `call` (`docs/protocols/calls.md`, "On the device"). A ring wake only starts the generic ring:
 * no network, no Room and no Navia key. The token that dismisses it goes to the ring, in memory only. The runtime that carries it is a [dagger.Lazy] and reads
 * Room and Navia through lazies of its own, so building it derives no key. The ring's local
 * deadline comes from the wake's FCM send time against the network clock; the device's own wall
 * clock is never compared with it.
 */
@Singleton
class RingWakeHandler @Inject constructor(
    private val runtime: dagger.Lazy<CallRuntime>,
    private val engagement: CallEngagement,
    @ApplicationScope private val scope: CoroutineScope,
) {
    /** Whether the generic ring is up; asking builds no runtime. */
    val isRinging: Boolean get() = engagement.genericRing

    /**
     * [sentTimeMs] is FCM's send time, 0 for a transport that has none; [highPriority] is the delivered priority; [ringId] is the id the
     * wake names; [dismiss] is what dismisses that ring, when the wake held a secret.
     */
    fun onRing(sentTimeMs: Long, highPriority: Boolean, ringId: Long, dismiss: DismissToken?) {
        if (!highPriority) Logger.i(TAG, "Ring wake delivered below high priority; the ring may be late")
        val networkNow = networkTimeMs()
        scope.launch {
            try {
                runtime.get().handle(CallEvent.RingWake(sentTimeMs, networkNow, ringId, dismiss))
            } catch (e: Exception) {
                dismiss?.wipe()
                Logger.w(TAG, "Ring wake not handled: ${e.javaClass.simpleName}")
            }
        }
    }

    /** The caller ended the ring [ringId] names before anyone answered. */
    fun onCancel(ringId: Long) {
        scope.launch {
            try {
                runtime.get().handle(CallEvent.RingCancelled(ringId))
            } catch (e: Exception) {
                Logger.w(TAG, "Ring cancel not handled: ${e.javaClass.simpleName}")
            }
        }
    }

    /** The system's network time (API 33+), or null while it has none. */
    private fun networkTimeMs(): Long? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        try {
            SystemClock.currentNetworkTimeClock().millis()
        } catch (e: Exception) {
            null
        }
    } else {
        null
    }

    private companion object {
        const val TAG = "RingWake"
    }
}
