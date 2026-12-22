package com.nyx.nyxchat.domain.notification

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.notification.model.NotificationKind

/**
 * The notification kind an arrival in a conversation of [type] posts: the whistle kind for a
 * whistle thread, the chat kind for a contact, a group or the note to self; both say "New message".
 *
 * A hidden conversation ([isHidden]) posts the chat kind whatever its type, so the shade, the
 * notification text and the screen it opens say nothing of a hidden whistle.
 */
fun notificationKindOf(type: ConversationType, isHidden: Boolean): NotificationKind = when {
    isHidden -> NotificationKind.CHAT
    type == ConversationType.WHISTLE -> NotificationKind.WHISTLE
    // A frame never resolves to the note-to-self conversation, which has no DID to address
    else -> NotificationKind.CHAT
}

/**
 * Announces a message stored in [conversation]. A visible chat names itself, so a tap on the
 * notification can open it; a hidden chat and a whistle never do, since the notification says
 * nothing of them.
 */
fun IncomingNotifier.notifyStored(conversation: Conversation) {
    val kind = notificationKindOf(conversation.type, conversation.isHidden)
    if (kind == NotificationKind.CHAT && !conversation.isHidden) notifyChatIncoming(conversation.id) else notifyIncoming(kind)
}
