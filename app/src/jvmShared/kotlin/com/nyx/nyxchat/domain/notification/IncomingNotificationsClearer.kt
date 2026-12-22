package com.nyx.nyxchat.domain.notification

import com.nyx.nyxchat.domain.notification.model.NotificationKind

/**
 * Takes back what [IncomingNotifier] posted once the user has seen what it announces
 * (`docs/protocols/push.md`, "What a woken app does": each kind's notification stays until the user opens the list
 * that shows it, the chat list for chat messages and connections, the Whistles tab for whistle
 * messages). `SystemIncomingNotifier` implements it, bound in `di/NotificationModule`.
 *
 * A port of its own rather than part of [IncomingNotifier], so the inbound handlers stay the only
 * callers that can post (`IncomingNotifierCallersTest`).
 *
 * The app lock calls neither function: what was posted before or after the lock stays in the shade
 * until the user is past the PIN and on the list that shows it (R7).
 */
interface IncomingNotificationsClearer {
    /**
     * Removes the notifications of [kinds] and forgets when they last alerted; the others stay as
     * they are. For a list on screen with the kinds it shows, and for a logout with all of them.
     * Never throws.
     */
    fun clearIncoming(kinds: Set<NotificationKind> = NotificationKind.entries.toSet())

    /**
     * When the showing notification of [kind] was first posted, or null when none is showing. A
     * kind's updates keep that time, so it marks where what the notification announces begins.
     */
    fun showingSince(kind: NotificationKind): Long?

    /**
     * Keeps the notifications but forgets when they last alerted, so the next arrival of each kind
     * alerts even while its notification still shows. For the app's return to the foreground: an
     * arrival after the user has been in the app is news again. Never throws.
     */
    fun forgetAlerts()
}
