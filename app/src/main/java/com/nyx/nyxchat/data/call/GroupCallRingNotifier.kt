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
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The ring of a group call that started (`docs/protocols/group-calls.md`, "Announcing"), in the shape of a 1:1 ring: the same
 * notification, the same channel and, by the same rule ([opensCallScreen]), its own screen ([GroupCallActivity]). Generic text only. It stops
 * on Join and on Decline, turns into one missed call when nobody answered, and goes by itself once the start is
 * [GroupCallRules.RING_MAX_AGE_MS] old. Who shows and sounds it is [RingPresenter]'s; the notices that are not the ring are posted here.
 */
@Singleton
class GroupCallRingNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notifications: CallNotifications,
    private val presenter: RingPresenter,
    private val directCalls: dagger.Lazy<CallController>,
) : GroupCallRinger {
    override val ringing: StateFlow<Set<String>> get() = presenter.ringingGroups

    override fun ring(call: GroupCall) {
        val end = call.receivedAtMs + GroupCallRules.RING_MAX_AGE_MS
        // The notification is what sounds, so without it there is no ring to light the screen for
        if (end <= System.currentTimeMillis() || !NotificationManagerCompat.from(context).areNotificationsEnabled() || !notifications.isLoud(aloud = true)) return
        presenter.ringGroup(call.callId, end, holdsScreen = directCalls.get().state.value.ringsHere)
    }

    override fun screenShows(callId: String, visible: Boolean) = presenter.groupScreen(callId, visible)

    /** The platform refuses the window without a word once the person left the app, so the way in is posted first; the window takes it back. */
    override fun answered(callId: String, confirmed: Boolean) {
        // A ring of this same call that its start raised ended as missed when the push's ring was answered
        context.cancelGroupNotification(MISSED, callId)
        context.postGroupNotification(ANSWERED, callId, notifications.answeredGroup(callId, ANSWERED_KEPT_MS))
        // The window of the generic ring shows the same picture, so nothing is to move between the two
        context.openCallScreen(GroupCallActivity.join(context, GroupCallJoin(callId, GroupCallOrigin.RING, confirmed = confirmed)).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
    }

    override fun ended(callId: String) = context.cancelGroupNotification(ANSWERED, callId)

    override fun stop(callId: String) {
        presenter.endGroup(callId)
        listOf(MISSED, ANSWERED).forEach { context.cancelGroupNotification(it, callId) }
    }

    /** Under a tag of its own: the ring's timeout would take down whatever replaced it. */
    override fun missed(callId: String) {
        stop(callId)
        context.postGroupNotification(MISSED, callId, notifications.missed(group = true))
    }

    private companion object {
        const val MISSED = "gcall-missed"
        const val ANSWERED = "gcall-answered"

        /** How long an answer nobody came back to leaves its way in; the chat's strip joins after it. */
        const val ANSWERED_KEPT_MS = 5 * 60_000L
    }
}

/** The group call notifications are told apart by [tag] and call. */
internal fun Context.postGroupNotification(tag: String, callId: String, notification: Notification) {
    val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    if (permitted) NotificationManagerCompat.from(this).notify(tag, callId.hashCode(), notification)
}

internal fun Context.cancelGroupNotification(tag: String, callId: String) = NotificationManagerCompat.from(this).cancel(tag, callId.hashCode())
