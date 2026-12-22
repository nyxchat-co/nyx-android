package com.nyx.nyxchat.domain.conversation

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType

/**
 * Where a delete of a conversation can also reach the other side: the answer behind the "also
 * delete for ..." choice of the delete dialogs.
 */
object DeleteReach {

    /**
     * Whether deleting [conversation] can ask the other side to delete too: an ACTIVE direct chat
     * (`chat-delete`), an ACTIVE group (the leave carries `"erase": true`) and a PENDING or ACTIVE
     * whistle (`erase` to the organisation). A closed conversation has nobody left to ask, and a
     * note to self has no other side.
     */
    fun offeredFor(conversation: Conversation): Boolean = when (conversation.type) {
        ConversationType.DIRECT, ConversationType.GROUP -> conversation.status == ConversationStatus.ACTIVE
        ConversationType.WHISTLE -> conversation.status == ConversationStatus.PENDING || conversation.status == ConversationStatus.ACTIVE
        ConversationType.NOTE_TO_SELF -> false
    }
}
