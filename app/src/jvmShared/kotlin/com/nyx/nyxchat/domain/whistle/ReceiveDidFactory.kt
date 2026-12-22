package com.nyx.nyxchat.domain.whistle

import java.io.IOException

/** A mailbox could not be brought up: its link did not authenticate, or the mediator refused something it needs. */
class MailboxUnavailableException : IOException("A private mailbox could not be prepared")

/**
 * Where every receive DID of a new contact or group comes from. With the maximum anonymity mode on
 * it is a mailbox, minted, recorded and connected on its own link before [create] returns; with the
 * mode off it is an ordinary DID, and the main socket is up before the caller advertises it.
 */
interface ReceiveDidFactory {
    /**
     * A new receive DID for [conversation] (null while the DID belongs to an invite that has no chat yet). [replaces] is
     * the DID of the chat that moves onto it, recorded with the mailbox before the DID is returned.
     *
     * @throws MailboxUnavailableException when the mode is on and the mailbox could not be prepared
     */
    suspend fun create(serviceEndpoint: String, routingKeys: List<String>, conversation: String? = null, replaces: String? = null): String

    /** Whether new receive DIDs are mailboxes: the maximum anonymity mode is on. */
    fun usesMailboxes(): Boolean

    /** [did] now carries [conversation]. A DID that is no mailbox is left alone. */
    suspend fun bind(did: String, conversation: String)

    /**
     * [did] is no longer wanted (an invite expired, a contact or group went away). A mailbox is marked CLOSING with a due
     * time hours ahead and loses its wake key at once; its `mailbox-close` frame goes later, from [close], so closes do not
     * leave in a run. Returns whether nothing is left to close: true for a DID that is no mailbox or whose row is gone.
     */
    suspend fun discard(did: String): Boolean

    /**
     * Closes the mailbox [did] on the mediator now and forgets it, with its marks. Returns false when the mediator did not
     * acknowledge the close: the row stays CLOSING and the caller tries again later.
     */
    suspend fun close(did: String): Boolean

    companion object {
        /** A build or a test without mailboxes: nothing is made and nothing is closed. */
        val None = object : ReceiveDidFactory {
            override suspend fun create(serviceEndpoint: String, routingKeys: List<String>, conversation: String?, replaces: String?): String = throw MailboxUnavailableException()

            override fun usesMailboxes(): Boolean = false

            override suspend fun bind(did: String, conversation: String) = Unit

            override suspend fun discard(did: String): Boolean = true

            override suspend fun close(did: String): Boolean = true
        }
    }
}
