package com.nyx.nyxchat.domain.model

/** The `type` of each DIDComm message that two or more classes build or match. */
object DidCommTypes {
    const val CHAT_MESSAGE = "https://example.org/protocols/basic/1.0/message"
    const val ATTACHMENT = "https://didcomm.org/navia-media/1.0/attachment"
    const val DELIVERED = "https://didcomm.org/navia/1.0/delivered"

    const val INVITE = "https://didcomm.org/navia/1.0/invite"
    const val INVITE_ACCEPT = "https://didcomm.org/navia/1.0/invite-accept"

    const val GROUP_INVITE = "https://didcomm.org/navia/1.0/group-invite"
    const val GROUP_INVITE_ACCEPT = "https://didcomm.org/navia/1.0/group-invite-accept"
    const val GROUP_MEMBERS = "https://didcomm.org/navia/1.0/group-members"
    const val GROUP_LEAVE = "https://didcomm.org/navia/1.0/group-leave"
    const val GROUP_REMOVE = "https://didcomm.org/navia/1.0/group-remove"

    /** An inviter who did not create the group tells the accepter alone that it was not taken in: `{group_id}`. */
    const val GROUP_REFUSED = "https://didcomm.org/navia/1.0/group-refused"

    /** A contact moves a chat to a new DID: `{did, rk}`, only ever inside the ratchet and never hinted. */
    const val DID_REBIND = "https://didcomm.org/navia/1.0/did-rebind"

    const val PROFILE = "https://didcomm.org/navia/1.0/profile"
    const val GROUP_INFO = "https://didcomm.org/navia/1.0/group-info"

    /** A member starts a group call: `{group_id, call_id, secret, media}` (`docs/protocols/group-calls.md`). */
    const val GCALL_START = "https://didcomm.org/navia/1.0/gcall-start"

    /** The last participant leaves, or the starter cancels: `{group_id, call_id}`. Quiet: it never leaves alone. */
    const val GCALL_END = "https://didcomm.org/navia/1.0/gcall-end"

    /** The ring of a group call on the call lane: `{group_id, call_id}`, after the start went to the same member. */
    const val GCALL_RING = "https://didcomm.org/navia/1.0/gcall-ring"

    /** A member's ring key for its DID in a group: `{group_id, key, n}`. Only its main device sends one; quiet, it never leaves alone. */
    const val GCALL_RING_KEY = "https://didcomm.org/navia/1.0/gcall-ring-key"

    /**
     * The ring key of a linked device, for its own DID, body and rules as [GCALL_RING_KEY]. A type of its own, as a 1.0 app files a
     * device's frame under its person and would put this key over the phone's.
     */
    const val GCALL_RING_KEY_DEVICE = "https://didcomm.org/navia/1.0/gcall-ring-key-device"

    /** One device of ours to the others, inside a `sync` item: this person answered or declined that call. No peer gets it. */
    const val GCALL_HANDLED = "https://didcomm.org/navia/1.0/gcall-handled"

    const val WHISTLE_OPEN = "https://didcomm.org/navia-whistle/2.0/open"
    const val WHISTLE_ACCEPT = "https://didcomm.org/navia-whistle/2.0/accept"
    const val WHISTLE_BUSY = "https://didcomm.org/navia-whistle/2.0/busy"
    const val WHISTLE_CLOSE = "https://didcomm.org/navia-whistle/1.0/close"
    const val WHISTLE_ERASE = "https://didcomm.org/navia-whistle/1.0/erase"

    const val AUTH = "https://didcomm.org/navia/1.0/auth"
    const val ACK = "https://didcomm.org/navia/1.0/ack"
    const val NACK = "https://didcomm.org/navia/1.0/nack"

    /** The mediator's plaintext answer to the AUTH of a closed DID (protocol 5.2). */
    const val CLOSED = "https://didcomm.org/navia/1.0/closed"
}
