package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.call.CallDevices
import com.nyx.nyxchat.data.gcall.GroupRingToken
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRingKeyDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.websocket.model.AdvertiseAttrs
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.DidClass
import com.nyx.nyxchat.domain.websocket.model.ReceiveDidSource
import com.nyx.nyxchat.domain.websocket.model.WakeType
import com.nyx.nyxchat.domain.whistle.MailboxDids
import javax.inject.Inject

/**
 * Works out what one advertise of one of our DIDs says (`docs/protocols/push.md`, "Advertise attributes and hints") from
 * what Room holds at the moment it is asked. The advertise writer asks under the DID's lock, right
 * before it writes, so a mute, a conversation turning ACTIVE or a delete made since the request was
 * queued is what goes out.
 *
 * The attributes are those with background delivery on; the writer applies the switch, and the
 * features of the connection. Per DID:
 * - an ACTIVE DIRECT conversation and our group DID: `chat`, with a message wake unless muted or blocked;
 * - our group DID with a ring key, while its group may ring: callable with the key's verifier, as a direct chat's DID is with its peer's;
 * - a pending invite, and a PENDING DIRECT conversation younger than the invite TTL: `connection`
 *   with a message wake;
 * - a DID nothing receives on any more: the closing advertise, for a change only.
 *
 * Our DID on a DIRECT or WHISTLE row is the participant marked as us. In a group every member is a
 * participant, so our group DID is read from the member table instead. Nothing here logs a DID.
 */
