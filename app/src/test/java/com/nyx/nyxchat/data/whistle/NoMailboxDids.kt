package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.domain.whistle.MailboxDids

/** [MailboxDids] for a test that has no mailbox: no DID is one, and every list is returned as it is. */
object NoMailboxDids : MailboxDids {
    override suspend fun isMailbox(did: String): Boolean = false

    override suspend fun withoutMailboxes(dids: List<String>): List<String> = dids

    override suspend fun hasAny(): Boolean = false
}
