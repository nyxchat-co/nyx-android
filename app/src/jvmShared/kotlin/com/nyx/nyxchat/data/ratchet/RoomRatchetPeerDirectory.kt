package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.data.backup.RestoredHistory
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.MessageControlOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.SpareOutEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.repository.GroupCatchUp
import com.nyx.nyxchat.data.repository.rebindSender
import com.nyx.nyxchat.domain.devices.DeviceFrames
import com.nyx.nyxchat.domain.devices.SpareFrame
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.storage.StorageClock
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import javax.inject.Inject
import javax.inject.Singleton

/** [RatchetPeerDirectory] over the conversation and group tables. */
@Singleton
class RoomRatchetPeerDirectory @Inject constructor(
    private val conversationDao: ConversationDao,
    private val contactDao: ContactDao,
    private val groupMemberDao: GroupMemberDao,
    private val groupInviteDao: GroupInviteDao,
    private val messageDao: MessageDao,
    private val history: RestoredHistory,
    private val devices: DeviceDirectory,
    private val deviceDao: DeviceDao,
    private val outbox: MessageControlOutboxDao,
    private val clock: StorageClock,
    private val groupCatchUp: GroupCatchUp,
) : RatchetPeerDirectory {

    override suspend fun isKnownPeer(ourDid: String, peerDid: String): Boolean = isKnownRootPair(devices.rootOf(ourDid), devices.rootOf(peerDid)) || isLinkPair(ourDid, peerDid) || isOwnDevicePair(ourDid, peerDid)

    /** At Maximum our devices talk on a chat's mailboxes, and an own device and our own root both map to our root: the pair is (R, R). */
    private suspend fun isOwnDevicePair(ourDid: String, peerDid: String): Boolean {
        val root = devices.rootOf(ourDid)
        return root == devices.rootOf(peerDid) && isOwnRoot(root)
    }

    override suspend fun isRetired(did: String): Boolean = devices.isRetired(did)

    /** A linked device names its roots in its own device rows; the main device has none, and holds the signed list of each root it owns. */
    override suspend fun isOwnRoot(did: String): Boolean = deviceDao.thisDevices().any { it.rootDid == did } || deviceDao.getList(did)?.own == true

    /** A link pair of this account: the DID of ours it was made on and the other device's; a device that showed a code takes the first frame from whichever DID the main device made. */
    private suspend fun isLinkPair(ourDid: String, peerDid: String): Boolean = deviceDao.ownDevices().any { it.linkOurDid == ourDid && (it.linkPeerDid == peerDid || it.linkPeerDid.isEmpty()) }

    private suspend fun isKnownRootPair(ourDid: String, peerDid: String): Boolean {
        val inConversation = conversationDao.findAnyConversationCandidates(peerDid).any { entity ->
            val conversation = ConversationMapper.toDomainModel(entity)
            conversation.type != ConversationType.GROUP &&
                conversation.participants.let { participants ->
                    participants.any { it.isCurrentUser && it.userId == ourDid } && participants.any { !it.isCurrentUser && it.userId == peerDid }
                }
        }
        if (inConversation) return true
        val member = groupMemberDao.findAllRowsByGroupDid(peerDid).firstOrNull { it.leftAt == null && !it.isSelf } ?: return false
        return groupMemberDao.getOurGroupDid(member.groupId) == ourDid
    }

    override suspend fun movedFrom(ourDid: String, formerDid: String): RatchetPeerDirectory.MovedPeer? {
        // Messages route by the sender's DID: one that a group member or a second chat holds is not this chat's to take back
        if (groupMemberDao.findAllRowsByGroupDid(formerDid).isNotEmpty()) return null
        val ourRoot = devices.rootOf(ourDid)
        val candidates = conversationDao.findAnyConversationCandidates(formerDid)
        for (entity in candidates) {
            if (entity.type != ConversationType.DIRECT.name || entity.status != ConversationStatus.ACTIVE.name) continue
            val participants = ConversationMapper.toDomainModel(entity).participants
            val peer = participants.firstOrNull { !it.isCurrentUser && it.formerDid == formerDid } ?: continue
            if (participants.none { it.isCurrentUser && it.userId == ourRoot }) continue
            if (candidates.any { it.id != entity.id && ConversationMapper.claimsDid(it, formerDid) }) return null
            return RatchetPeerDirectory.MovedPeer(entity.id, peer.userId, peer.formerUntil ?: continue)
        }
        return null
    }

    override suspend fun moveBack(moved: RatchetPeerDirectory.MovedPeer, formerDid: String) {
        val chat = conversationDao.getConversationById(moved.conversationId) ?: return
        val participants = ConversationMapper.toDomainModel(chat).participants.map {
            if (it.isCurrentUser) it else it.copy(userId = formerDid, formerDid = null, formerUntil = null)
        }
        messageDao.rebindSender(chat.id, moved.peerDid, formerDid)
        contactDao.setDid(chat.id, formerDid)
        groupInviteDao.repointInviteePairwise(moved.peerDid, formerDid)
        groupInviteDao.repointInviterPairwise(moved.peerDid, formerDid)
        conversationDao.updateParticipants(chat.id, ConversationMapper.serializeParticipants(participants))
        deviceDao.deleteList(moved.peerDid)
        deviceDao.moveDevices(moved.peerDid, formerDid)
    }

    override suspend fun movedAfterInit(formerDid: String, at: Long) {
        for (entity in conversationDao.findAnyConversationCandidates(formerDid)) {
            val participants = ConversationMapper.toDomainModel(entity).participants
            val later = participants.map { if (it.formerDid == formerDid && (it.formerUntil ?: 0L) < at) it.copy(formerUntil = at) else it }
            if (later != participants) conversationDao.updateParticipants(entity.id, ConversationMapper.serializeParticipants(later))
        }
    }

    override suspend fun isOurGroupDid(did: String): Boolean = devices.rootOf(did) in groupMemberDao.getAllOurGroupDids()

    override suspend fun allPeers(): List<RatchetPeerDirectory.RatchetPeer> {
        val peers = LinkedHashMap<Pair<String, String>, Long>()
        for (entity in conversationDao.getConversationsByType(ConversationType.DIRECT.name)) {
            val conversation = ConversationMapper.toDomainModel(entity)
            if (conversation.status != ConversationStatus.ACTIVE) continue
            val own = conversation.participants.firstOrNull { it.isCurrentUser }?.userId ?: continue
            val other = conversation.participants.firstOrNull { !it.isCurrentUser }?.userId ?: continue
            peers.putIfAbsent(own to other, pairSince(entity))
        }
        for (groupId in groupMemberDao.getOurGroups()) {
            val own = groupMemberDao.getOurGroupDid(groupId) ?: continue
            for (member in groupMemberDao.getOtherMembers(groupId)) peers.putIfAbsent(own to member.groupDid, member.addedAt)
        }
        return peers.map { (pair, since) -> RatchetPeerDirectory.RatchetPeer(pair.first, pair.second, since) }
    }

    /**
     * When a direct chat's pair began: its oldest message, since the chat stores no creation time.
     * A chat with a lifetime has deleted its oldest messages, so it counts as old; one with no
     * message has only its last activity to go by.
     */
    private suspend fun pairSince(entity: ConversationEntity): Long {
        if (entity.disappearSecs > 0) return 0L
        return messageDao.oldestTimestamp(entity.id) ?: entity.timestamp
    }

    override suspend fun haveUntil(): Long? = history.get()

    override suspend fun spareConsumed(ourDid: String, peerDid: String, otk: ByteArray?, mint: suspend () -> PeerBundle) {
        val peerRoot = devices.rootOf(peerDid)
        val spent = deviceDao.getSpareOut(ourDid, peerRoot) ?: return
        if (otk == null || !spent.otk.contentEquals(otk)) return
        deviceDao.putSpareOut(queueSpare(ourDid, peerRoot, spent.conversationId, mint()))
        DiagLog.event(DiagCode.PREKEY_REFILL, DiagKey.OUTCOME to 0)
    }

    override suspend fun parkSpare(ourDid: String, peerDid: String, mint: suspend () -> PeerBundle) {
        if (devices.rootOf(peerDid) != peerDid || deviceDao.getSpareOut(ourDid, peerDid) != null) return
        val conversationId = conversationOf(ourDid, peerDid) ?: return
        deviceDao.putSpareOut(queueSpare(ourDid, peerDid, conversationId, mint()))
    }

    override suspend fun dropSpare(ourDid: String, peerRoot: String) {
        deviceDao.deleteSpareOut(ourDid, peerRoot)
        outbox.removeAll(ControlOutboxKind.SPARE.name, peerRoot)
    }

    /** Our main device answers for all of ours: it makes the removals, and a linked device may have missed one. */
    override suspend fun peerIsBack(ourDid: String, peerDid: String, previousAt: Long) {
        if (devices.isMain()) groupCatchUp.heard(ourDid, devices.rootOf(peerDid), previousAt)
    }

    override suspend fun recordsAsAdmin(ourDid: String, peerDid: String): Boolean = groupMemberDao.recordsAsAdmin(ourDid, peerDid)

    // Both DIDs as they came: only a frame from a member's own group DID marks them, not one of a linked device of theirs
    override suspend fun namesUsAdmin(ourDid: String, peerDid: String) {
        // Our main device answers for the account, as when somebody is back
        if (groupMemberDao.markKnowsUsAdmin(ourDid, peerDid) == 1 && devices.isMain()) groupCatchUp.marked(ourDid, peerDid)
    }

    override suspend fun isMainLinkPeer(ourDid: String, peerDid: String): Boolean = deviceDao.ownDevices().any { it.main && it.linkOurDid == ourDid && it.linkPeerDid == peerDid }

    override suspend fun ownList(ourDid: String): ByteArray? = devices.announcedList(ourDid)

    /** The ACTIVE direct chat or group in which [ourDid] and the root [peerDid] talk, or null when there is none. */
    suspend fun conversationOf(ourDid: String, peerDid: String): String? {
        val ourRoot = devices.rootOf(ourDid)
        val direct = conversationDao.findAnyConversationCandidates(peerDid).firstOrNull { entity ->
            if (entity.type != ConversationType.DIRECT.name || entity.status != ConversationStatus.ACTIVE.name) return@firstOrNull false
            val participants = ConversationMapper.toDomainModel(entity).participants
            participants.any { it.isCurrentUser && it.userId == ourRoot } && participants.any { !it.isCurrentUser && it.userId == peerDid }
        }
        if (direct != null) return direct.id
        val member = groupMemberDao.findAllRowsByGroupDid(peerDid).firstOrNull { it.leftAt == null && !it.isSelf && groupMemberDao.getOurGroupDid(it.groupId) == ourRoot }
        return member?.groupId
    }

    /** Owes the root [peerRoot] the spare [bundle], quiet, replacing the one still queued; the row of `spares_out` it becomes. */
    private suspend fun queueSpare(ourDid: String, peerRoot: String, conversationId: String, bundle: PeerBundle): SpareOutEntity {
        val now = clock.nowMillis()
        val body = DeviceFrames.spareBody(SpareFrame(bundle.otk, bundle.kem, bundle.caps)).toString()
        val queuedAt = outbox.queuedAt(ControlOutboxKind.SPARE.name, conversationId, "", "", peerRoot)
        outbox.enqueue(
            MessageControlOutboxEntity(
                kind = ControlOutboxKind.SPARE.name,
                conversationId = conversationId,
                targetSenderDid = "",
                targetWireId = "",
                recipientDid = peerRoot,
                queuedAt = if (queuedAt == null) now else maxOf(now, queuedAt + 1),
                payload = body,
            ),
        )
        return SpareOutEntity(ourDid, peerRoot, conversationId, bundle.otk, now)
    }
}
