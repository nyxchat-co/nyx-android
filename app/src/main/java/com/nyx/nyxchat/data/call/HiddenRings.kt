package com.nyx.nyxchat.data.call

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.LockScreenCallsPrompt
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Notices a ring that a ColorOS phone kept off its lock screen (`docs/protocols/calls.md`, "On the device"): it rang aloud for
 * [NOTICE_MS] on a locked phone and no screen of ours came up. The app cannot read the switches that decide it, only this. A ring that
 * the person silenced or hid, or that full-screen calls turned off explain, does not count.
 */
@Singleton
class HiddenRings @Inject constructor(
    @ApplicationContext private val context: Context,
    private val ringer: CallRinger,
    private val offer: LockScreenCallsPrompt,
    private val directCalls: dagger.Lazy<CallController>,
) {
    /** Whose ring is watched: one to one, or a group's. */
    enum class Screen { DIRECT, GROUP }

    private val handler = Handler(Looper.getMainLooper())

    /** A loud ring began, with no screen of its own yet; [screenShown] says whether the 1:1 call screen is up by the time it is asked. */
    fun began(ring: Screen, screenShown: () -> Boolean) {
        if (!onColorOs() || !ringer.keyguardLocked() || !ringer.mayUseFullScreen()) return
        handler.postAtTime({ if (!screenShown() && hidden(ring)) offer.onHiddenRing() }, ring, SystemClock.uptimeMillis() + NOTICE_MS)
    }

    /** [ring] shows its screen or is over. */
    fun over(ring: Screen) = handler.removeCallbacksAndMessages(ring)

    private fun hidden(ring: Screen): Boolean {
        if (!context.doNotDisturbOff() || !ringer.keyguardLocked()) return false
        // A group call of a muted or hidden chat does not ring at all
        if (ring == Screen.GROUP) return true
        val call = directCalls.get().state.value
        return call.ringsWithSound && call.livePeers.peers.none { it.hidden }
    }

    internal companion object {
        /** Well past the time a launched screen has to show, so one still on its way is not taken for a hidden ring. */
        const val NOTICE_MS = 2 * CallRinger.LAUNCH_TIMEOUT_MS
    }
}
