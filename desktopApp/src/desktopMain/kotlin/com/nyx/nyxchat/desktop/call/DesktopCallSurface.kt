package com.nyx.nyxchat.desktop.call

import com.nyx.nyxchat.R
import com.nyx.nyxchat.data.call.CallSurface
import com.nyx.nyxchat.data.call.MissedCallCover
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.desktop.ports.DesktopLanguageRepository
import com.nyx.nyxchat.desktop.shell.FocusState
import com.nyx.nyxchat.desktop.shell.NotificationSink
import com.nyx.nyxchat.desktop.shell.RingNotification
import com.nyx.nyxchat.desktop.shell.RingPath
import com.nyx.nyxchat.desktop.shell.ShellCommands
import com.nyx.nyxchat.desktop.shell.SystemFocus
import com.nyx.nyxchat.desktop.shell.WindowFocus
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.resources.AndroidResources
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What a call does outside the window: the ring and the missed-call notice. The call window itself rings in the app, and the
 * text is the phone's generic one. Do Not Disturb is absolute: under it nothing sounds, nothing is posted and the window stays
 * where it is. The ring's own looped tone plays only when the system says Do Not Disturb is off; where it cannot say (macOS
 * without Full Disk Access, a Linux with neither GNOME nor KDE) the call rings through the system's notification, in front of the
 * window too and again every few seconds, which the system silences under Focus. A chat
 * that is muted rings with no sound and does not raise the window either; the call state says both through `aloud`.
 */
@Singleton
class DesktopCallSurface internal constructor(
    private val sink: NotificationSink,
    private val systemFocus: SystemFocus,
    private val inForeground: () -> Boolean,
    private val arrivals: () -> Int,
    private val locale: () -> Locale,
    private val ringtone: Ringtone,
    private val raiseWindow: () -> Unit,
    private val connect: () -> Unit,
) : CallSurface {
    @Inject
    constructor(
        sink: NotificationSink,
        systemFocus: SystemFocus,
        focus: WindowFocus,
        languages: DesktopLanguageRepository,
        ringtone: ClipRingtone,
        commands: ShellCommands,
        sockets: dagger.Lazy<WebSocketManager>,
    ) : this(sink, systemFocus, focus::active, focus::arrivals, { languages.locale.value }, ringtone, commands::requestRaise, { sockets.get().connect() })

    private val ring = RingNotification(sink, systemFocus)
    private var ringing = false

    /** The sink cannot say what still stands, so what was posted counts as standing until it is withdrawn. */
    private val missedCover = MissedCallCover()

    /** [arrivals] as it was when [missedCover] was last read. */
    private var arrivalsSeen = 0

    @Synchronized
    override fun raiseRing(aloud: Boolean) {
        val path = ring.path()
        if (path == RingPath.NONE) {
            ringtone.stop()
            if (ringing) ring.end(RING_ID)
            ringing = false
            return
        }
        if (aloud && path == RingPath.IN_APP) ringtone.start() else ringtone.stop()
        if (!ringing) {
            val foreground = inForeground()
            if (aloud && path == RingPath.SYSTEM) {
                ring.begin(RING_ID, text(R.string.call_notification_incoming), repeat = true)
            } else if (!foreground) {
                ring.begin(RING_ID, text(R.string.call_notification_incoming))
            }
            if (aloud && !foreground) raiseWindow()
        }
        ringing = true
    }

    @Synchronized
    override fun clearRing() {
        ringtone.stop()
        if (ringing) ring.end(RING_ID)
        ringing = false
    }

    @Synchronized
    override fun postMissedCall(callId: CallId?) {
        if (systemFocus.state() == FocusState.ON) return
        forgetSeen()
        missedCover.posted(callId, standing = missedCover.recorded)
        sink.show(MISSED_ID, text(R.string.call_notification_missed))
    }

    @Synchronized
    override fun withdrawMissedCall(callId: CallId) {
        forgetSeen()
        if (missedCover.handled(callId)) sink.cancel(MISSED_ID)
    }

    /** What was posted before the window last came to the front was seen there, and no longer holds a later notice up. */
    private fun forgetSeen() {
        val now = arrivals()
        if (now == arrivalsSeen) return
        arrivalsSeen = now
        missedCover.cleared()
    }

    override fun hostCall() = Unit

    override fun setScreenVisible(visible: Boolean) = Unit

    override fun fetchCallLane() = connect()

    private fun text(res: Int): String = AndroidResources.string(res, locale())

    private companion object {
        const val RING_ID = 2001
        const val MISSED_ID = 2002
    }
}
