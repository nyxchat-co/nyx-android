package com.nyx.nyxchat.data.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nyx.nyxchat.domain.gcall.GroupCallAnnouncer
import com.nyx.nyxchat.domain.gcall.GroupCallController
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * The actions of the group call notifications that open nothing: Hang up of the ongoing call, which leaves it (the call service
 * takes the notification down when the call is over), and Decline of a ring, which only silences this device: a group hears
 * nothing of it. Not exported; only the notifications' own immutable `PendingIntent`s reach it.
 */
class GroupCallNotificationReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entry {
        fun groupCalls(): GroupCallController

        fun announcer(): GroupCallAnnouncer
    }

    override fun onReceive(context: Context, intent: Intent) {
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, Entry::class.java)
        when (intent.action) {
            ACTION_HANG_UP -> entry.groupCalls().hangUp()
            ACTION_DECLINE_RING -> intent.getStringExtra(EXTRA_CALL_ID)?.let(entry.announcer()::declineRing)
        }
    }

    companion object {
        private const val ACTION_HANG_UP = "com.nyx.nyxchat.gcall.HANG_UP_FROM_NOTIFICATION"
        private const val ACTION_DECLINE_RING = "com.nyx.nyxchat.gcall.DECLINE_RING"
        private const val EXTRA_CALL_ID = "com.nyx.nyxchat.gcall.CALL_ID"

        fun hangUp(context: Context): Intent = Intent(context, GroupCallNotificationReceiver::class.java).setAction(ACTION_HANG_UP)

        fun declineRing(context: Context, callId: String): Intent = Intent(context, GroupCallNotificationReceiver::class.java).setAction(ACTION_DECLINE_RING).putExtra(EXTRA_CALL_ID, callId)
    }
}
