package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupLeaveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRemoveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupRosterOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.domain.backup.BackupOutdated
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.InboundChannel
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.rebind.ChatMoves
import com.nyx.nyxchat.domain.rebind.DidRebind
import com.nyx.nyxchat.domain.rebind.GroupMoveLeave
import com.nyx.nyxchat.domain.repository.DeviceListsRepository
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.utils.Base64Url
import com.nyx.nyxchat.utils.PeerDid
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.optStringOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The receiving half of `navia/1.0/did-rebind` (`docs/protocols/mailboxes.md`): a contact's chat moves
 * from its DID `O` to its new DID `N`, with the bundle of `N` for a session of its own.
 *
 * Applied only when every check holds, and dropped before anything is written otherwise: the frame came
 * inside the ratchet, `from` is the peer of one of our active direct chats, `to` is our DID in it, `N` is a
 * well-formed `did:peer:2` that is not ours, `O`, a server's or any other chat's or group member's DID, and
 * the bundle decodes. A bundle holds an ML-KEM key or it does not decode, so a rebind without one is
 * refused: no session to `N` ever starts classically.
 *
 * Then, in one transaction, the ratchet pair `(our DID, O)` becomes `(our DID, N)` on a fresh PQXDH session
 * from the bundle, the peer's messages, tombstones, reactions and quotes are filed under `N`, and the
 * participant points at `N`. Nothing is acknowledged: our first frame to `N` is the confirmation. A
 * frame from `O` after that is from an unknown peer and is dropped, so a replay changes nothing. The participant keeps
 * `O` and the time of the move for the one exception: the `init` of a device restored from a backup older than the move
 * ([com.nyx.nyxchat.data.ratchet.RatchetService.acceptInit]).
 *
 * While our own move of the chat waits for its answer, `to` may also be our new DID: the contact took our move first. When
 * both ends moved at once, each rebind left on the session the other one drops, and neither answer would ever come. The
 * end whose old DID sorts first keeps its move and drops the contact's; the other gives its own up and applies it.
 *
 * The body may carry `devices`, the list of the contact's linked devices signed under `N` (protocol 7.6). It is applied
 * in the same transaction, since a move that is done is not run again: the devices of `O` follow `N`, and the ones the
 * list does not name, or all of them when the rebind carries none or a list that is refused, are retired. The list of
 * `O` is gone either way.
 */
