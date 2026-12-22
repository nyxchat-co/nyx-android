package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.chat.usecase.GetChatMessagesUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Where the unread messages of the chat began when it was opened: the first of them and how many
 * there were. Fixed for as long as the chat is open, so the divider above [messageId] stays put while
 * newer messages arrive under it.
 */
data class UnreadAnchor(val messageId: String, val count: Int)

/**
 * Reads the [UnreadAnchor] of a chat once, before opening the chat marks its messages read.
 */
internal class ChatUnread(
    private val chat: ChatSession,
    private val chatWindow: ChatWindow,
    private val getChatMessagesUseCase: GetChatMessagesUseCase,
) {
    private var captured = false

    /**
     * Records the anchor from the first look at the chat's [messages]. A run of unread messages that
     * reaches past the window is counted by the conversation and its first message is looked up, then
     * the window is grown to hold it, within [ChatWindow.UNREAD_WINDOW_MAX]; when it cannot be held
     * there is no anchor. A chat with nothing unread, or marked unread by hand, has none.
     */
    suspend fun captureOnce(conversation: Conversation, messages: List<Message>, hasOlder: Boolean) {
        if (captured) return
        val ownDid = chat.state.value.currentUserDid ?: return
        captured = true
        val unread = messages.filter { it.senderId != ownDid && it.status != MessageStatus.READ && it.type != MessageType.SYSTEM }
        val beyondWindow = hasOlder && conversation.unreadCount > unread.size
        val firstId = if (beyondWindow) getChatMessagesUseCase.firstUnreadId(chat.conversationId, ownDid) else unread.firstOrNull()?.id
        val count = if (beyondWindow) conversation.unreadCount else unread.size
        if (firstId == null || count == 0) return
        val anchor = UnreadAnchor(firstId, count)
        if (!beyondWindow) {
            setAnchor(anchor)
            return
        }
        // Set once the window holds the message, so a hold that fails leaves the list as it was. The
        // collector that called this cannot wait for it: the window lands through that collector.
        chat.scope.launch { if (chatWindow.hold(firstId)) setAnchor(anchor) }
    }

    private fun setAnchor(anchor: UnreadAnchor) = chat.state.update { it.copy(unreadAnchor = anchor) }
}
