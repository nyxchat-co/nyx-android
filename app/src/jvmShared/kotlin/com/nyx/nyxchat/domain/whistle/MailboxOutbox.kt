package com.nyx.nyxchat.domain.whistle

/** What a mailbox owes besides its messages: an unconfirmed accept, group frames and control frames. */
interface MailboxOutbox {
    /**
     * Sends what is owed from the mailbox [did] on its own link, which came up at [queuedBy]; with [reports] that may be a report of this
     * device's keys as well, the link having been dialled by the sweep. No other mailbox is dialled or written to.
     */
    suspend fun flush(did: String, queuedBy: Long, reports: Boolean = false)

    /** A session arrived between [ourDid], a held mailbox or the device DID behind one, and [peerDid]: what waited for it goes on its link while up. */
    suspend fun sessionArrived(ourDid: String, peerDid: String) = Unit
}
