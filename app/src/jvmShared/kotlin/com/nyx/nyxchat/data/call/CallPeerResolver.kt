package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.utils.logging.Logger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which conversation a call belongs to, and who is on its other end (`docs/protocols/calls.md`, "The call protocol `navia-call/1.0`"). Only an
 * `ACTIVE` `DIRECT` conversation qualifies: a whistle thread, a group and a pending invite never do. Nor, on a linked device,
 * does a chat whose new mailbox writes nothing yet ([NewMailboxWait.holdsSealing]): it does not ring and starts no call here,
 * as any word of a call would be written from it. The account's other devices ring. The same goes for a chat a linked device may
 * not call from ([CallDevices.mayCall]).
 */
@Singleton
class CallPeerResolver @Inject constructor(
    private val conversations: dagger.Lazy<ConversationDao>,
    private val mailboxes: dagger.Lazy<MailboxDids>,
    private val devices: dagger.Lazy<CallDevices> = dagger.Lazy { CallDevices.None },
    private val waits: dagger.Lazy<NewMailboxWait>? = null,
) {
    /**
     * A call peer for a call-lane signal from [fromDid] to [toDid], or null when the calls protocol checks fail, a block included.
     * Either DID may be a device DID: the peer is its root and the chat is the one our own root is in. A DID that is no live device of
     * a root we know has no chat, so its signal ends here.
     */
    suspend fun inbound(fromDid: String, toDid: String): CallPeer? {
        val (entity, ourRoot, peerRoot) = chatOf(fromDid, toDid) ?: return null
        if (entity.blocked || held(toDid) || !devices.get().mayCall(ourRoot, toDid)) return null
        return CallPeer(entity.id, ourDid = ourRoot, peerDid = peerRoot, hidden = entity.isHidden, mailbox = mailboxes.get().isMailboxOrUnknown(toDid), muted = ConversationMapper.toDomainModel(entity).isMutedAt(System.currentTimeMillis()), deviceDid = toDid.takeIf { it != ourRoot })
    }

    /** Whether nothing of a call is written from [toDid], a DID of this device, yet or at this level. The main device takes a call to it. */
    suspend fun refuses(toDid: String): Boolean = held(toDid) || !devices.get().mayCall(devices.get().rootOf(toDid), toDid)

    /** The chat the pair belongs to is one the person blocked. */
    suspend fun blocked(fromDid: String, toDid: String): Boolean = chatOf(fromDid, toDid)?.first?.blocked == true

    /** The `ACTIVE` `DIRECT` chat of the pair, with our root and the peer's. */
    private suspend fun chatOf(fromDid: String, toDid: String): Triple<ConversationEntity, String, String>? {
        val peerRoot = devices.get().rootOf(fromDid)
        val ourRoot = devices.get().rootOf(toDid)
        // A ring to the new DID of our own move that the contact has not answered yet: the chat still names the DID it leaves
        val chatDid = mailboxes.get().pendingOldOf(ourRoot) ?: ourRoot
        val entity = conversations.get().findDirectConversationCandidates(peerRoot)
            .firstOrNull { it.status == ACTIVE && ConversationMapper.hasParticipant(it, peerRoot) && ConversationMapper.hasParticipant(it, chatDid) }
            ?: return null
        return Triple(entity, ourRoot, peerRoot)
    }

    /** The peer among [calls], the calls in play, that [fromDid] and [toDid] belong to: a move of the chat since the call began changes its DIDs, not the call. */
    suspend fun live(fromDid: String, toDid: String, calls: List<CallPeer>): CallPeer? {
        val peerRoot = devices.get().rootOf(fromDid)
        val ourRoot = devices.get().rootOf(toDid)
        return calls.firstOrNull { it.peerDid == peerRoot && (it.ourDid == ourRoot || it.wireDid == toDid) }
    }

    /** The peer of [conversationId], or null when the chat cannot call: not `DIRECT`, not `ACTIVE`, or blocked. */
    suspend fun outbound(conversationId: String): CallPeer? {
        val entity = conversations.get().getConversationById(conversationId) ?: return refused("no such chat")
        if (entity.type != DIRECT || entity.status != ACTIVE || entity.blocked) return refused("chat not callable")
        val ours = ConversationMapper.currentUserIds(entity.participants).singleOrNull() ?: return refused("participants without exactly one own DID")
        val peer = ConversationMapper.participantIds(entity.participants).singleOrNull { it != ours } ?: return refused("participants without exactly one peer DID")
        // Nothing is asked of the mediator and nothing paid for a chat this device speaks as nothing in
        val wire = devices.get().ownDevice(ours) ?: return refused("no DID of this device in the chat")
        if (held(wire)) return refused("chat not set up yet")
        if (!devices.get().mayCall(ours, wire)) return refused("no mailbox of this device in the chat")
        return CallPeer(entity.id, ourDid = ours, peerDid = peer, hidden = entity.isHidden, mailbox = mailboxes.get().isMailboxOrUnknown(wire), deviceDid = wire.takeIf { it != ours })
    }

    private suspend fun held(ourWireDid: String): Boolean = waits?.get()?.holdsSealing(ourWireDid) == true

    private fun refused(reason: String): CallPeer? {
        Logger.w(TAG, "Outgoing call has no peer: $reason")
        return null
    }

    /** The conversation's own row, for the name and the avatar shown once the session is usable. */
    suspend fun conversation(conversationId: String) = conversations.get().getConversationById(conversationId)

    /** What the user put on the peer of [conversationId]: their name and picture for them. */
    suspend fun local(conversationId: String) = conversations.get().localOf(conversationId)

    private companion object {
        const val TAG = "CallPeerResolver"
        const val ACTIVE = "ACTIVE"
        const val DIRECT = "DIRECT"
    }
}
