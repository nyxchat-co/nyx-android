package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.devices.CallerListRelease
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.websocket.CallFrameSink
import com.nyx.nyxchat.data.websocket.InboundOrigin
import com.nyx.nyxchat.data.websocket.MediatorEnvelope
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.gcall.GroupCallAnnouncer
import com.nyx.nyxchat.domain.gcall.GroupCallCodec
import com.nyx.nyxchat.domain.gcall.GroupRingFrame
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.JsonText
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * The call lane's decode path (`docs/protocols/calls.md`, "On the device"): unpack, ACK by `delivery_id` at once, drop what
 * is not a `navia-call/1.0` message, run the calls protocol checks, and hand the signal to the runtime. The one other
 * message of the lane, a member's `gcall-ring`, goes to the group call's announcer. It writes no journal row and no receipt. A frame that arrives while Navia is closed stays unACKed.
 */
@Singleton
class CallFrameHandler @Inject constructor(
    private val navia: NaviaManager,
    private val codec: CallSignalCodec,
    private val peers: CallPeerResolver,
    private val runtime: Provider<CallRuntime>,
    private val announcer: Provider<GroupCallAnnouncer>,
    private val callerLists: Provider<CallerListRelease>,
    private val routes: CallRoutes = CallRoutes(),
) : CallFrameSink {

    override suspend fun onCallFrame(frame: String, origin: InboundOrigin?, ack: (String) -> Unit) {
        try {
            val envelope = MediatorEnvelope.parse(frame)
            val deliveryId = envelope.deliveryId
            val unpacked = try {
                navia.unpackIfOpen(envelope.payload)
            } catch (e: NaviaClosedException) {
                Logger.d(TAG, "Navia closed - call frame left for redelivery")
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A verdict on the frame or a fault that redelivery will not change: settle it
                Logger.w(TAG, "Call frame not unpacked (${e.javaClass.simpleName})")
                deliveryId?.let(ack)
                ringIdOf(frame).takeIf { origin == null }?.let { runtime.get().handle(CallEvent.RingRead(it, missed = true)) }
                return
            }
            if (!CallSignalCodec.isCallType(unpacked.msgType)) {
                deliveryId?.let(ack)
                if (unpacked.msgType != DidCommTypes.GCALL_RING) return dropped("not a call type")
                // A group that runs on a mailbox hands out no ring key
                if (origin != null) return dropped("group ring on a link")
                val ring = GroupCallCodec.parseEnd(JsonText.objectOf(unpacked.body)) ?: return dropped("group ring failed validation")
                val to = unpacked.to.singleOrNull() ?: return dropped("group ring without one recipient")
                return announcer.get().rang(GroupRingFrame(ring.groupId, ring.callId, unpacked.from, to, ageOf(frame), ringIdOf(frame)))
            }
            // Asked before the ACK, for every recipient: a Navia that closes in between leaves the frame for redelivery
            val mailboxOnMain = origin == null &&
                try {
                    unpacked.to.any { navia.isMailboxDidIfOpen(it) }
                } catch (e: NaviaClosedException) {
                    Logger.d(TAG, "Navia closed - call frame left for redelivery")
                    return
                }
            deliveryId?.let(ack)
            val ringId = ringIdOf(frame).takeIf { origin == null }

            // A frame that rings and ends here still tells the ring its wake started that it was read, as a refused group ring does. The person
            // hears of a missed call, but for a contact they blocked
            suspend fun unrung(reason: String, isMissed: Boolean = true) {
                dropped(reason)
                val id = ringId ?: return
                val blocked = unpacked.to.firstOrNull()?.let { peers.blocked(unpacked.from, it) } == true
                runtime.get().handle(CallEvent.RingRead(id, missed = isMissed && !blocked))
            }
            val to = unpacked.to.firstOrNull() ?: return unrung("no recipient")
            if (origin != null) {
                if (!origin.isMailbox) return dropped("link is not a mailbox")
                if (unpacked.to != listOf(origin.whistleDid)) return dropped("addressed to another account than its link")
            } else if (mailboxOnMain) {
                return unrung("mailbox signal on the main socket")
            }
            val body = JsonText.objectOf(unpacked.body) ?: return unrung("body is not JSON")
            val parsed = codec.parse(unpacked.msgType, body, unpacked.body.toByteArray(Charsets.UTF_8).size) as? CallSignalParseResult.Valid
                ?: return unrung("signal failed validation")
            val peer = peers.inbound(unpacked.from, to)
                ?: peers.live(unpacked.from, to, runtime.get().state.value.livePeers.peers)
                // The main device takes a call to a DID this one takes none on, so it is not one missed here
                ?: return if (peers.refuses(to)) unrung("no call is taken on this DID", isMissed = false) else unrung("no active direct chat for the pair")
            val signal = parsed.signal
            // The first device of the peer heard from settles the call; another device of the peer is not taken any more (protocol 10.4)
            if (!routes.settle(signal.callId, unpacked.from)) return unrung("call is settled with another device")
            val taken = runtime.get().onSignal(peer, signal, ageOf(frame), ringId)
            if (taken && routes.isPlaced(signal.callId) && settlesOurCall(signal)) runtime.get().releaseOtherDevices(peer, signal.callId)
            // Only for a call that rings: one that is filed with no ring sends nothing at all, and this phone stays as quiet
            if (taken && rings(signal.callId)) callerLists.get().heard(peer.conversationId, unpacked.from, signal, ageOf(frame))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Call frame dropped (${e.javaClass.simpleName})")
        }
    }

    private fun rings(callId: CallId): Boolean = runtime.get().state.value.let { state ->
        state.waiting?.callId == callId || (state.call?.callId == callId && state.phase in RINGING_PHASES)
    }

    /** An answer, a decline or a busy from one device of the callee: the callee's other devices stop ringing. */
    private fun settlesOurCall(signal: CallSignal): Boolean = when (signal) {
        is CallSignal.Answer -> signal.rev == 1L
        is CallSignal.End -> signal.reason == CallEndReason.DECLINED || signal.reason == CallEndReason.BUSY
        else -> false
    }

    private fun dropped(reason: String) {
        Logger.w(TAG, "Call frame dropped: $reason")
    }

    /** Only the mediator sets `age_ms`; a frame without it cannot be shown to be fresh, so it counts as too old to ring or to be answered. */
    private fun ageOf(frame: String): Long = try {
        val json = JsonText.objectOf(frame)
        if (json?.has("age_ms") == true) json.getLong("age_ms") else CallConstants.CALLER_RING_TIMEOUT_MS
    } catch (e: Exception) {
        CallConstants.CALLER_RING_TIMEOUT_MS
    }

    /** The mediator's id of a ring, which its wake carries too. It ties the two and authorises nothing. */
    private fun ringIdOf(frame: String): Long? {
        val hex = JsonText.objectOf(frame)?.opt("ring_id") as? String ?: return null
        return if (RING_ID.matches(hex)) hex.toULong(16).toLong().takeIf { it != 0L } else null
    }

    private companion object {
        const val TAG = "CallFrameHandler"
        val RINGING_PHASES = setOf(CallPhase.RINGING, CallPhase.PENDING_UNLOCK, CallPhase.UNLOCKING)
        val RING_ID = Regex("[0-9a-f]{16}")
    }
}
