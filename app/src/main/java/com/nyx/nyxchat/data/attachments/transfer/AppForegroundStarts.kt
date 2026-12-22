package com.nyx.nyxchat.data.attachments.transfer

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.nyx.nyxchat.domain.message.AppVisibility
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import javax.inject.Inject

/**
 * Each return of the app to the foreground ([ProcessLifecycleOwner] `ON_START`), and whether it is
 * in the foreground now, for the transfers that wait for it (`docs/protocols/attachments.md`, "On the device"): a job the
 * platform refused to start in the background, an upload that a user-initiated job may only be
 * scheduled for while the app is visible, and an outbox replay that needs such a job.
 */
class AppForegroundStarts @Inject constructor() : AppVisibility {

    /** From `ON_START` to `ON_STOP`, read from any thread, as the socket and the notifier read it. */
    override fun isVisible(): Boolean = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    /** Emits on each `ON_START` while collected. The observer is added and removed on the main thread. */
    override val starts: Flow<Unit> = callbackFlow {
        val observer = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                trySend(Unit)
            }
        }
        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post { ProcessLifecycleOwner.get().lifecycle.addObserver(observer) }
        awaitClose { mainHandler.post { ProcessLifecycleOwner.get().lifecycle.removeObserver(observer) } }
    }

    /** Emits on each `ON_STOP` while collected, so the whistle links close when the app goes to the background. */
    override val stops: Flow<Unit> = callbackFlow {
        val observer = object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                trySend(Unit)
            }
        }
        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post { ProcessLifecycleOwner.get().lifecycle.addObserver(observer) }
        awaitClose { mainHandler.post { ProcessLifecycleOwner.get().lifecycle.removeObserver(observer) } }
    }
}
