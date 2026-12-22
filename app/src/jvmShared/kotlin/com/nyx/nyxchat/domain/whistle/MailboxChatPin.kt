package com.nyx.nyxchat.domain.whistle

/** What a chat on screen asks of the mailbox link it may run on: stay up while the chat is open. A chat with no mailbox has nothing to hold. */
interface MailboxChatPin {
    /** Keeps the link of [conversationId]'s mailbox up, dialling at once, until [unpin]. */
    fun pin(conversationId: String)

    fun unpin(conversationId: String)
}
