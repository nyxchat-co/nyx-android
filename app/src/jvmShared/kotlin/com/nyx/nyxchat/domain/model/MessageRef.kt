package com.nyx.nyxchat.domain.model

/**
 * Whose message a reference means: the DID it travelled under ([Message.wireSenderId]) and the DIDComm id it gave it. An id is
 * unique per sender, not across senders, so a quote, a receipt or a delete that names a message by
 * its id alone could mean another sender's.
 *
 * Neither value reaches a log: the DIDs and ids are the metadata this app protects.
 */
data class MessageRef(val senderId: String, val wireId: String) {
    override fun toString(): String = "MessageRef(redacted)"
}
