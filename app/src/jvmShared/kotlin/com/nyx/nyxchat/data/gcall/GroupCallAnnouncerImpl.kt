package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.call.CallEngagement
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.auth.firstOrRefusal
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.CallHandledHow
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallAnnouncer
import com.nyx.nyxchat.domain.gcall.GroupCallGatePort
import com.nyx.nyxchat.domain.gcall.GroupCallRinger
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.domain.gcall.GroupCallSeats
import com.nyx.nyxchat.domain.gcall.GroupRingFrame
import com.nyx.nyxchat.domain.gcall.watchRing
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.notification.notificationKindOf
import com.nyx.nyxchat.domain.repository.GroupRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Whether the device lets the app interrupt the person now: false under Do Not Disturb, which no ring or notification passes. */
fun interface Interruptions {
    fun allowed(): Boolean
}

/**
 * What a `gcall-start` from another member does (`docs/protocols/group-calls.md`, "Announcing"). It is a group message, whose
 * own wake rings, in front of the app or behind it, for a group of at most [GroupCallRules.RING_MAX_MEMBERS] that is not muted,
 * under no Do Not Disturb and outside any other call, for a start younger than [GroupCallRules.RING_MAX_AGE_MS]. Any other start is the generic new-message
 * notification, which the notifier itself holds back while the app is in front.
 *
 * A start that sat [GroupCallRules.PEEK_MIN_AGE_MS] or more in the queue is looked at first: its room is peeked once, for
 * [CallConstants.QUEUED_OFFER_HOLD_MS] at most, and an empty room is the plain notification, not a ring. A live start rings at once. A ring that goes on is watched ([watchRing]) and stops when the room is found empty. The watch
 * stops with the ring: on Join, when the call ends and when the app locks. On Decline ([declineRing]) the ring goes quiet and its watch
 * goes on as that of a ring nobody answered, and says nothing when it ends.
 *
 * A ring that stops in any way but Join and Decline is one missed call ([GroupCallRinger.missed]). The entry of [watches] stands for it:
 * whoever takes it out is the one to say so. A start that did not ring has its plain notification and is never a missed call as well.
 *
 * A call the phone was already rung for by a push is left to [GroupRingTakeover].
 *
 * A device with no seat in the group's calls ([GroupCallSeats.ours]) does not ring, as it could not join.
 */
