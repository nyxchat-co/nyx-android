package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.data.call.CallRuntime
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.auth.usableOrFalse
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallHandledBody
import com.nyx.nyxchat.domain.call.CallHandledHow
import com.nyx.nyxchat.domain.call.CallHandledSync
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.gcall.GroupCallAnnouncer
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.gcall.GroupCallSeats
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.tor.LevelChange
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The word one device of ours sends the others about a ring (`docs/protocols/calls.md`, "Handled on another device"): a `sent`
 * item with a `gcall-handled` message, which an app of 1.0 drops as a type it does not know.
 *
 * It is queued only while the app is unlocked, the level is Standard as the person chose it, with no change of it under way, and
 * neither our DID of the chat nor this device's own under it is a mailbox, within [MAX_AGE_MS] of the call's start. Otherwise
 * nothing is queued, and [SyncOutbox] drops a queued one while Tor is in use.
 *
 * The main device applies the word of a linked device and passes it on to its other linked devices.
 */
@Singleton
class OwnDeviceCallWords @Inject constructor(
    private val outbox: dagger.Lazy<SyncOutbox>,
    private val devices: dagger.Lazy<DeviceDao>,
    private val conversations: dagger.Lazy<ConversationDao>,
    private val groups: dagger.Lazy<GroupRepository>,
    private val seats: dagger.Lazy<GroupCallSeats>,
    private val mailboxes: dagger.Lazy<MailboxDids>,
    private val routeStore: MediatorRouteStore,
    private val levelChange: dagger.Lazy<LevelChange>,
    private val session: dagger.Lazy<SessionUsableCheck>,
    private val calls: dagger.Lazy<CallRuntime>,
    private val announcer: dagger.Lazy<GroupCallAnnouncer>,
    private val groupCalls: dagger.Lazy<GroupCallRepository>,
    private val clock: StorageClock,
    @ApplicationScope private val scope: CoroutineScope,
) : CallHandledSync {

    override suspend fun declined(peer: CallPeer, callId: CallId, ageMs: Long) = guarded {
        // On a linked device the chat may have moved to a new root since the ring, and the old one names no seat of ours
        val ours = peer.deviceDid?.let { ourDidIn(peer.conversationId, groupId = null) } ?: peer.ourDid
        send(peer.conversationId, ours, CallHandledBody(groupId = null, callId.value, CallHandledHow.DECLINED), ageMs)
    }

    override suspend fun group(groupId: String, callId: String, how: CallHandledHow, ageMs: Long) = guarded {
        val ours = groups.get().getOurGroupDid(groupId) ?: return@guarded
        send(groupId, ours, CallHandledBody(groupId, callId, how), ageMs)
    }

    /** Applies the word [item] carries, which came from [from], a device of ours, over its link pair. */
    suspend fun take(from: OwnDeviceEntity, item: SyncItem.Sent) = guarded {
        val word = CallHandledBody.parse(item.inner) ?: return@guarded
        val ours = ourDidIn(item.conv, word.groupId) ?: return@guarded
        val groupId = word.groupId
        if (groupId != null) {
            // A call known here is of one group, and only a word that names that one is of it
            if (groupCalls.get().get(word.callId)?.let { it.groupId != groupId } == true) return@guarded
            announcer.get().handledElsewhere(word.callId, groupId, word.how)
        } else if (word.how == CallHandledHow.DECLINED) {
            CallId.parse(word.callId)?.let { calls.get().handle(CallEvent.DeclinedElsewhere(it, item.conv)) }
        }
        // Only the main device has a link pair with a linked one, so this is it: the others hear it from here
        if (!from.main && mayTell(ours)) {
            val others = devices.get().ownDevices().filter { !it.main && it.id != from.id }
            // Owed in the order the words came; the send goes apart, as the next inbound message waits for this call
            others.forEach { outbox.get().queueQuietFor(it.id, listOf(item)) }
            if (others.isNotEmpty()) scope.launch { outbox.get().flushLinking() }
        }
    }

    /** Our DID in the chat [conversationId], which the word names with [groupId] or without: null when we hold no such chat. */
    private suspend fun ourDidIn(conversationId: String, groupId: String?): String? {
        val entity = conversations.get().getConversationById(conversationId) ?: return null
        val type = ConversationMapper.toDomainModel(entity).type
        if (groupId == null) return ConversationMapper.currentUserIds(entity.participants).singleOrNull()?.takeIf { type == ConversationType.DIRECT }
        if (groupId != conversationId || type != ConversationType.GROUP) return null
        return groups.get().getOurGroupDid(groupId)
    }

    private suspend fun send(conversationId: String, ourDid: String, word: CallHandledBody, ageMs: Long) {
        if (ageMs > MAX_AGE_MS || !mayTell(ourDid)) return
        val inner = JSONObject()
            .put("id", UUID.randomUUID().toString())
            .put("type", DidCommTypes.GCALL_HANDLED)
            .put("body", word.encode())
            .put("created_time", clock.nowMillis())
        outbox.get().queue(SyncItem.Sent(conversationId, inner.toString()))
    }

    /** At Standard only, and on no mailbox: elsewhere no frame of its own follows a ring. */
    private suspend fun mayTell(ourDid: String): Boolean {
        if (!session.get().usableOrFalse()) return false
        val standard = routeStore.level.value == PrivacyLevel.STANDARD && routeStore.isLevelChosen && !routeStore.isLevelGuessed
        if (!standard || levelChange.get().isSwitching || mailboxes.get().isMailboxOrUnknown(ourDid)) return false
        // With no seat known, which DID the frame would leave from is not known either
        val seat = seats.get().ours(ourDid) ?: return false
        return !mailboxes.get().isMailboxOrUnknown(seat)
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Ring not told or not taken: ${e.javaClass.simpleName}")
        }
    }

    internal companion object {
        /** After this much of a call its ring is over or about to be, and a word of it stops nothing. */
        const val MAX_AGE_MS = 45_000L
        private const val TAG = "CallWords"
    }
}
