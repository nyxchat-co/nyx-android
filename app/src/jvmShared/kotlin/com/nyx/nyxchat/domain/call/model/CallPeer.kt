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
    /** Our DID in that conversation, by which the chat is known here. On a linked device it is the account's root, whose key the device does not hold. */
    val ourDid: String,
    /** The contact's pairwise DID: the `to` of everything we send. */
    val peerDid: String,
    /** The conversation is in the hidden list: a ring from it names nobody and shows no picture, whatever the lock state. */
    val hidden: Boolean = false,
    /** The conversation is muted, always or until a time not yet reached, when the ring arrives: the call rings with no sound and no vibration. */
    val muted: Boolean = false,
    /** [wireDid] is a mailbox: a call shows the mediator's TURN server our IP address, so it starts or is answered only after the warning. */
    val mailbox: Boolean = false,
    /** The DID this device made under [ourDid] and speaks as, on a linked device; null where it speaks as [ourDid] itself. */
    val deviceDid: String? = null,
) {
    /**
     * The DID this device speaks as in the chat. Every signal of a call is from it, and where it is a mailbox its link alone carries
     * them, is held for the call and is asked for the relay credentials.
     */
    val wireDid: String get() = deviceDid ?: ourDid

    /**
     * [wireDid] and not [ourDid]: a move of the account's root during a call files the same device DID under a new root.
     * [mailbox] counts: simultaneous calls answer without a tap, and that must not pass the warning about the IP address.
     */
    fun isSame(other: CallPeer): Boolean = conversationId == other.conversationId && wireDid == other.wireDid && peerDid == other.peerDid && mailbox == other.mailbox

    override fun toString(): String = "CallPeer(…)"
}
