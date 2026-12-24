package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageControlOutboxDao
import com.nyx.nyxchat.data.local.database.dao.RatchetDao
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.control.ContactFingerprint
import com.nyx.nyxchat.domain.control.ContactMerge
import com.nyx.nyxchat.domain.control.ContactMergeCodec
import com.nyx.nyxchat.domain.control.ContactSecurity
import com.nyx.nyxchat.domain.control.KnownChat
import com.nyx.nyxchat.domain.control.KnownTags
import com.nyx.nyxchat.domain.control.LinkMatch
import com.nyx.nyxchat.domain.control.VerifiedVia
import com.nyx.nyxchat.domain.control.VerifyLink
import com.nyx.nyxchat.domain.control.VerifyLinkCodec
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.utils.Base64Url
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ContactVerificationRepository] over Room.
 *
 * ## Receiving a `contact-confirm`
 * A proof answers one of the codes this device still shows and never exported
 * ([ContactFingerprint.confirmProof]): the contact read it off this screen. The chat is verified in
 * one write.
 *
 * ## Sending one
 * [confirmInPerson] marks the chat and queues the frame in `message_control_outbox` in one
 * transaction; the control outbox sends it. The row is keyed by chat and recipient, so a repeated tap
 * moves the one row on and never queues a second frame.
 *
 * ## Merging
 * [mergeChats] queues the `contact-merge` in the kept chat first and folds the other chat after, so a
 * failure in between leaves the peer's fold to be asked again and never a chat that only this side
 * lost. The peer's side is [applyContactMerge].
 *
 * ## Bringing a chat back
 * After a restore a chat has no session until the contact answers, and one whose contact has moved since the
 * backup never gets one: every chat that is dead has a side without a session. [mend] gives such a chat the DIDs
 * of the new one and queues the `contact-merge` there, in one transaction.
 *
 * ## One write per activation
 * [activateScan] and [activateShownInvite] turn a PENDING row ACTIVE and verify it in a single
 * statement, so a process that dies in between leaves either both or neither, and a redelivered
 * accept has nothing left to redo.
 */
