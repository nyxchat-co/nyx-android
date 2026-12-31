package com.nyx.nyxchat.data.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nyx.nyxchat.domain.call.CallEvent
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The Decline action of the incoming-call notification. It declines the ringing call and starts no
 * activity, so the call screen stays closed; the call service takes the notification down when the
 * call ends. Not exported; only the notification's own immutable `PendingIntent` reaches it. The broadcast stays open until a
 * ring dismiss the decline asked for is posted.
 */
class CallDeclineReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entry {
        fun runtime(): CallRuntime
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val runtime = EntryPointAccessors.fromApplication(context.applicationContext, Entry::class.java).runtime()
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            try {
                decline(runtime)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /** A broadcast that waits longer risks being taken for one that hangs; the post itself gives up sooner. */
        private const val DISMISS_WAIT_MS = 5_000L

        /** Declines, and returns once the ring dismiss the decline asked for has gone out, or after [DISMISS_WAIT_MS]. */
        internal suspend fun decline(runtime: CallRuntime) {
            runtime.handle(CallEvent.Decline)
            withTimeoutOrNull(DISMISS_WAIT_MS) { runtime.awaitRingDismiss() }
        }

        const val ACTION = "com.nyx.nyxchat.call.DECLINE_FROM_NOTIFICATION"
    }
}
