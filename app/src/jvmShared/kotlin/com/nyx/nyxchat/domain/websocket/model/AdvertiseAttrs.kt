package com.nyx.nyxchat.domain.websocket.model

/**
 * The attributes one advertise of one of our DIDs carries (`docs/protocols/push.md`, "Advertise attributes and hints"),
 * as they stand with background delivery on.
 *
 * The advertise writer takes them as they are, except that it sends `wake: []` in place of every
 * [wake] while background delivery is off, and that it sends none of them on a connection whose
 * session does not list `push/1`. `call`, `call_auth` and `ring` belong to calls (`docs/protocols/calls.md`, "Mediator control plane"):
 * the writer sends them on a session that lists `call/2`, and `call: false` while calls are off.
 *
 * @property didClass `class`, or null for the closing advertise, which carries none
 * @property wake `wake`: the wake types the DID accepts, empty to clear them
 */
data class AdvertiseAttrs(
    val didClass: DidClass?,
    val wake: Set<WakeType>,
    /** `call` of the advertise: true with a [callPeer] or a [callAuth] for a callable DID, false when calls are off, null to leave it out. */
    val call: Boolean? = null,
    /** The peer's pairwise DID of a callable DID. It stays on the device: the advertise carries only the verifier derived with it. */
    val callPeer: String? = null,
    /** The base64url verifier a group DID is callable with, from its ring key (`docs/protocols/group-calls.md`, "Ring wake"). */
    val callAuth: String? = null,
) {
    companion object {
        /**
         * The one closing advertise of a DID that stopped receiving (a deleted or CLOSED
         * conversation, an expired invite, a PENDING DIRECT row the accept removed, a blocked or closed
         * one): `wake: []`, no class (`docs/protocols/push.md`, "Advertise attributes and hints") and `call: false`, so the DID is no
         * longer callable.
         */
        val CLOSING = AdvertiseAttrs(didClass = null, wake = emptySet(), call = false)

        /** A link DID: it receives like a chat DID, never wakes the phone and is not callable (protocol 7.7). */
        val LINK = AdvertiseAttrs(didClass = DidClass.CHAT, wake = emptySet(), call = false)

        /** A DID of [didClass] that accepts a message wake, or none while [muted]. */
        fun of(didClass: DidClass, muted: Boolean = false) = AdvertiseAttrs(
            didClass = didClass,
            wake = if (muted) emptySet() else setOf(WakeType.MESSAGE),
        )
    }
}
