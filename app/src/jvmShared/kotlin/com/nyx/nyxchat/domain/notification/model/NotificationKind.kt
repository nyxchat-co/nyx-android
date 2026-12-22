package com.nyx.nyxchat.domain.notification.model

/**
 * What a notification says arrived, and all it says (`docs/protocols/push.md`, "What a woken app does").
 * Each kind has one fixed text and one notification of its own; no
 * notification names a sender, a conversation, an organisation or a count.
 *
 * [CHAT], [WHISTLE] and [CONNECTION] are what an open socket stores and what a push wake carries;
 * [MESSAGE] comes only from a wake the app cannot read.
 */
enum class NotificationKind {
    /** A message from a contact or in a group: "New message", the text a whistle also posts. */
    CHAT,

    /** A message in a whistle thread, an organisation's accept or close included: "New message", the same text as a chat. */
    WHISTLE,

    /** Someone accepted an invite of ours, or a solicited invite arrived: "New connection". */
    CONNECTION,

    /**
     * Something arrived whose kind the app cannot read: a wake that opens under no device push key,
     * whose format or kinds the app does not know, or that FCM dropped: the neutral
     * "New message". Its tap opens the chat list.
     */
    MESSAGE,

    /** Someone reacted to a message of ours in a direct or group chat: "Someone reacted to your message". Its tap opens the chat list. */
    REACTION,
}