class ReceiveDidAttributesReader internal constructor(
    private val conversationDao: ConversationDao,
    private val groupMemberDao: GroupMemberDao,
    /** The root a device DID of this install speaks for, or null for a DID that is not one: a linked device advertises its own DID where the chat names the root. */
    private val rootOfThisDevice: suspend (String) -> String? = { null },
    /** The own DID of the chat whose unconfirmed move names the DID as its new one: that new DID is advertised for the chat from its first advertise. */
    private val pendingOldOf: suspend (String) -> String? = { null },
    /** Our ring key under a DID of ours in a group, null while it has none. */
    private val ringKeyOf: suspend (groupId: String, did: String) -> ByteArray? = { _, _ -> null },
    /** [CallDevices.mayCall]: a DID of a linked device that no call is taken from is advertised as none to ring. */
    private val mayCall: suspend (ourRoot: String, did: String) -> Boolean = { _, _ -> true },
    private val now: () -> Long,
) {
    @Inject
    constructor(
        conversationDao: ConversationDao,
        groupMemberDao: GroupMemberDao,
        deviceDao: DeviceDao,
        mailboxDids: MailboxDids,
        ringKeys: GroupRingKeyDao,
        maxAnonymity: MaxAnonymityMode,
        calls: dagger.Lazy<CallDevices>,
    ) : this(
        conversationDao,
        groupMemberDao,
        deviceDao::thisDeviceRootOf,
        mailboxDids::pendingOldOf,
        ringKeyOf = { groupId, did -> if (maxAnonymity.isOn()) null else ringKeys.keyOf(groupId, did) },
        mayCall = { ourRoot, did -> calls.get().mayCall(ourRoot, did) },
        now = System::currentTimeMillis,
    )

    constructor(
        conversationDao: ConversationDao,
        groupMemberDao: GroupMemberDao,
    ) : this(conversationDao, groupMemberDao, now = System::currentTimeMillis)

    /**
     * The attributes of an advertise of [did] for [request], or null when there is nothing to send:
     * a DID the pass listed that its source no longer holds, since the change that removed it sent
     * its own advertise.
     */
    suspend fun attributesFor(did: String, request: AdvertiseRequest): AdvertiseAttrs? = when (request) {
        is AdvertiseRequest.Opening -> AdvertiseAttrs.of(request.didClass)
        is AdvertiseRequest.Listed -> listed(did, request.source)
        AdvertiseRequest.Changed -> stored(did) ?: AdvertiseAttrs.CLOSING
        AdvertiseRequest.Link -> AdvertiseAttrs.LINK
    }

    private suspend fun listed(did: String, source: ReceiveDidSource): AdvertiseAttrs? = when (source) {
        // An invite's DID becomes the inviter's conversation DID; once that conversation is ACTIVE
        // the DID is advertised as the conversation (`docs/protocols/push.md`, "Advertise attributes and hints", "connection is
        // not sticky"), including in the moment before the accept burns the invite.
        ReceiveDidSource.INVITE -> ownRow(did, ConversationType.DIRECT)
            ?.takeIf { it.status == ConversationStatus.ACTIVE }
            ?.let { direct(it) }
            ?: AdvertiseAttrs.of(DidClass.CONNECTION)

        ReceiveDidSource.CONVERSATION -> stored(did)
    }

    /** Our DID on a DIRECT conversation, or our group DID: its attributes, or null when it receives nothing any more. */
    private suspend fun stored(deviceOrRoot: String): AdvertiseAttrs? {
        val linkedRoot = rootOfThisDevice(deviceOrRoot)
        val did = linkedRoot ?: pendingOldOf(deviceOrRoot) ?: deviceOrRoot
        val isRefused = linkedRoot != null && !mayCall(linkedRoot, deviceOrRoot)
        ownRow(did, ConversationType.DIRECT)?.let { row -> return direct(row, isRefused) }
        val groupId = groupMemberDao.findAllRowsByGroupDid(did).firstOrNull { it.isSelf }?.groupId ?: return null
        val group = conversationDao.getConversationById(groupId) ?: return null
        val attrs = AdvertiseAttrs.of(DidClass.CHAT, muted = group.mutedUntil == Conversation.MUTED_ALWAYS)
        // Read under the advertised DID itself, which on a linked device is its own: the new DID of an unconfirmed move has no key. Without
        // one the DID says `call: false`, since a missing member would leave the verifier of a key taken back in force
        val ringKey = ringKeyOf(groupId, deviceOrRoot).takeUnless { isRefused } ?: return attrs.copy(call = false)
        // A group call's ring is all that reaches this DID by its verifier: while none may ring here nobody is to pay for one
        if (attrs.wake.isEmpty() || !GroupCallRules.rings(group.mutedUntil, group.isHidden, groupMemberDao.getMemberCount(groupId), now())) return attrs.copy(call = false)
        return attrs.copy(call = true, callAuth = GroupRingToken.verifierOf(ringKey, deviceOrRoot), wake = attrs.wake + WakeType.RING)
    }

    /** ACTIVE: `chat`; PENDING while the inviter can still accept: `connection`; anything else receives nothing. */
    private fun direct(row: Conversation, isRefused: Boolean = false): AdvertiseAttrs? = when (row.status) {
        ConversationStatus.ACTIVE -> AdvertiseAttrs.of(DidClass.CHAT, muted = row.mutedUntil == Conversation.MUTED_ALWAYS || row.blocked).let { chat ->
            if (isRefused) chat.copy(call = false) else callable(row, chat)
        }
        ConversationStatus.PENDING -> if (now() - row.createdAt <= AppConstants.Invite.PENDING_REQUEST_TTL_MS) {
            AdvertiseAttrs.of(DidClass.CONNECTION)
        } else {
            null
        }
        ConversationStatus.CLOSED -> null
    }

    /**
     * The row of [type] on which [did] is our own participant, the ACTIVE one first. The query
     * matches the DID anywhere in the serialized participants, display names included, so each
     * candidate is confirmed on the participant marked as us.
     */
    /** An ACTIVE `DIRECT` DID is callable unless the contact is blocked (`docs/protocols/calls.md`, "Mediator control plane"); then the DID says `call: false`. A DID of a chat that is muted at all (always or timed) or hidden keeps `call` and `call_auth` but asks for no ring wake, so no ring push ever arrives for it. */
    private fun callable(row: Conversation, attrs: AdvertiseAttrs): AdvertiseAttrs {
        val peer = row.participants.firstOrNull { !it.isCurrentUser }?.userId
        return if (!row.blocked && peer != null) {
            attrs.copy(call = true, callPeer = peer, wake = if (attrs.wake.isEmpty() || !GroupCallRules.rings(row.mutedUntil, row.isHidden, members = 0, now())) attrs.wake else attrs.wake + WakeType.RING)
        } else {
            attrs.copy(call = false)
        }
    }

    private suspend fun ownRow(did: String, type: ConversationType): Conversation? = conversationDao
        .findAnyConversationCandidates(did)
        .asSequence()
        .map { ConversationMapper.toDomainModel(it) }
        .filter { row -> row.type == type && row.participants.any { it.isCurrentUser && it.userId == did } }
        .sortedBy { if (it.status == ConversationStatus.ACTIVE) 0 else 1 }
        .firstOrNull()
}
