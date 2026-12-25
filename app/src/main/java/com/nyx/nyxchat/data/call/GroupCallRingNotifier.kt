package com.nyx.nyxchat.data.call

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.domain.gcall.GroupCallRinger
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.ui.gcall.GroupCallActivity
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelSpec
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The ring of a group call that started (`docs/protocols/group-calls.md`, "Announcing"): the ringtone of an incoming call with
 * Join and Decline, in front of the app or after the start's own wake. Generic text only. It stops on Join, on Decline, when the
 * call ends, when the app locks, and by itself once the start is [GroupCallRules.RING_MAX_AGE_MS] old.
 */
@Singleton
class GroupCallRingNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val strings: AppLanguageStrings,
) : GroupCallRinger,
    AppLockCleanup {
    override fun ring(call: GroupCall) {
        val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!permitted) return
        val left = GroupCallRules.RING_MAX_AGE_MS - (System.currentTimeMillis() - call.receivedAtMs)
        if (left <= 0) return
        val join = PendingIntent.getActivity(
            context,
            call.callId.hashCode(),
            GroupCallActivity.join(context, GroupCallJoin(call.callId, GroupCallOrigin.RING)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val decline = PendingIntent.getBroadcast(
            context,
            call.callId.hashCode(),
            GroupCallNotificationReceiver.declineRing(context, call.callId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationChannelSpec.CALLS_INCOMING.builder(context)
            .setSmallIcon(R.drawable.logo)
            .setContentTitle(strings.getString(R.string.gcall_ring_title))
            .setContentIntent(join)
            .addAction(0, strings.getString(R.string.call_decline), decline)
            .addAction(0, strings.getString(R.string.gcall_join), join)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(left)
            .build()
            .apply { flags = flags or Notification.FLAG_INSISTENT }
        NotificationManagerCompat.from(context).notify(TAG, call.callId.hashCode(), notification)
    }

    override fun stop(callId: String) {
        NotificationManagerCompat.from(context).cancel(TAG, callId.hashCode())
    }

    override suspend fun onLocked() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.activeNotifications.filter { it.tag == TAG }.forEach { manager.cancel(TAG, it.id) }
    }

    private companion object {
        const val TAG = "gcall-ring"
    }
}