@Singleton
class GroupCallAnnouncerImpl internal constructor(
    private val groups: dagger.Lazy<GroupRepository>,
    private val conversations: dagger.Lazy<ConversationDao>,
    private val ringer: GroupCallRinger,
    private val interruptions: Interruptions,
    private val engagement: CallEngagement,
    private val gate: GroupCallGatePort,
    private val takeover: GroupRingTakeover,
    private val notifier: IncomingNotifier,
    private val scope: CoroutineScope,
    private val seats: dagger.Lazy<GroupCallSeats>? = null,
    private val clock: () -> Long,
) : GroupCallAnnouncer,
    AppLockCleanup {
    @Inject
    constructor(
        groups: dagger.Lazy<GroupRepository>,
        conversations: dagger.Lazy<ConversationDao>,
        ringer: GroupCallRinger,
        interruptions: Interruptions,
        engagement: CallEngagement,
        gate: GroupCallGatePort,
        takeover: GroupRingTakeover,
        notifier: IncomingNotifier,
        // Not last: a lambda behind the scope is the clock of the constructor above, and a Lazy would take it as well
        seats: dagger.Lazy<GroupCallSeats>,
        @ApplicationScope scope: CoroutineScope,
    ) : this(groups, conversations, ringer, interruptions, engagement, gate, takeover, notifier, scope, seats, System::currentTimeMillis)

    private val watches = ConcurrentHashMap<String, Job>()

    /** The watches of declined rings. Out of [watches], so none of them ends in a missed call. */
    private val declined = ConcurrentHashMap<String, Job>()

    /** The calls whose room is being looked at before they ring; a stop of one takes it out, and it does not ring then. */
    private val checking = ConcurrentHashMap.newKeySet<String>()

    override suspend fun started(call: GroupCall): NotificationKind? = if (takeover.holds(call, ::show)) null else byItsRule(call, mayRing = true)

    override fun rang(ring: GroupRingFrame) = takeover.received(ring, ::show)

    private suspend fun show(call: GroupCall, mayRing: Boolean) {
        byItsRule(call, mayRing)?.let { notifier.notifyIncoming(it) }
    }

    private suspend fun byItsRule(call: GroupCall, mayRing: Boolean): NotificationKind? {
        val chat = conversations.get().getConversationById(call.groupId)?.let { ConversationMapper.toDomainModel(it) }
        val members = if (chat != null && !chat.isMuted && !chat.isHidden) groups.get().getGroupMembers(call.groupId).firstOrRefusal().size else 0
        // A call already on takes no ring over it: the start is the plain chat notification
        val interrupting = mayRing && interruptions.allowed() && !engagement.isCallEngaged.value && hasSeat(call.groupId)
        // Asked after the announcing, which may look into the room: a word of another device can come meanwhile
        return announce(call, chat, clock(), interrupting, members).takeUnless { takeover.isHandledElsewhere(call) }
    }

    private suspend fun hasSeat(groupId: String): Boolean {
        val seats = seats?.get() ?: return true
        val ours = groups.get().getOurGroupDid(groupId) ?: return true
        return seats.ours(ours) != null
    }

    override fun stopRing(callId: String) {
        takeover.settled(callId)
        checking.remove(callId)
        watches.remove(callId)?.cancel()
        declined.remove(callId)?.cancel()
        ringer.stop(callId)
    }

    override fun declineRing(callId: String) {
        takeover.declined(callId)
        quiet(callId)
    }

    override fun answering(callId: String) = takeover.answering(callId)

    override fun answerGivenUp(callId: String) {
        takeover.answerGivenUp(callId)?.let { handledElsewhere(callId, it.groupId, it.how) }
    }

    override fun handledElsewhere(callId: String, groupId: String, how: CallHandledHow) {
        if (!takeover.handledElsewhere(callId, GroupRingTakeover.Word(groupId, how))) return
        if (how == CallHandledHow.DECLINED) {
            quiet(callId)
        } else {
            checking.remove(callId)
            watches.remove(callId)?.cancel()
            declined.remove(callId)?.cancel()
            ringer.stop(callId)
        }
    }

    /** The ring of [callId] stops as a declined one does: its watch goes on, and says nothing when it ends. */
    private fun quiet(callId: String) {
        checking.remove(callId)
        watches.remove(callId)?.let { watch ->
            declined[callId] = watch
            watch.invokeOnCompletion { declined.remove(callId, watch) }
        }
        ringer.stop(callId)
    }

    override fun callEnded(callId: String) {
        checking.remove(callId)
        declined.remove(callId)?.cancel()
        val watch = watches.remove(callId) ?: return ringer.ended(callId)
        watch.cancel()
        ringer.missed(callId)
    }

    override fun missRinging() = (watches.keys + declined.keys).forEach(::callEnded)

    /** The Join of a ring would need the session. */
    override suspend fun onLocked() {
        missRinging()
        takeover.onLocked()
    }

    /**
     * A muted chat stays silent, call or not, as for a message; a hidden one shows the plain chat notification and never
     * rings; Do Not Disturb stops the ring.
     */
    internal suspend fun announce(call: GroupCall, chat: Conversation?, now: Long, interrupting: Boolean, members: Int): NotificationKind? {
        if (chat?.isMutedAt(now) == true) return null
        val rings = chat != null &&
            interrupting &&
            GroupCallRules.rings(chat.mutedUntil, chat.isHidden, members, now) &&
            now - call.receivedAtMs <= GroupCallRules.RING_MAX_AGE_MS &&
            call.receivedAtMs - call.startedAtMs <= GroupCallRules.RING_MAX_AGE_MS
        if (rings && !(now - call.receivedAtMs >= GroupCallRules.PEEK_MIN_AGE_MS && isOverBeforeRing(call)) && takeover.mayRing(call)) {
            ringer.ring(call)
            watch(call)
            return null
        }
        return chat?.let { notificationKindOf(it.type, it.isHidden) } ?: NotificationKind.CHAT
    }

    /** Whether the call ended, was joined or met a call that is on, or its room is empty, while the room was looked at. */
    private suspend fun isOverBeforeRing(call: GroupCall): Boolean {
        checking.add(call.callId)
        val empty = gate.countSoon(call) == 0
        return !checking.remove(call.callId) || engagement.isCallEngaged.value || empty
    }

    private fun watch(call: GroupCall) {
        // Mapped before it runs, so a watch that ends at once removes its own entry and not a later one's
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val empty = gate.holding(call) { watchRing(call, { gate.peek(it) }, clock, ringing = { !engagement.groupEngaged }) }
            if (!empty) delay(GroupCallRules.RING_MAX_AGE_MS - (clock() - call.receivedAtMs))
            if (watches.remove(call.callId, coroutineContext[Job])) ringer.missed(call.callId)
        }
        watches.put(call.callId, job)?.cancel()
        job.start()
    }
}
