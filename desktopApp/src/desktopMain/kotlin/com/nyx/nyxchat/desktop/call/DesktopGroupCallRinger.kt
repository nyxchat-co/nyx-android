package com.nyx.nyxchat.desktop.call

import com.nyx.nyxchat.R
import com.nyx.nyxchat.desktop.ports.DesktopLanguageRepository
import com.nyx.nyxchat.desktop.shell.NotificationSink
import com.nyx.nyxchat.desktop.shell.RingNotification
import com.nyx.nyxchat.desktop.shell.RingPath
import com.nyx.nyxchat.desktop.shell.ShellCommands
import com.nyx.nyxchat.desktop.shell.SystemFocus
import com.nyx.nyxchat.desktop.shell.WindowFocus
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.domain.gcall.GroupCallRinger
import com.nyx.nyxchat.resources.AndroidResources
import com.nyx.nyxchat.ui.gcall.GroupCallJoins
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeAction
import com.nyx.nyxchat.ui.inapp.NoticeText
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.inapp.NyxNotice
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The ring of a group call: the banner with a Join button, generic text only, and, behind the window or where the system cannot say
 * whether Focus is on, the system's notification, which brings the window forward and, when Focus is unknown, goes on for a while.
 * Do Not Disturb is absolute: under it nothing shows. Joining opens the call window, which asks to join first.
 */
@Singleton
class DesktopGroupCallRinger internal constructor(
    private val notifier: InAppNotifier,
    sink: NotificationSink,
    systemFocus: SystemFocus,
    private val inForeground: () -> Boolean,
    private val locale: () -> Locale,
    private val raiseWindow: () -> Unit,
) : GroupCallRinger {
    @Inject
    constructor(
        notifier: InAppNotifier,
        sink: NotificationSink,
        systemFocus: SystemFocus,
        focus: WindowFocus,
        languages: DesktopLanguageRepository,
        commands: ShellCommands,
    ) : this(notifier, sink, systemFocus, focus::active, { languages.locale.value }, commands::requestRaise)

    private val ring = RingNotification(sink, systemFocus)

    override fun ring(call: GroupCall) {
        val path = ring.path()
        if (path == RingPath.NONE) return
        val join = NoticeAction(R.string.gcall_join) {
            ring.end(RING_ID)
            GroupCallJoins.request(GroupCallJoin(call.callId, GroupCallOrigin.RING))
        }
        notifier.show(NyxNotice(NoticeTone.Info, NoticeText(R.string.gcall_ring_title), action = join, returns = true))
        if (inForeground() && path == RingPath.IN_APP) return
        ring.begin(RING_ID, AndroidResources.string(R.string.gcall_ring_title, locale()), repeat = path == RingPath.SYSTEM, forMs = RING_MS)
        if (!inForeground()) raiseWindow()
    }

    private companion object {
        const val RING_ID = 2003
        const val RING_MS = 30_000L
    }
}
