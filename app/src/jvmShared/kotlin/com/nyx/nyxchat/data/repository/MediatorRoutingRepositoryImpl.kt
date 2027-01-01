package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.EndedGroupMembershipDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.RingFact
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reads our receive DIDs out of Room and advertises through [MediatorAuthAdvertiser].
 *
 * Nothing here logs a DID: which DIDs one device receives on is the linkage the mediator already
 * holds and that no log may repeat. The advertiser logs failures without the DID as well.
 */
@Singleton
class MediatorRoutingRepositoryImpl @Inject constructor(
    private val conversationDao: ConversationDao,
    private val groupMemberDao: GroupMemberDao,
    private val mediatorAuthAdvertiser: MediatorAuthAdvertiser,
    private val endedMemberships: EndedGroupMembershipDao,
) : MediatorRoutingRepository {

    override suspend fun endedGroupReceiveDids(): List<String> = endedMemberships.getDidsWithKeys()

    override suspend fun conversationReceiveDids(): List<String> {
        val now = System.currentTimeMillis()
        val directDids = conversationDao
            .getConversationsByType(ConversationType.DIRECT.name)
            .asSequence()
            .map { ConversationMapper.toDomainModel(it) }
            .filter { it.canStillReceive(now) }
            .mapNotNull { conversation -> conversation.participants.firstOrNull { it.isCurrentUser }?.userId }
            .toList()

        return (directDids + groupMemberDao.getAllOurGroupDids())
            .filter { it.isNotBlank() }
            .distinct()
    }

    override suspend fun waitingReceiveDids(ageMs: Long): List<String> {
        val now = System.currentTimeMillis()
        return waitingScans(now)
            .filter { now - it.createdAt > ageMs }
            .mapNotNull { conversation -> conversation.participants.firstOrNull { it.isCurrentUser }?.userId }
    }

    override suspend fun scansEndAt(): List<Long> = waitingScans(System.currentTimeMillis()).map { it.createdAt + AppConstants.Invite.PENDING_REQUEST_TTL_MS }

    private suspend fun waitingScans(now: Long): List<Conversation> = conversationDao
        .getConversationsByType(ConversationType.DIRECT.name)
        .map { ConversationMapper.toDomainModel(it) }
        .filter { it.status == ConversationStatus.PENDING && it.canStillReceive(now) }

    /**
     * Read from the same rows as [conversationReceiveDids], by the same age ([canStillReceive]): a
     * row leaves that list and enters this one at the same moment. The mediator purges a DID's
     * attributes [AppConstants.Mediator.ATTRIBUTE_PURGE_MS] after their last refresh, and the last
     * advertise that gave this DID a wake went out before the row aged out, so past the window
     * nothing on the mediator still wakes it.
     */
    override suspend fun agedOutPendingDids(): List<String> {
        val now = System.currentTimeMillis()
        return conversationDao
            .getConversationsByType(ConversationType.DIRECT.name)
            .asSequence()
            .map { ConversationMapper.toDomainModel(it) }
            .filter { it.status == ConversationStatus.PENDING && !it.canStillReceive(now) }
            .filter { now - it.createdAt <= AppConstants.Invite.PENDING_REQUEST_TTL_MS + AppConstants.Mediator.ATTRIBUTE_PURGE_MS }
            .mapNotNull { conversation -> conversation.participants.firstOrNull { it.isCurrentUser }?.userId }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
    }

    override fun ringChanges(): Flow<String> = channelFlow {
        var seen = emptyMap<String, Boolean>()
        conversationDao.observeRingFacts().endOnLock().collectLatest { facts ->
            while (true) {
                val now = System.currentTimeMillis()
                val pass = ringPass(seen, facts, now)
                seen = pass.rings
                for (id in pass.changed) {
                    val ours = groupMemberDao.getOurGroupDid(id)
                        ?: conversationDao.getConversationById(id)
                            ?.let { ConversationMapper.toDomainModel(it) }
                            ?.participants?.firstOrNull { it.isCurrentUser }?.userId
                    ours?.takeIf { it.isNotBlank() }?.let { send(it) }
                }
                delay((pass.nextExpiry ?: break) - now)
            }
        }
    }

    override fun advertisesAttributes(): Boolean = mediatorAuthAdvertiser.carriesAttributes()

    // The advertiser's default timeout is the shared 30 s AUTH wait; every advertise uses it.
    override suspend fun advertise(did: String, request: AdvertiseRequest): Result<Unit> = mediatorAuthAdvertiser.advertise(did, request)

    /**
     * ACTIVE always; CLOSED never; PENDING only while the inviter can still accept.
     *
     * A PENDING DIRECT row is the scanner waiting for INVITE-ACCEPT. The inviter accepts nothing for
     * a nonce older than [AppConstants.Invite.PENDING_REQUEST_TTL_MS], counted from when it generated
     * the QR code, which is before the scan that created this row. So once this row is older than
     * the TTL, no genuine accept that was delivered promptly can still arrive for it.
     *
     * The age is read from the row's timestamp, which starts as its creation time but is not
     * frozen there. An inbound message is filed by its `from` alone, so a message from the peer
     * that arrives before its INVITE-ACCEPT is applied lands in a PENDING row for that peer, and
     * storing it moves the row's timestamp to the message's arrival. Each such message restarts
     * this row's window, so its DID can stay advertised for up to the TTL after the last one,
     * longer than the TTL from the scan. That includes a row the accept is not addressed to (the
     * same QR code scanned twice), which can never go live. It lasts only until the accept lands:
     * the accept moves the messages of every other PENDING row for the peer into the row that
     * goes ACTIVE, and deletes those rows.
     *
     * The bound covers advertising only. The INVITE-ACCEPT handler has no age check, on purpose:
     * The mediator queues have no TTL, so a genuine accept can be delivered late, and refusing it
     * would leave the inviter ACTIVE and this side PENDING.
     */
    private fun Conversation.canStillReceive(now: Long): Boolean = when (status) {
        ConversationStatus.ACTIVE -> true
        ConversationStatus.CLOSED -> false
        ConversationStatus.PENDING -> now - createdAt <= AppConstants.Invite.PENDING_REQUEST_TTL_MS
    }
}

/** One look at the chats' ring: [rings] says whether each rings now, [changed] those that differ from [before], [nextExpiry] the soonest end of a timed mute still running. */
internal class RingPass(val rings: Map<String, Boolean>, val changed: List<String>, val nextExpiry: Long?)

internal fun ringPass(before: Map<String, Boolean>, facts: List<RingFact>, now: Long): RingPass {
    val rings = facts.associate { it.id to GroupCallRules.rings(it.mutedUntil, it.isHidden, it.members, now) }
    val changed = rings.filter { (id, now) -> before[id]?.let { it != now } == true }.keys.toList()
    val nextExpiry = facts.mapNotNull { it.mutedUntil }.filter { it > now && it != Conversation.MUTED_ALWAYS }.minOrNull()
    return RingPass(rings, changed, nextExpiry)
}
