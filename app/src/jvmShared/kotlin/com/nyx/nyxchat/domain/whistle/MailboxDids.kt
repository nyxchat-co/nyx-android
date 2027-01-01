package com.nyx.nyxchat.domain.whistle

/**
 * Which of our DIDs are mailboxes of the maximum anonymity mode (`docs/protocols/mailboxes.md`). A
 * mailbox DID has its own socket and is never advertised, funded or bound on the main one, so every
 * list that feeds the main socket leaves them out through here.
 */
interface MailboxDids {
    /** Whether [did] is a mailbox DID. */
    suspend fun isMailbox(did: String): Boolean

    /**
     * Whether [did] must stay off the main socket: a mailbox, or a DID that cannot be told from one. A send path asks this and
     * not [isMailbox], so a lookup that cannot answer sends nothing instead of falling through to the main socket.
     */
    suspend fun isMailboxOrUnknown(did: String): Boolean = isMailbox(did)

    /** Whether [did] was a mailbox that is closed by now: it stays one, and no link of it comes up again. */
    suspend fun isClosed(did: String): Boolean = false

    /** [dids] without the mailbox DIDs, in their order. */
    suspend fun withoutMailboxes(dids: List<String>): List<String>

    /** Whether any mailbox exists. */
    suspend fun hasAny(): Boolean

    /** Whether a mailbox still waits for its old DID to be closed: that close goes over the main socket. */
    suspend fun anyRebinding(): Boolean = false

    /** The DIDs that chats on a mailbox are moving back to and that have no answer yet. */
    suspend fun movingBack(): List<String> = emptyList()

    /** The own DID of the chat whose unconfirmed move names [did] as its new one, null when no move does. */
    suspend fun pendingOldOf(did: String): String? = null
}
