package com.nyx.nyxchat.domain.whistle

/** Sends again what failed from one mailbox, once its link is up. */
fun interface MailboxRetries {
    suspend fun fromMailbox(did: String)
}
