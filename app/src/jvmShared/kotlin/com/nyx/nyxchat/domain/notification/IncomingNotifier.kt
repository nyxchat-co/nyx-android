package com.nyx.nyxchat.domain.notification

import com.nyx.nyxchat.domain.notification.model.NotificationKind

/**
 * How the inbound handlers tell the person holding the phone that something arrived while Nyx was
 * not in front of them (`docs/protocols/push.md`, "What a woken app does"). The handlers decide what was stored; the
 * UI layer decides how that looks. `SystemIncomingNotifier` implements it, bound in
 * `di/NotificationModule`.
 *
 * Only the inbound handlers call it, so nothing this device sends posts a notification
 * (`IncomingNotifierCallersTest`).
 */
interface IncomingNotifier {
    /**
     * Something of [kind] was stored. Posts that kind's fixed notification while the app is not in
     * the foreground, silently while only a call's window is, and nothing otherwise. Never throws.
     */
    fun notifyIncoming(kind: NotificationKind)

    /**
     * A chat message of the visible conversation [chat] (its internal id) was stored: as
     * [notifyIncoming] of [NotificationKind.CHAT], and a tap opens the chat while no message of
     * another chat waits beside it.
     */
    fun notifyChatIncoming(chat: String) = notifyIncoming(NotificationKind.CHAT)

    /**
     * Messages of [kind] that are old by now were stored: posts that kind's notification without sound or vibration while the
     * app is not in the foreground, and nothing otherwise. Never throws.
     */
    fun notifyLate(kind: NotificationKind)
}
