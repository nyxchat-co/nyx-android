package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.domain.model.PeerBundle

/**
 * What the ratchet layer asks of the rest of the app about who a DID of ours talks to.
 *
 * It answers from the conversation and group tables, which a backup carries and the ratchet tables
 * do not, so a restored device knows its peers before it has a single session.
 */
interface RatchetPeerDirectory {

    /** A pair of DIDs of ours and a peer's, and the time (epoch ms) the pair began. */
    data class RatchetPeer(val ourDid: String, val peerDid: String, val since: Long)

    /**
     * Whether [peerDid] is a peer of our [ourDid]: the other participant of a direct or whistle
     * conversation held under [ourDid], or a member (not one who left) of a group whose group DID
     * of ours is [ourDid]. The test an `init` has to pass.
     */
    suspend fun isKnownPeer(ourDid: String, peerDid: String): Boolean

    /** The direct chat [conversationId] whose contact is at [peerDid] now and moved away from another DID at [until] (epoch ms). */
    data class MovedPeer(val conversationId: String, val peerDid: String, val until: Long)

    /**
     * The ACTIVE direct chat of [ourDid] whose contact was at [formerDid] before its last move, or null; also null while
     * another chat or a group member holds [formerDid].
     */
    suspend fun movedFrom(ourDid: String, formerDid: String): MovedPeer? = null

    /** The contact of [moved] is at [formerDid] again: its messages, its devices and the participant follow, and the former DID is forgotten. */
    suspend fun moveBack(moved: MovedPeer, formerDid: String) = Unit

    /** The contact that has just moved away from [formerDid] had sent an `init` from it at [at] (epoch ms): the move counts as no earlier than that. */
    suspend fun movedAfterInit(formerDid: String, at: Long) = Unit

    /** Whether [did] is a group DID of ours, the only kind whose peers a roster can still name later. */
    suspend fun isOurGroupDid(did: String): Boolean

    /**
     * Every (our DID, peer DID) of an ACTIVE direct chat and every (our group DID, member group DID)
     * of a group we are in, with the time the pair began: the member's `added_at`, or the direct
     * chat's oldest message (the chat stores no creation time), or 0 for a chat with a lifetime, whose oldest messages are gone. Whistles are not listed: their rows
     * are never backed up. What a restore sends an `init` to.
     */
    suspend fun allPeers(): List<RatchetPeer>

    /**
     * The time of the newest message the archive this device was restored from held (epoch ms), `0`
     * when it held none, and null on a device that never restored: the `have_until` of a restore.
     */
    suspend fun haveUntil(): Long?

    /**
     * A pre-key message from [peerDid] was just accepted for [ourDid], in the transaction that made
     * the session, and it used the one-time key [otk] (null when it cannot be read). When [ourDid] had parked a spare
     * bundle with the peer's root and [otk] is that spare's key, the spare is spent: a new one, minted by [mint],
     * is owed to the root. A pre-key message on any other key leaves the spare as it is.
     */
    suspend fun spareConsumed(ourDid: String, peerDid: String, otk: ByteArray?, mint: suspend () -> PeerBundle) = Unit

    /**
     * A session of [ourDid] with the root [peerDid] exists. When [ourDid] has no spare bundle parked with that
     * root yet, one is minted by [mint] and owed to the root as a quiet row, so that a device of ours linked later
     * can start its session to the root without a round trip.
     */
    suspend fun parkSpare(ourDid: String, peerDid: String, mint: suspend () -> PeerBundle) = Unit

    /** The spare bundle [ourDid] parked with the root [peerRoot] is void: forgotten, with the one still queued for the root. */
    suspend fun dropSpare(ourDid: String, peerRoot: String) = Unit

    /** The signed list of our own linked devices that an `init` from [ourDid] carries, or null for an account of one device. */
    suspend fun ownList(ourDid: String): ByteArray? = null

    /** Whether [peerDid] is the link DID of this account's main device, on the link pair [ourDid] holds with it; only a linked device has one. */
    suspend fun isMainLinkPeer(ourDid: String, peerDid: String): Boolean = false

    /**
     * A frame of [peerDid] to [ourDid] opened, the first since [previousAt], after a silence longer than the
     * mediator keeps a frame. Runs in the transaction that took the frame.
     */
    suspend fun peerIsBack(ourDid: String, peerDid: String, previousAt: Long) = Unit

    /** Whether our group DID [ourDid] records [peerDid] as its group's admin: what a frame to them then says (`adm`). */
    suspend fun recordsAsAdmin(ourDid: String, peerDid: String): Boolean = false

    /** [peerDid] said in a frame to [ourDid] that it records [ourDid] as its group's admin. Runs in the transaction that took the frame. */
    suspend fun namesUsAdmin(ourDid: String, peerDid: String) = Unit

    /** Whether [did] is a device DID that was removed: no record of it is written again. */
    suspend fun isRetired(did: String): Boolean = false

    /** Whether [did] is a root of this account: a device of ours is not a peer whose list generation starts. */
    suspend fun isOwnRoot(did: String): Boolean = false
}