@Singleton
class DidRebindReceiver @Inject constructor(
    private val conversationDao: ConversationDao,
    private val contactDao: ContactDao,
    private val messageDao: MessageDao,
    private val groupMemberDao: GroupMemberDao,
    private val groupInviteDao: GroupInviteDao,
    private val groupRosterOutboxDao: GroupRosterOutboxDao,
    private val groupLeaveOutboxDao: GroupLeaveOutboxDao,
    private val groupRemoveOutboxDao: GroupRemoveOutboxDao,
    private val groupMoves: dagger.Lazy<GroupMoveLeave>,
    private val pay: PayFunding,
    private val rosterLock: RosterLock,
    private val naviaRepository: NaviaRepository,
    private val mediatorDidRepository: MediatorDidRepository,
    private val deviceLists: DeviceListsRepository,
    private val chatMoves: dagger.Lazy<ChatMoves>,
    private val advertiser: dagger.Lazy<MediatorAuthAdvertiser>,
    private val groups: dagger.Lazy<GroupRepository>,
    private val backup: BackupOutdated = BackupOutdated.None,
) : DidRebind {

    override suspend fun applyReceived(messageJson: String) {
        try {
            val message = JSONObject(messageJson)
            if (!InboundChannel.isRatchet(message)) return drop("not inside the ratchet")
            // The chat of a root moves under the root's own DID: a rebind that came through a device DID is not the root's
            if (message.has("via")) return drop("through a device")
            val oldDid = message.optStringOrNull("from") ?: return drop("no sender")
            val ourDid = message.optJSONArray("to")?.optStringOrNull(0) ?: return drop("no recipient")
            val body = message.optJSONObject("body") ?: return drop("no body")
            val newDid = body.optStringOrNull("did") ?: return drop("no new did")
            val bundle = PeerBundle.decode(body.optJSONObject("rk")) ?: return drop("no post-quantum bundle")

            // The peer query holds direct and whistle rows only, so a group is looked up first, by any type
            val group = conversationDao.findAnyConversationCandidates(oldDid).filter { it.type == ConversationType.GROUP.name }
            val conversation = (
                ConversationMapper.firstWithParticipant(group, oldDid)
                    ?: ConversationMapper.firstWithParticipant(conversationDao.findPeerConversationCandidates(oldDid), oldDid)
                )
                ?.let { ConversationMapper.toDomainModel(it) }
                ?.takeIf { it.status == ConversationStatus.ACTIVE }
                ?: return drop("unknown chat")
            val devices = body.optStringOrNull("devices")?.let { Base64Url.decode(it) }
            if (conversation.type == ConversationType.GROUP) return applyGroupMove(conversation, ourDid, oldDid, newDid, bundle, devices)
            if (conversation.type != ConversationType.DIRECT) return drop("unknown chat")
            // Only a row an older version journaled carries no time
            val movedAt = InboundChannel.createdTimeOf(message)?.times(MILLIS) ?: System.currentTimeMillis()
            applyChatMove(conversation, ourDid, oldDid, newDid, bundle, devices, movedAt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            drop("unreadable JSON")
        } catch (e: Exception) {
            // Rethrown: the inbound journal keeps the frame PENDING and every step above is safe to run again
            Logger.e(TAG, "Exception while handling a did-rebind: ${e.javaClass.simpleName}")
            throw e
        }
    }

    /**
     * The peer of a direct chat moves to [newDid]. It runs while no move of ours starts, so a crossing it sees is one whose rebind
     * went out, and the decision and the apply cannot be overtaken by a move that starts meanwhile.
     */
    private suspend fun applyChatMove(conversation: Conversation, ourDid: String, oldDid: String, newDid: String, bundle: PeerBundle, devices: ByteArray?, movedAt: Long) = chatMoves.get().holdingMoves {
        val own = conversation.participants.firstOrNull { it.isCurrentUser }
        val peer = conversation.participants.firstOrNull { !it.isCurrentUser }
        val ours = chatMoves.get().unanswered(conversation.id)
        // The contact applied our move and moved on before their answer reached us: the rebind comes to our new DID
        val toOurNewDid = ours != null && ours.newDid == ourDid && ours.oldDid == own?.userId
        if ((own?.userId != ourDid && !toOurNewDid) || peer?.userId != oldDid) return@holdingMoves drop("unknown chat")

        if (!PeerDid.isWellFormed(newDid)) return@holdingMoves drop("bad did")
        if (newDid == ourDid || newDid == oldDid || newDid == ours?.newDid || isServerDid(newDid) || isInUse(newDid, conversation.id)) return@holdingMoves drop("did already in use")
        // Both ends moved at once, and each rebind went out on the session the other one is dropping. The end whose old DID sorts
        // first keeps its move; the other takes this one, gives its own up, and moves again later.
        val crossed = ours != null && !toOurNewDid
        if (crossed && ourDid < oldDid) return@holdingMoves drop("crossed our own move")

        val moved = naviaRepository.rebindRatchetPeer(ourDid, oldDid, newDid, bundle) {
            messageDao.rebindSender(conversation.id, oldDid, newDid)
            val rebound = conversation.participants.map { if (it.isCurrentUser) it else it.copy(userId = newDid, formerDid = oldDid, formerUntil = movedAt) }
            conversationDao.updateParticipants(conversation.id, ConversationMapper.serializeParticipants(rebound))
            contactDao.setDid(conversation.id, newDid)
            groupInviteDao.repointInviteePairwise(oldDid, newDid)
            groupInviteDao.repointInviterPairwise(oldDid, newDid)
            deviceLists.applyRebound(ourDid, oldDid, newDid, devices)
        }
        if (moved is Result.Error && moved.exception is AppError.ValidationError) return@holdingMoves drop("bundle refused")
        if (moved !is Result.Success) throw IllegalStateException("The ratchet session could not be moved")
        backup.mark()
        if (crossed) chatMoves.get().giveUp(conversation.id)
        // The ring verifier of the pair is derived from both DIDs, so our side advertises again or the contact's first ring is refused
        advertiser.get().advertiseLater(ourDid)
        Logger.i(TAG, "A contact moved a chat to a new DID")
    }

    /**
     * A member of a group moves to [newDid], the group DID of a mailbox. The checks are the chat's: inside the ratchet, `from` is a
     * current member of an active group of ours other than us, `to` is our DID there, and [newDid] is well formed and nobody's.
     * The member's row moves to [newDid] and the old DID stays in the group as a tombstone ([GroupMemberLeftReason.MOVED]): the
     * retired set that rosters, which are add-only, are checked against, so a member who has not heard of the move cannot bring
     * the old DID back as a ghost. What the member sent, and what is queued for them, moves with the row.
     */
    private suspend fun applyGroupMove(group: Conversation, ourDid: String, oldDid: String, newDid: String, bundle: PeerBundle, devices: ByteArray?) {
        // Outside the lock, which it takes itself: a leave that named the new DID before we knew it hands the group on now
        if (moveMember(group, ourDid, oldDid, newDid, bundle, devices)) groups.get().settleAdmin(group.id)
    }

    /** @return whether the member's row moved */
    private suspend fun moveMember(group: Conversation, ourDid: String, oldDid: String, newDid: String, bundle: PeerBundle, devices: ByteArray?): Boolean = rosterLock.mutex.withLock {
        val groupId = group.id
        val member = groupMemberDao.getMember(groupId, oldDid)
        // `to` is either DID of our own move while it is pending or just made: the member may have applied it before our flip, or write to O after
        if (member == null || member.isSelf || member.leftAt != null || !addressesUs(groupId, ourDid)) return@withLock refuse("unknown group member")
        if (!PeerDid.isWellFormed(newDid)) return@withLock refuse("bad did")
        // A roster from a member who applied the move may have named the new DID first: the same member, and the old row becomes the tombstone
        val sameMember = groupMemberDao.getMember(groupId, newDid)?.let { it.leftAt == null && !it.isSelf } == true
        if (newDid == ourDid || newDid == oldDid || isServerDid(newDid) || isInUse(newDid, groupId, sameMember)) return@withLock refuse("did already in use")

        val moved = naviaRepository.rebindRatchetPeer(ourDid, oldDid, newDid, bundle) {
            groupMemberDao.moveDid(groupId, oldDid, newDid, System.currentTimeMillis())
            pay.forget(listOf(oldDid))
            messageDao.rebindSender(groupId, oldDid, newDid)
            messageDao.retagRecipient(groupId, oldDid, newDid)
            groupRosterOutboxDao.retarget(groupId, oldDid, newDid)
            groupLeaveOutboxDao.retarget(groupId, oldDid, newDid)
            groupRemoveOutboxDao.retarget(groupId, oldDid, newDid)
            rebuildGroupParticipants(conversationDao, groupMemberDao, groupId, oldDid, newDid)
            deviceLists.applyRebound(ourDid, oldDid, newDid, devices)
        }
        if (moved is Result.Error && moved.exception is AppError.ValidationError) return@withLock refuse("bundle refused")
        if (moved !is Result.Success) throw IllegalStateException("The ratchet session could not be moved")
        backup.mark()
        Logger.i(TAG, "A group member moved to a new DID")
        true
    }

    private suspend fun isServerDid(did: String): Boolean = did == BuildConfig.FIXED_MEDIATOR_DID || did == mediatorDidRepository.getOwnMediatorDid()

    /** Whether a frame to [did] is for us in [groupId]: our group DID there, or either end of a move of ours that is under way or was just made. */
    private suspend fun addressesUs(groupId: String, did: String): Boolean {
        val own = groupMemberDao.getOurGroupDid(groupId)
        return did == own || groupMoves.get().ownMoveEnds(groupId).contains(did)
    }

    private suspend fun isInUse(did: String, exceptConversationId: String, sameMember: Boolean = false): Boolean {
        val taken = conversationDao.findAnyConversationCandidates(did)
            .filter { it.id != exceptConversationId }
            .any { ConversationMapper.claimsDid(it, did) }
        if (taken) return true
        val row = groupMemberDao.findMemberByGroupDid(did) ?: return false
        return !(sameMember && row.groupId == exceptConversationId && row.leftAt == null)
    }

    private fun drop(why: String) {
        Logger.w(TAG, "did-rebind dropped: $why")
    }

    private fun refuse(why: String): Boolean {
        drop(why)
        return false
    }

    private companion object {
        const val TAG = "DidRebind"
        const val MILLIS = 1_000L
    }
}
