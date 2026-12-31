package com.nyx.nyxchat.domain.whistle

/** What a mailbox owes besides its messages: an unconfirmed accept, group frames and control frames. */
fun interface MailboxOutbox {
    /** Sends what is owed from the mailbox [did] on its own link, which came up at [queuedBy]. No other mailbox is dialled or written to. */
    suspend fun flush(did: String, queuedBy: Long)
}
