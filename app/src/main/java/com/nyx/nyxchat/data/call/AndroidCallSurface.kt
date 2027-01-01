package com.nyx.nyxchat.data.call

import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.domain.call.LockScreenCallsPrompt
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.notification.PushRingNotices
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The OS side of the call effects (`docs/protocols/calls.md`, "On the device"): the ring goes to [RingPresenter]; the call service, the
 * missed-call notice and the foreground dial are started from here.
 *
 * The socket manager and the notification builder are [dagger.Lazy], so a ring wake without keys
 * builds neither.
 */
@Singleton
class AndroidCallSurface @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notifications: dagger.Lazy<CallNotifications>,
    private val socket: dagger.Lazy<WebSocketManager>,
    private val presenter: RingPresenter,
    private val engagement: CallEngagement,
    private val lockScreenOffer: LockScreenCallsPrompt,
    private val notices: PushRingNotices,
) : CallSurface {
    /** The last missed call was posted over one that still stood: the two share [CallNotifications.MISSED_ID]. */
    @Volatile
    private var missedBefore = false

    private val missedCover = MissedCallCover()

    /** When the last missed call was posted: the system lists a notification a moment after it was handed over. */
    @Volatile
    private var missedPostedAt: Long? = null

    /** The platform refused the last [hostCall]: the call has no service until a call screen is visible. */
    @Volatile
    private var callRefused = false

    /** The same for the last [hostGroupCall], which a 1:1 [clearRing] does not touch. */
    @Volatile
    private var groupRefused = false

    override fun hostCall() {
        callRefused = !startHost()
    }

    override fun hostGroupCall() {
        groupRefused = !startHost()
    }

    private fun startHost(): Boolean {
        val started = CallService.start(context)
        if (!started) Logger.w(TAG, "Call service not started: the platform refused a background start")
        return started
    }

    override fun retryHost() {
        if (callRefused) hostCall()
        if (groupRefused && engagement.groupEngaged) hostGroupCall() else groupRefused = false
    }

    override fun followRing(callId: CallId?, aloud: Boolean) = presenter.follow(callId, aloud)

    override fun raiseRing(aloud: Boolean) = presenter.raise(aloud)

    override fun raiseNewRing(aloud: Boolean) = presenter.raise(aloud, refusedAnswer = true)

    override fun clearRing() {
        callRefused = false
        presenter.end()
    }

    override fun setScreenVisible(visible: Boolean) {
        presenter.screenVisible(visible)
        // A visible activity is an exemption from the background start rules: the service the background refused starts now
        if (visible) retryHost()
    }

    override fun postMissedCall(callId: CallId?) {
        missedBefore = context.getSystemService(NotificationManager::class.java)?.activeNotifications.orEmpty().any { it.id == CallNotifications.MISSED_ID }
        val now = SystemClock.elapsedRealtime()
        // Calls read off a queue together are posted faster than the system lists them
        missedCover.posted(callId, standing = missedBefore || missedPostedAt?.let { now - it < LISTED_WITHIN_MS } == true)
        missedPostedAt = now
        context.postCallNotification(CallNotifications.MISSED_ID, notifications.get().missed())
        lockScreenOffer.onMissedCall()
    }

    override fun withdrawMissedCall(callId: CallId) {
        if (missedCover.handled(callId)) clearMissedCall()
    }

    override fun clearMissedCall() {
        missedCover.cleared()
        missedPostedAt = null
        context.cancelCallNotification(CallNotifications.MISSED_ID)
    }

    override fun takeBackMissedCall() {
        if (!missedBefore) clearMissedCall()
    }

    override fun pushRingStarted() = notices.pushRingStarted()

    override fun pushRingOver(opened: Boolean) = notices.pushRingOver(opened)

    /** From the foreground only: `FETCHING` dials with the session the PIN just opened. */
    override fun fetchCallLane() {
        socket.get().connectForRing()
    }

    private companion object {
        const val LISTED_WITHIN_MS = 2_000L
        const val TAG = "CallSurface"
    }
}