@Singleton
class ContactVerificationRepositoryImpl internal constructor(
    private val conversationDao: ConversationDao,
    private val contactDao: ContactDao,
    private val outboxDao: MessageControlOutboxDao,
    private val ratchetDao: RatchetDao,
    private val transaction: DatabaseTransactionRunner,
    private val mediatorAuthAdvertiser: MediatorAuthAdvertiser,
    private val naviaManager: NaviaManager,
    private val messageRepository: MessageRepository,
    private val inviteRepository: Lazy<InviteRepository>,
    private val clock: () -> Long,
) : ContactVerificationRepository {

    @Inject
    constructor(
        conversationDao: ConversationDao,
        contactDao: ContactDao,
        outboxDao: MessageControlOutboxDao,
        ratchetDao: RatchetDao,
        transaction: DatabaseTransactionRunner,
        mediatorAuthAdvertiser: MediatorAuthAdvertiser,
        naviaManager: NaviaManager,
        messageRepository: MessageRepository,
        inviteRepository: Lazy<InviteRepository>,
    ) : this(conversationDao, contactDao, outboxDao, ratchetDao, transaction, mediatorAuthAdvertiser, naviaManager, messageRepository, inviteRepository, System::currentTimeMillis)

    override suspend fun applyContactConfirm(conversationId: String, peerDid: String, ourDid: String, proof: ByteArray): Boolean {
        val chat = conversationDao.getConversationById(conversationId)?.takeIf(::isActiveDirect) ?: return false
        val pairFp = ContactFingerprint.pairFp(ourDid, peerDid)
        if (inviteRepository.get().shownCodes().none { ContactFingerprint.isConfirmProof(it.nonce, pairFp, it.did, proof) }) return false
        conversationDao.markVerified(chat.id, VerifiedVia.SCAN, clock())
        return true
    }

    override suspend fun applyContactMerge(conversationId: String, peerDid: String, ourDid: String, merge: ContactMerge): Boolean {
        if (merge.didNewPeer == ourDid && merge.didNewSelf == peerDid) return applyMend(conversationId, merge)
        val old = conversationDao.getConversationById(conversationId)?.takeIf(::isKeepable) ?: return false
        val pair = pairSecretOf(old) ?: return false
        if (!ContactFingerprint.isMergeProof(pair, merge.didNewSelf, merge.didNewPeer, merge.proof)) return false
        suspend fun named(chats: List<ConversationEntity>) = chats.firstOrNull { chat ->
            val sides = pairOf(chat)
            chat.id != conversationId && sides != null && sides.ours == merge.didNewPeer && sides.peer == merge.didNewSelf
        }
        named(conversationDao.getActiveDirectConversations())?.let { return messageRepository.foldDirectConversation(it.id, conversationId) }
        // Not ACTIVE yet: the frame can pass our own accept to the mediator. The proof holds, so the merge waits on the accept.
        if (!inviteRepository.get().parkMerge(ourDid = merge.didNewPeer, peerDid = merge.didNewSelf, oldChatId = conversationId, mends = false)) return false
        // The chat may have gone ACTIVE while the merge was kept, after the accept read its record
        named(conversationDao.getActiveDirectConversations())?.let { return messageRepository.foldDirectConversation(it.id, conversationId) }
        return true
    }

    /** The `contact-merge` came in the new chat [freshId] itself: the kept chat whose proof it carries goes on with its DIDs. */
    private suspend fun applyMend(freshId: String, merge: ContactMerge): Boolean {
        val kept = conversationDao.getKeptDirectConversations(includingBlocked = false).firstOrNull { chat ->
            chat.id != freshId && pairSecretOf(chat)?.let { ContactFingerprint.isMergeProof(it, merge.didNewSelf, merge.didNewPeer, merge.proof) } == true
        } ?: return false
        if (mend(kept.id, freshId, tell = false)) return true
        if (!inviteRepository.get().parkMerge(ourDid = merge.didNewPeer, peerDid = merge.didNewSelf, oldChatId = kept.id, mends = true)) return false
        // As in applyContactMerge: the chat may have gone ACTIVE meanwhile, and then the parked merge is done here
        mend(kept.id, freshId, tell = false)
        return true
    }

    /**
     * [keptId] goes on with the DIDs of [freshId]. With [tell] the contact is asked to do the same, by the proof of the secret both
     * ends of [keptId] hold. The contact restored their device unless this device is the one that has not heard from them since its own.
     */
    private suspend fun mend(keptId: String, freshId: String, tell: Boolean): Boolean {
        val kept = conversationDao.getConversationById(keptId)?.takeIf(::isKeepable) ?: return false
        val fresh = conversationDao.getConversationById(freshId)?.takeIf(::isActiveDirect) ?: return false
        val pair = pairSecretOf(kept) ?: return false
        val old = pairOf(kept) ?: return false
        val new = pairOf(fresh) ?: return false
        val mended = messageRepository.mendDirectConversation(freshId, keptId, contactRestored = !isSilent(old)) {
            outboxDao.dropAllButState(keptId)
            outboxDao.retarget(keptId, old.ours, old.peer, new.ours, new.peer)
            outboxDao.moveTo(freshId, keptId)
            if (tell) {
                val merge = ContactMerge(new.ours, new.peer, ContactFingerprint.mergeProof(pair, new.ours, new.peer))
                queue(ControlOutboxKind.MERGE, keptId, new.peer, ContactMergeCodec.body(merge).toString(), clock())
            }
        }
        // What either side wrote on the old DIDs went nowhere
        if (mended) naviaManager.oweRatchetResend(new.ours, new.peer)
        return mended
    }

    override suspend fun foldInto(folding: String, keeping: String, mends: Boolean): String? {
        if (mends) return keeping.takeIf { mend(keeping, folding, tell = false) }
        if (conversationDao.getConversationById(folding)?.takeIf(::isActiveDirect) == null) return null
        if (conversationDao.getConversationById(keeping)?.takeIf(::isKeepable) == null) return null
        return keeping.takeIf { messageRepository.foldDirectConversation(folding, keeping) }
    }

    override suspend fun confirmInPerson(conversationId: String, codeDid: String, nonce: String): Boolean = transaction {
        val chat = conversationDao.getConversationById(conversationId)?.takeIf(::isActiveDirect) ?: return@transaction false
        val sides = pairOf(chat) ?: return@transaction false
        val now = clock()
        conversationDao.markVerified(conversationId, VerifiedVia.SCAN, now)
        queue(ControlOutboxKind.CONFIRM, conversationId, sides.peer, Base64Url.encode(ContactFingerprint.confirmProof(nonce, ContactFingerprint.pairFp(sides.ours, sides.peer), codeDid)), now)
        true
    }

    override suspend fun foldIntoKnown(conversationId: String, known: KnownTags, codeDid: String, nonce: String): String? {
        for (chat in conversationDao.getKeptDirectConversations(includingBlocked = false)) {
            val pair = pairSecretOf(chat)
            val sides = pairOf(chat)
            if (chat.id == conversationId || pair == null || sides == null) continue
            val folded = when {
                !isSilent(sides) && known.contains(ContactFingerprint.knownTag(pair, codeDid, nonce)) -> mergeChats(keeping = chat.id, folding = conversationId)
                known.contains(ContactFingerprint.mendTag(pair, codeDid, nonce)) -> mend(chat.id, conversationId, tell = true)
                else -> false
            }
            if (folded) return chat.id
        }
        return null
    }

    internal suspend fun mergeChats(keeping: String, folding: String): Boolean {
        if (keeping == folding) return false
        val kept = conversationDao.getConversationById(keeping)?.takeIf(::isKeepable) ?: return false
        val folded = conversationDao.getConversationById(folding)?.takeIf(::isActiveDirect) ?: return false
        val pair = pairSecretOf(kept) ?: return false
        val old = pairOf(kept) ?: return false
        val fresh = pairOf(folded) ?: return false
        val merge = ContactMerge(fresh.ours, fresh.peer, ContactFingerprint.mergeProof(pair, fresh.ours, fresh.peer))
        // One row per folded chat: two chats folded into the same old one owe two frames
        queue(ControlOutboxKind.MERGE, keeping, old.peer, ContactMergeCodec.body(merge).toString(), clock(), wireId = folding)
        return messageRepository.foldDirectConversation(folding, keeping)
    }

    override suspend fun releaseScanDid(did: String) {
        // Past the point of no return: the scan is gone, so letting go of its DID is not cancellable
        withContext(NonCancellable) {
            mediatorAuthAdvertiser.advertiseLater(did)
            try {
                naviaManager.removeDidKeysIfOpen(did)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Could not let go of a scan's DID: ${e.javaClass.simpleName}")
            }
        }
    }

    override suspend fun recordScan(conversationId: String, intake: String, nonce: String): Boolean {
        val kept = nonce.takeIf { it.isNotBlank() }
        return conversationDao.setScan(conversationId, intake, kept) > 0
    }

    override suspend fun knownTags(codeDid: String, nonce: String): List<ByteArray> = tags { pair, silent ->
        if (silent) ContactFingerprint.mendTag(pair, codeDid, nonce) else ContactFingerprint.knownTag(pair, codeDid, nonce)
    } + tags { pair, silent -> if (silent) null else ContactFingerprint.mendTag(pair, codeDid, nonce) }

    override suspend fun mendTags(codeDid: String, nonce: String): List<ByteArray> = tags { pair, _ -> ContactFingerprint.mendTag(pair, codeDid, nonce) }

    private suspend fun tags(of: (pair: ByteArray, silent: Boolean) -> ByteArray?): List<ByteArray> = conversationDao.getKeptDirectConversations(includingBlocked = false).mapNotNull { chat ->
        val sides = pairOf(chat) ?: return@mapNotNull null
        pairSecretOf(chat)?.let { of(it, isSilent(sides)) }
    }

    override suspend fun recognise(known: KnownTags, codeDid: String, nonce: String): KnownChat? {
        for (chat in conversationDao.getKeptDirectConversations(includingBlocked = true)) {
            val pair = pairSecretOf(chat) ?: continue
            val sides = pairOf(chat) ?: continue
            val recognised = if (chat.blocked) {
                known.contains(ContactFingerprint.knownTag(pair, codeDid, nonce)) || known.contains(ContactFingerprint.mendTag(pair, codeDid, nonce))
            } else {
                !isSilent(sides) && known.contains(ContactFingerprint.knownTag(pair, codeDid, nonce))
            }
            if (recognised) return KnownChat(chat.id, sides.peerName)
        }
        return null
    }

    /** Whether this device was restored and has not heard from the contact since: it made a session with everybody it heard from. */
    private suspend fun isSilent(sides: Sides): Boolean = ratchetDao.sessionCount(sides.ours, sides.peer) == 0

    override suspend fun activateScan(conversationId: String, shown: Boolean, pair: ByteArray?): Boolean {
        val activated = conversationDao.activateScan(conversationId, shown, VerifiedVia.INVITE, clock(), pair?.let(Base64Url::encode)) > 0
        if (activated) readvertiseOurDidIn(conversationId)
        return activated
    }

    override suspend fun activateShownInvite(conversationId: String): Boolean {
        val activated = conversationDao.activateVerified(conversationId, VerifiedVia.INVITE, clock()) > 0
        if (activated) readvertiseOurDidIn(conversationId)
        return activated
    }

    override suspend fun markVerified(conversationId: String, via: String): Boolean = transaction {
        val chat = conversationDao.getConversationById(conversationId)
        if (chat == null || chat.type != ConversationType.DIRECT.name || chat.status != ConversationStatus.ACTIVE.name) return@transaction false
        conversationDao.markVerified(conversationId, via, clock()) > 0
    }

    override suspend fun clearVerification(conversationId: String): Boolean = conversationDao.clearVerified(conversationId) > 0

    override suspend fun securityOf(conversationId: String): ContactSecurity? {
        val chat = conversationDao.getConversationById(conversationId)?.takeIf(::isActiveDirect) ?: return null
        val pair = pairOf(chat) ?: return null
        return ContactSecurity(
            contactName = pair.peerName,
            nickname = pair.nickname,
            theirName = pair.theirName,
            showMyPicture = chat.shareAvatar,
            picture = if (chat.hasAvatar) AvatarRef(chat.id, chat.avatarRev) else null,
            verified = chat.verifiedVia != null,
            digits = ContactFingerprint.digits(pair.ours, pair.peer),
            link = VerifyLinkCodec.encode(pair.ours, pair.peer),
        )
    }

    override suspend fun resolveLink(link: VerifyLink): LinkMatch {
        for (chat in conversationDao.getActiveDirectConversations()) {
            val pair = pairOf(chat) ?: continue
            val ours = ContactFingerprint.fp(pair.ours)
            val peer = ContactFingerprint.fp(pair.peer)
            if (link.sender.contentEquals(peer) && link.receiver.contentEquals(ours)) return LinkMatch.Match(chat.id, pair.peerName)
            if (link.sender.contentEquals(ours) && link.receiver.contentEquals(peer)) return LinkMatch.Own
        }
        return LinkMatch.None
    }

    /** Queues [payload] as a control frame of [kind] for [peer] in [conversationId], strictly later than any row it replaces, so an ACK in flight cannot remove the new one. */
    private suspend fun queue(kind: ControlOutboxKind, conversationId: String, peer: String, payload: String, now: Long, wireId: String = "") {
        val existing = outboxDao.queuedAt(kind.name, conversationId, "", wireId, peer)
        outboxDao.enqueue(
            MessageControlOutboxEntity(
                kind = kind.name,
                conversationId = conversationId,
                targetSenderDid = "",
                targetWireId = wireId,
                recipientDid = peer,
                queuedAt = if (existing == null) now else maxOf(now, existing + 1),
                payload = payload,
            ),
        )
    }

    /** Asks the advertise writer to advertise our DID in [conversationId] again, as the chat now stands. */
    private suspend fun readvertiseOurDidIn(conversationId: String) {
        val chat = conversationDao.getConversationById(conversationId) ?: return
        ourDidOf(chat)?.let(mediatorAuthAdvertiser::advertiseLater)
    }

    /** An ACTIVE direct chat a merge may fold into: not blocked and not hidden, the chats that are never tagged. */
    private fun isKeepable(chat: ConversationEntity): Boolean = isActiveDirect(chat) && !chat.blocked && !chat.isHidden

    private fun isActiveDirect(chat: ConversationEntity): Boolean = chat.type == ConversationType.DIRECT.name && chat.status == ConversationStatus.ACTIVE.name

    /** The chat's pair secret, or null when it has none or it is not [ContactFingerprint.PAIR_SECRET_BYTES] bytes. */
    private fun pairSecretOf(chat: ConversationEntity): ByteArray? = chat.pairSecret?.let { Base64Url.decode(it, ContactFingerprint.PAIR_SECRET_BYTES) }

    private fun ourDidOf(scan: ConversationEntity): String? = ConversationMapper.toDomainModel(scan).participants.firstOrNull { it.isCurrentUser }?.userId

    /** The two sides of a direct chat, or null when a row does not name both. */
    private suspend fun pairOf(chat: ConversationEntity): Sides? {
        val participants = ConversationMapper.toDomainModel(chat).participants
        val ours = participants.firstOrNull { it.isCurrentUser }?.userId
        val peer = participants.firstOrNull { !it.isCurrentUser }
        if (ours.isNullOrBlank() || peer == null || peer.userId.isBlank() || peer.userId == ours) return null
        val nickname = contactDao.getContactById(chat.id)?.nickname
        return Sides(ours, peer.userId, nickname ?: peer.displayName, peer.displayName, nickname)
    }

    private class Sides(val ours: String, val peer: String, val peerName: String, val theirName: String, val nickname: String?)

    private companion object {
        const val TAG = "CONTACT_CONFIRM"
    }
}
