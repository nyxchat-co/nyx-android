package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.domain.notification.WakeNotifier
import com.nyx.nyxchat.R
import com.nyx.nyxchat.desktop.ports.DesktopLanguageRepository
import com.nyx.nyxchat.domain.notification.IncomingNotificationsClearer
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.resources.AndroidResources
import com.nyx.nyxchat.utils.logging.Logger
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [IncomingNotifier] over a [NotificationSink], with the rules of the phone's notifier: one fixed text per kind in the language the
 * person picked, no sender, conversation, organisation or count; a chat, a whistle and an unreadable arrival share one notification;
 * nothing while the window has focus; a notification already showing is not posted again within [REALERT_INTERVAL_MS]. Beyond the
 * phone, nothing is posted while the system's Do Not Disturb is on. A muted conversation never reaches it: the inbound handlers
 * check the mute before they call.
 */
@Singleton
class DesktopIncomingNotifier internal constructor(
    private val sink: NotificationSink,
    private val doNotDisturb: DoNotDisturb,
    private val inForeground: () -> Boolean,
    private val locale: () -> Locale,
    private val now: () -> Long,
    private val onUnreadChanged: (Boolean) -> Unit,
) : IncomingNotifier,
    IncomingNotificationsClearer,
    WakeNotifier {
    @Inject
    constructor(sink: NotificationSink, focus: WindowFocus, languages: DesktopLanguageRepository, tray: DesktopTray) : this(
        sink = sink,
        doNotDisturb = systemDoNotDisturb(System.getProperty("os.name")),
        inForeground = focus::active,
        locale = { languages.locale.value },
        now = System::currentTimeMillis,
        onUnreadChanged = tray::setUnread,
    )

    private val lastPostedAt = HashMap<NotificationKind, Long>()
    private val firstPostedAt = HashMap<NotificationKind, Long>()
    private val unseen = LinkedHashSet<NotificationKind>()

    override fun notifyIncoming(kind: NotificationKind) {
        try {
            if (inForeground() || doNotDisturb.active()) return
            synchronized(this) {
                unseen += kind
                onUnreadChanged(true)
                val time = now()
                val last = lastPostedAt[kind]
                if (last != null && time - last < REALERT_INTERVAL_MS) return
                lastPostedAt[kind] = time
                firstPostedAt.putIfAbsent(kind, time)
                sink.show(kind.notificationId, AndroidResources.string(kind.textRes, locale()))
            }
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Notification not posted: ${e.javaClass.simpleName}")
        }
    }

    /** The sink cannot show a notification without sound, so late messages only mark the icon. */
    override fun notifyLate(kind: NotificationKind) {
        try {
            if (inForeground()) return
            synchronized(this) {
                unseen += kind
                onUnreadChanged(true)
            }
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Unread mark not set: ${e.javaClass.simpleName}")
        }
    }

    /** A wake-log hit posts what a stored arrival of the same kind would; there is no push channel to check. */
    override fun notifyWake(kinds: Set<NotificationKind>) = kinds.forEach(::notifyIncoming)

    override fun canShowMessageWakes(): Boolean = true

    override fun canShowRing(): Boolean = true

    override fun clearIncoming(kinds: Set<NotificationKind>) {
        synchronized(this) {
            kinds.forEach { kind ->
                unseen -= kind
                lastPostedAt.remove(kind)
                firstPostedAt.remove(kind)
                if (unseen.none { it.notificationId == kind.notificationId }) sink.cancel(kind.notificationId)
            }
            onUnreadChanged(unseen.isNotEmpty())
        }
    }

    override fun showingSince(kind: NotificationKind): Long? = synchronized(this) { firstPostedAt[kind].takeIf { kind in unseen } }

    override fun forgetAlerts() {
        synchronized(this) { lastPostedAt.clear() }
    }

    private val NotificationKind.notificationId: Int
        get() = when (this) {
            NotificationKind.CHAT, NotificationKind.WHISTLE, NotificationKind.MESSAGE -> MESSAGE_ID
            NotificationKind.CONNECTION -> CONNECTION_ID
            NotificationKind.REACTION -> REACTION_ID
        }

    private val NotificationKind.textRes: Int
        get() = when (this) {
            NotificationKind.CHAT, NotificationKind.WHISTLE, NotificationKind.MESSAGE -> R.string.notification_new_message
            NotificationKind.CONNECTION -> R.string.notification_connection
            NotificationKind.REACTION -> R.string.notification_reaction_body
        }

    private companion object {
        const val TAG = "IncomingNotifier"
        const val MESSAGE_ID = 1001
        const val CONNECTION_ID = 1003
        const val REACTION_ID = 1005
        const val REALERT_INTERVAL_MS = 30 * 60 * 1000L
    }
}
