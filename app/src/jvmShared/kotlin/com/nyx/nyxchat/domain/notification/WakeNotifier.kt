package com.nyx.nyxchat.domain.notification

import com.nyx.nyxchat.domain.notification.model.NotificationKind

/**
 * How a push wake shows what it announced (`docs/protocols/push.md`, "The push"): the only thing a
 * wake does. `SystemIncomingNotifier` implements it, bound in `di/NotificationModule`, beside
 * [IncomingNotifier], whose notifications it shares, one per kind.
 *
 * A port of its own rather than part of [IncomingNotifier]: a wake posts in the foreground too,
 * silently, where a stored arrival posts nothing, and the push registrar asks it whether a message
 * wake can show at all.
 */
interface WakeNotifier {
    /**
     * A wake announced [kinds]: posts the notification of each, every time, duplicates included.
     * In the foreground it posts silently; outside it, a kind's notification alerts as a stored
     * arrival's does. Nothing without the user's permission. Never throws.
     */
    fun notifyWake(kinds: Set<NotificationKind>)

    /**
     * A wake of [NotificationKind.CHAT] when the phone has exactly one chat, [chat] its internal id:
     * the same notification, whose tap opens that chat. Without such a notifier it is a plain wake.
     */
    fun notifyChatWake(chat: String) = notifyWake(setOf(NotificationKind.CHAT))

    /**
     * A wake of [kinds] that may come from a chat the person muted, which cannot be told: posted as
     * [notifyWake] does, but with no sound and no vibration, whatever the alert interval says.
     */
    fun notifyQuietWake(kinds: Set<NotificationKind>) = notifyWake(kinds)

    /**
     * Whether a message wake can show: notifications are allowed and the messages channel is not
     * blocked. The registrar registers `message` only while this holds.
     */
    fun canShowMessageWakes(): Boolean

    /**
     * Whether the ring of an incoming call can show: notifications are allowed and the incoming
     * calls channel is not blocked. The registrar registers `ring` only while this holds, since FCM
     * deprioritises an app whose HIGH-priority messages show nothing (`docs/protocols/calls.md`, "Mediator control plane").
     */
    fun canShowRing(): Boolean
}
