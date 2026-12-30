package com.nyx.nyxchat.domain.call.model

/**
 * The other side of a call: an `ACTIVE` `DIRECT` conversation whose contact is not blocked
 * (`docs/protocols/calls.md`, "The call protocol `navia-call/1.0`").
 *
 * The inbound path resolves it from a signal's `from` and `to[0]` before the signal reaches
 * `CallManager`, so a signal arrives already tied to the conversation that authorises it.
 * Two of them are the same peer by [isSame], never by equality: the rest is how the chat stood when it was looked up.
 *
 * [toString] leaves every member out: a DID in a log links a relationship.
 */
data class CallPeer(
    /** The `conversations.id` of the direct conversation. */
    val conversationId: String,
    /** Our pairwise DID in that conversation: the `from` of everything we send. */
    val ourDid: String,
    /** The contact's pairwise DID: the `to` of everything we send. */
    val peerDid: String,
    /** The conversation is in the hidden list: a ring from it names nobody and shows no picture, whatever the lock state. */
    val hidden: Boolean = false,
    /** The conversation is muted, always or until a time not yet reached, when the ring arrives: the call rings with no sound and no vibration. */
    val muted: Boolean = false,
    /** Our DID in the chat is a mailbox: a call shows the mediator's TURN server our IP address, so it starts or is answered only after the warning. */
    val mailbox: Boolean = false,
) {
    /** [mailbox] counts: simultaneous calls answer without a tap, and that must not pass the warning about the IP address. */
    fun isSame(other: CallPeer): Boolean = conversationId == other.conversationId && ourDid == other.ourDid && peerDid == other.peerDid && mailbox == other.mailbox

    override fun toString(): String = "CallPeer(…)"
}
