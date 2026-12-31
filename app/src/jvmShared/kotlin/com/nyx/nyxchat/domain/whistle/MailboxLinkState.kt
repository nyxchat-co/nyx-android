package com.nyx.nyxchat.domain.whistle

/** Whether the link of one of our mailboxes is up, so that a frame goes on it without a dial. */
fun interface MailboxLinkState {
    fun isUp(whistleDid: String): Boolean
}
