package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.ui.chat.selection.MessageAction
import com.nyx.nyxchat.ui.chat.selection.MessageSelectionRules

/**
 * The menu of one [message]: what a selection of it alone offers, with Reply where the chat takes one and the quick
 * reactions where the message takes a reaction.
 */
internal fun messageMenuOf(
    message: Message,
    conversation: Conversation?,
    canReply: Boolean,
    isOwn: (Message) -> Boolean,
    pinnedIds: Set<String>,
    quickReactions: List<String>,
    heldReaction: String?,
    onReply: () -> Unit,
    onReact: (String) -> Unit,
    onMoreReactions: () -> Unit,
    onAction: (MessageAction) -> Unit,
    onSelect: () -> Unit,
    takesActions: Boolean = true,
): MessageMenuUi {
    val only = listOf(message)
    val takesReaction = takesActions && MessageSelectionRules.reactionTarget(only, conversation) != null
    return MessageMenuUi(
        reactions = if (takesReaction) ReactionChoicesUi(quickReactions, heldReaction, onReact, onMoreReactions) else null,
        onReply = onReply.takeIf { canReply },
        actions = MessageSelectionRules.actionsOf(only, conversation, canReply, isOwn, pinnedIds, takesActions),
        onAction = onAction,
        onSelect = onSelect,
    )
}
