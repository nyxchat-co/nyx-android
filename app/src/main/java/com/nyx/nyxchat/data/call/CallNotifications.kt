package com.nyx.nyxchat.data.call

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.ui.call.CallActivity
import com.nyx.nyxchat.ui.gcall.GroupCallActivity
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelSpec
import com.nyx.nyxchat.ui.notification.NotificationIntents
import com.nyx.nyxchat.ui.notification.NotificationRoute
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The call notifications (`docs/protocols/calls.md`, "On the device"). They are generic always, even with the app unlocked:
 * no name and no avatar, so a notification listener or a watch learns nothing more than "a call".
 * Every action is an explicit, immutable intent, never a trampoline. Decline is a broadcast, so it opens nothing.
 */
@Singleton
class CallNotifications @Inject constructor(
    @ApplicationContext private val context: Context,
    private val strings: AppLanguageStrings,
    private val intents: NotificationIntents,
) {
    private val caller: Person = Person.Builder().setName(strings.getString(R.string.call_caller_generic)).setImportant(true).build()

    /**
     * The generic incoming ring. A [loud] ring loops the channel's ringtone until the ring is answered,
     * declined or over, with its full-screen intent. Any other ring (muted chat, Do Not Disturb, after Answer) goes on the silent
     * incoming channel with its heads-up but no full-screen intent: a muted chat or Do Not Disturb never lights the screen, and `setSilent` would drop the heads-up.
     * While the call screen is up, or opening ([onScreen]), the ring goes on
     * the quiet ongoing channel with no full-screen intent, so no heads-up covers the screen, and
     * [CallRinger] rings in its place. A ring that is [rungByApp] sounds from [CallRinger] too, so it goes on the silent incoming
     * channel, with its full-screen intent: `setSilent` would lose that as well as the heads-up. [timeoutMs] takes a ring posted without the call service away
     * by itself, so it cannot outlive the call in a process that froze or died.
     */
    fun incoming(fullScreenAllowed: Boolean, aloud: Boolean, timeoutMs: Long? = null, onScreen: Boolean = false, rungByApp: Boolean = false): Notification {
        val open = activity(CallActivity.ACTION_SHOW, REQUEST_SHOW)
        val loud = isLoud(aloud) && !onScreen
        val channel = when {
            onScreen -> NotificationChannelSpec.CALLS_ONGOING
            loud && !rungByApp -> NotificationChannelSpec.CALLS_INCOMING
            else -> NotificationChannelSpec.CALLS_INCOMING_SILENT
        }
        return ring(channel, R.string.call_notification_incoming, open, decline(), activity(CallActivity.ACTION_ANSWER, REQUEST_ANSWER))
            .setPriority(if (onScreen) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(onScreen)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setSilent(onScreen)
            .apply { if (fullScreenAllowed && loud) setFullScreenIntent(open, true) }
            .apply { timeoutMs?.let(::setTimeoutAfter) }
            .build()
            .apply { if (loud && !rungByApp) flags = flags or Notification.FLAG_INSISTENT }
    }

    /**
     * The ring of the group call [callId], always loud: a group call that may not sound does not ring. It has the 1:1 ring's shape and
     * says only that a group call started. It goes by itself after [timeoutMs], as no service posts it but where it is [rungByApp].
     */
    fun incomingGroup(callId: String, timeoutMs: Long, rungByApp: Boolean = false): Notification {
        val request = callId.hashCode()
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(context, request, GroupCallActivity.ring(context, callId), flags)
        val decline = PendingIntent.getBroadcast(context, request, GroupCallNotificationReceiver.declineRing(context, callId), flags)
        val channel = if (rungByApp) NotificationChannelSpec.CALLS_INCOMING_SILENT else NotificationChannelSpec.CALLS_INCOMING
        return ring(channel, R.string.gcall_ring_title, open, decline, groupJoin(callId))
            .setContentText(strings.getString(R.string.gcall_ring_title))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setFullScreenIntent(open, true)
            .setTimeoutAfter(timeoutMs)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
            .apply { if (!rungByApp) this.flags = this.flags or Notification.FLAG_INSISTENT }
    }

    /**
     * The way into the group call [callId], which was answered while its window could not open. The call has not begun here, so it has no
     * Hang up, and it goes by itself after [timeoutMs].
     */
    fun answeredGroup(callId: String, timeoutMs: Long): Notification = NotificationChannelSpec.CALLS_ONGOING.builder(context)
        .setSmallIcon(R.drawable.logo)
        .setContentTitle(strings.getString(R.string.call_notification_ongoing))
        .setContentIntent(groupJoin(callId))
        .setCategory(NotificationCompat.CATEGORY_CALL)
        .setOngoing(true)
        .setSilent(true)
        .setTimeoutAfter(timeoutMs)
        .build()

    private fun ring(channel: NotificationChannelSpec, @StringRes title: Int, open: PendingIntent, decline: PendingIntent, answer: PendingIntent) = channel.builder(context)
        .setSmallIcon(R.drawable.logo)
        .setContentTitle(strings.getString(title))
        .setContentIntent(open)
        .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, decline, answer))
        .setCategory(NotificationCompat.CATEGORY_CALL)
        .setOngoing(true)

    /** Whether a ring that is [aloud] may sound: only with the system's Do Not Disturb off, whatever exceptions the user allowed it. */
    fun isLoud(aloud: Boolean): Boolean = aloud && doNotDisturbOff()

    private fun doNotDisturbOff(): Boolean = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL

    /** The call that is on; a [group] call's opens the group call window and its Hang up leaves the group call. */
    fun ongoing(group: Boolean = false): Notification = NotificationChannelSpec.CALLS_ONGOING.builder(context)
        .setSmallIcon(R.drawable.logo)
        .setContentTitle(strings.getString(R.string.call_notification_ongoing))
        .setContentIntent(if (group) groupWindow() else activity(CallActivity.ACTION_SHOW, REQUEST_SHOW))
        .setStyle(NotificationCompat.CallStyle.forOngoingCall(caller, if (group) groupHangUp() else activity(CallActivity.ACTION_HANG_UP, REQUEST_HANG_UP)))
        .setCategory(NotificationCompat.CATEGORY_CALL)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .build()

    /** A tap opens the app past the PIN when it is locked: on the call log, or on the chats for a [group] call, which the log does not list. */
    fun missed(group: Boolean = false): Notification = NotificationChannelSpec.CALLS_MISSED.builder(context)
        .setSmallIcon(R.drawable.logo)
        .setContentTitle(strings.getString(R.string.call_notification_missed))
        .setContentIntent(intents.forRoute(if (group) NotificationRoute.CHAT_LIST else NotificationRoute.CALLS))
        .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
        .setAutoCancel(true)
        .setSilent(!doNotDisturbOff())
        .build()

    private fun decline(): PendingIntent {
        val intent = Intent(context, CallDeclineReceiver::class.java).setAction(CallDeclineReceiver.ACTION)
        return PendingIntent.getBroadcast(context, REQUEST_DECLINE, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun groupWindow(): PendingIntent = PendingIntent.getActivity(context, REQUEST_GROUP_SHOW, GroupCallActivity.intent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun groupJoin(callId: String): PendingIntent = PendingIntent.getActivity(context, callId.hashCode(), GroupCallActivity.join(context, GroupCallJoin(callId, GroupCallOrigin.RING)), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun groupHangUp(): PendingIntent = PendingIntent.getBroadcast(context, REQUEST_GROUP_HANG_UP, GroupCallNotificationReceiver.hangUp(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun activity(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, CallActivity::class.java).setAction(action)
        return PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    companion object {
        /** The service's notification for a call that does not ring here: the ongoing call, or one that rings nobody. */
        const val FOREGROUND_ID = 3_001
        const val MISSED_ID = 3_002

        /** The incoming ring posted without the call service, apart from the service's own [FOREGROUND_ID]. */
        const val RING_ID = 3_003

        /**
         * The service's ring on the loud channel, on the silent one, and the quiet one while the call screen is up or opening. Each kind
         * has an id of its own, so the service moves from one to the next with a `startForeground` while it is still in the foreground,
         * and never leaves it in between. The loud one is always a new notification: the system opens no full-screen intent for an update.
         */
        const val LOUD_RING_FOREGROUND_ID = 3_004
        const val QUIET_RING_FOREGROUND_ID = 3_005
        const val SCREEN_RING_FOREGROUND_ID = 3_006

        /** The service's ring of a group call, where the app rings itself. */
        const val GROUP_RING_FOREGROUND_ID = 3_007

        private const val REQUEST_SHOW = 1
        private const val REQUEST_ANSWER = 2
        private const val REQUEST_DECLINE = 3
        private const val REQUEST_HANG_UP = 4
        private const val REQUEST_GROUP_SHOW = 6
        private const val REQUEST_GROUP_HANG_UP = 7
    }
}

internal fun Context.postCallNotification(id: Int, notification: Notification) {
    try {
        getSystemService(NotificationManager::class.java)?.notify(id, notification)
    } catch (e: SecurityException) {
        Logger.w(TAG, "Call notification refused: ${e.javaClass.simpleName}")
    }
}

internal fun Context.cancelCallNotification(id: Int) {
    try {
        getSystemService(NotificationManager::class.java)?.cancel(id)
    } catch (e: RuntimeException) {
        Logger.w(TAG, "Call notification not cleared: ${e.javaClass.simpleName}")
    }
}

private const val TAG = "CallNotifications"
