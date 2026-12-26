package com.nyx.nyxchat.data.call

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.domain.gcall.GroupCallRinger
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.ui.gcall.GroupCallActivity
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The ring of a group call that started (`docs/protocols/group-calls.md`, "Announcing"), in the shape of a 1:1 ring: the same
 * notification, the same channel and, by the same rule ([opensCallScreen]), its own screen ([GroupCallActivity]). Generic text only. It stops
 * on Join and on Decline, turns into one missed call when nobody answered, and goes by itself once the start is
 * [GroupCallRules.RING_MAX_AGE_MS] old.
 */
@Singleton
class GroupCallRingNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notifications: CallNotifications,
    private val ringer: CallRinger,
    private val directCalls: dagger.Lazy<CallController>,
) : GroupCallRinger {
    private val rings = MutableStateFlow(emptySet<String>())

    override val ringing: StateFlow<Set<String>> = rings.asStateFlow()

    override fun ring(call: GroupCall) {
        val left = GroupCallRules.RING_MAX_AGE_MS - (System.currentTimeMillis() - call.receivedAtMs)
        // The notification is what sounds, so without it there is no ring to light the screen for
        if (left <= 0 || !NotificationManagerCompat.from(context).areNotificationsEnabled() || !notifications.isLoud(aloud = true)) return
        val opensScreen = opensCallScreen(
            // The 1:1 screen may still be closing, when its generic ring became this one
            foreground = ringer.appInForeground(withCallScreen = true),
            holdsScreen = directCalls.get().state.value.ringsHere,
            newRing = rings.value.isEmpty(),
            overLockScreen = ringer.mayOpenOverLockScreen(),
        )
        rings.update { it + call.callId }
        ringer.wakeScreen()
        post(RING, call.callId, notifications.incomingGroup(call.callId, left))
        if (opensScreen) openScreen(GroupCallActivity.ring(context, call.callId))
    }

    override fun answered(callId: String) = openScreen(GroupCallActivity.join(context, GroupCallJoin(callId, GroupCallOrigin.RING)))

    override fun stop(callId: String) {
        rings.update { it - callId }
        NotificationManagerCompat.from(context).apply {
            cancel(RING, callId.hashCode())
            cancel(MISSED, callId.hashCode())
        }
    }

    /** Under a tag of its own: the ring's timeout would take down whatever replaced it. */
    override fun missed(callId: String) {
        stop(callId)
        post(MISSED, callId, notifications.missed(group = true))
    }

    private fun openScreen(screen: Intent) {
        try {
            context.startActivity(screen)
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Group call screen not opened: ${e.javaClass.simpleName}")
        }
    }

    private fun post(tag: String, callId: String, notification: Notification) {
        val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (permitted) NotificationManagerCompat.from(context).notify(tag, callId.hashCode(), notification)
    }

    private companion object {
        const val TAG = "GroupCallRing"
        const val RING = "gcall-ring"
        const val MISSED = "gcall-missed"
    }
}
