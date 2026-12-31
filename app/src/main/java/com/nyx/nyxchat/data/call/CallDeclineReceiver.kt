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

/**
 * The Decline action of the incoming-call notification. It declines the ringing call and starts no
 * activity, so the call screen stays closed; the call service takes the notification down when the
 * call ends. Not exported; only the notification's own immutable `PendingIntent` reaches it.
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
                runtime.handle(CallEvent.Decline)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION = "com.nyx.nyxchat.call.DECLINE_FROM_NOTIFICATION"
    }
}
