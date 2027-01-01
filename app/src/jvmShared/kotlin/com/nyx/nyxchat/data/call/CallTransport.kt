package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.devices.Introductions
import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.gcall.GroupRingSender
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.model.IceServer
import com.nyx.nyxchat.domain.call.model.IceServersGrant
import com.nyx.nyxchat.domain.gcall.GroupCallCodec
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.pay.PayUiState
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.utils.Base64Url
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** The mediator's call control types (`docs/protocols/calls.md`, "Mediator control plane"). */
internal object CallControlTypes {
    const val CALL_RELAY = "https://didcomm.org/navia/1.0/call-relay"
    const val CALL_AUTH = "https://didcomm.org/navia/1.0/call-auth"
    const val ICE_SERVERS_REQUEST = "https://didcomm.org/navia/1.0/ice-servers-request"
    const val ICE_SERVERS = "https://didcomm.org/navia/1.0/ice-servers"
    const val ICE_SERVERS_RELEASE = "https://didcomm.org/navia/1.0/ice-servers-release"
}

/** What a [CallSignalSender.send] came to. */
sealed interface RelayOutcome {
    data object Acked : RelayOutcome

    /** [mayHaveBeenQueued]: a relay that timed out may still have reached the queue, so an `end` follows. */
    data class Failed(val failure: CallFailure, val mayHaveBeenQueued: Boolean) : RelayOutcome
}

/**
 * Sends one call signal as a `call-relay` (`docs/protocols/calls.md`, "Mediator control plane"), with `auth`, the ring token the
 * peer's DID is advertised under, derived once per send; no `sender` goes. The inner message is packed
 * from the DID this device speaks as ([CallPeer.wireDid]) to the peer's with no forward and no ratchet, on an open Navia only, and
 * travels inside the relay; the mediator puts it on the peer's call lane. Where that DID is a mailbox, its own link carries the relay.
 *
 * A relay that times out, or finds no connection, is sent again with the same id once the socket
 * is back, until [DEADLINE_MS] has passed; a `replayed` NACK means the first attempt went through.
 * A `stale_session` NACK sends once more under a fresh id and the current session. A `payment_required`
 * NACK of a ring funds the callee's DID with a `ring` mark and sends once more under a fresh id; with no
 * token to fund it the call is refused.
 *
 * A signal is packed with no ratchet and so passes no seal: what keeps a new mailbox from writing is asked here
 * ([NewMailboxWait.holdsSealing]), and nothing of a call leaves from one meanwhile. A linked device offers a call only to a
 * contact that can know it ([Introductions]): to any other it asks the main device first, and the call fails if no answer comes.
 */
@Singleton
class CallSignalSender @Inject constructor(
    private val control: MediatorControlClient,
    private val navia: NaviaManager,
    private val codec: CallSignalCodec,
    private val pay: PayFunding = PayFunding.None,
    private val mailboxes: dagger.Lazy<MailboxLinks>,
    private val payUi: PayUiState,
    private val devices: dagger.Lazy<CallDevices> = dagger.Lazy { CallDevices.None },
    private val routes: CallRoutes = CallRoutes(),
    private val waits: dagger.Lazy<NewMailboxWait>? = null,
    private val introductions: dagger.Lazy<Introductions>? = null,
) {
    /**
     * Sends [signal] to the devices of the peer it is for (protocol 10.4): an offer, and whatever else is sent before a device has
     * answered, to every one of them; once a device is settled with, to it alone. The outcome is that of the first device that took it,
     * or of the first that did not when none did.
     *
     * [mayBeOut] is told true just before a request is written and false once it is known not to have been taken, so that
     * a caller which cuts the send knows whether the signal may be with the relay.
     */
    suspend fun send(peer: CallPeer, signal: CallSignal, mayBeOut: (Boolean) -> Unit = {}): RelayOutcome {
        val encoded = codec.encode(signal) as? CallSignalEncodeResult.Encoded ?: return RelayOutcome.Failed(CallFailure.MEDIA, mayHaveBeenQueued = false)
        if (signal is CallSignal.Offer) routes.placed(signal.callId)
        val from = peer.wireDid
        // Asked again here: the level may have been raised since the call had its peer
        if (waits?.get()?.holdsSealing(from) == true || !devices.get().mayCall(peer.ourDid, from)) return RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = false)
        if (signal is CallSignal.Offer && !reaches(from, peer)) return RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = false)
        val targets = targetsOf(peer, signal)
        if (targets.isEmpty()) return RelayOutcome.Acked
        if (CallConstants.relayRings(signal)) {
            // The mediator lets a non-ring relay through for a recipient that holds an in or ring mark, so our own DID needs one before the ring, for the answer
            val own = ownMark(from)
            if (!own.stands && payUi.enforced()) {
                return RelayOutcome.Failed(if (own.noToken) CallFailure.NEEDS_SUBSCRIPTION else CallFailure.UNAVAILABLE, mayHaveBeenQueued = false)
            }
        }
        val out = ConcurrentHashMap.newKeySet<String>()
        val outcomes = coroutineScope {
            targets.map { target ->
                async {
                    sendTo(peer, signal, encoded, from, target) { isOut ->
                        if (isOut) out.add(target) else out.remove(target)
                        mayBeOut(out.isNotEmpty())
                    }
                }
            }.awaitAll()
        }
        return outcomes.firstOrNull { it == RelayOutcome.Acked } ?: outcomes.first()
    }

    private suspend fun reaches(from: String, peer: CallPeer): Boolean {
        val known = introductions?.get() ?: return true
        return known.known(from, peer.peerDid) || known.ensureFrom(from, peer.conversationId, ANNOUNCE_WAIT_MS)
    }

    /**
     * Rings a member's DID for a group call (`docs/protocols/group-calls.md`, "Ring wake"): a `gcall-ring` from our group DID,
     * the DID the start went from, on the call lane, with `wake: ring`, the member's ring token and [ttlS], what is left of the
     * ring's 45 s. A DID that takes no group ring answers `not_callable`; a `payment_required` funds its `ring` mark and tries once more. One
     * attempt otherwise: the start's own wake still reaches the member. A mailbox DID never rings, as its main socket must not
     * speak for it.
     *
     * @return whether the mediator took the ring, or may have: a ring whose answer was lost can sound too, and is cancelled as one
     */
    suspend fun ringGroup(ring: GroupRingSender.Ring, ttlS: Long): Boolean {
        val members = groupRelay(ring, DidCommTypes.GCALL_RING, ttlS, wake = "ring") ?: return false
        var staleRetried = false
        var paid = false
        while (true) {
            val result = control.request(CallControlTypes.CALL_RELAY, setOf(MediatorFeature.CALL), members, id = UUID.randomUUID().toString())
            if (result == ControlResult.Acked || result == ControlResult.TimedOut || result == ControlResult.ConnectionLost) return true
            val code = (result as? ControlResult.Nacked)?.code ?: return false
            when {
                code == NackCode.REPLAYED -> return true
                code == NackCode.STALE_SESSION && !staleRetried -> staleRetried = true
                code == NackCode.PAYMENT_REQUIRED && !paid -> {
                    paid = true
                    if (ring.to !in pay.fund(listOf(ring.to), MarkKind.RING, ownDid = null, group = true).funded) return false
                }
                else -> return false
            }
        }
    }

    /**
     * Ends [ring] on a phone that was woken and has not read it: a `gcall-end` on the call lane with `wake: cancel`, which the
     * mediator turns into a push only while the ring it follows is unread, and never into a VoIP one. The frame itself is of no
     * use to an app that reads it there, so it is gone within [GROUP_CANCEL_TTL_S]. Without a connection or an answer the same frame goes
     * again under the same id while it is [wanted], which is asked before each attempt; an answer of the mediator ends it, but for one
     * `stale_session`.
     */
    suspend fun cancelGroupRing(ring: GroupRingSender.Ring, wanted: suspend () -> Boolean) {
        if (!wanted()) return
        val members = groupRelay(ring, DidCommTypes.GCALL_END, GROUP_CANCEL_TTL_S, wake = "cancel") ?: return
        var id = UUID.randomUUID().toString()
        var staleRetried = false
        while (wanted()) {
            when (val result = control.request(CallControlTypes.CALL_RELAY, setOf(MediatorFeature.CALL), members, id = id)) {
                ControlResult.TimedOut, ControlResult.ConnectionLost -> awaitConnection()
                is ControlResult.NotSent -> if (result.reason == ControlResult.NotSent.Reason.NAVIA_CLOSED) return else awaitConnection()
                is ControlResult.Nacked -> {
                    if (result.code != NackCode.STALE_SESSION || staleRetried) return
                    staleRetried = true
                    id = UUID.randomUUID().toString()
                }
                else -> return
            }
        }
    }

    private suspend fun groupRelay(ring: GroupRingSender.Ring, type: String, ttlS: Long, wake: String): JSONObject? = try {
        // A linked device holds no key of the root: it speaks as its own DID, which the member's device list leads back to the root
        val from = devices.get().ownDevice(ring.ourRoot)
        if (from == null || mailboxes.get().owns(from)) {
            null
        } else {
            val inner = JSONObject().put("id", UUID.randomUUID().toString()).put("type", type).put("body", GroupCallCodec.ringBody(ring.groupId, ring.callId))
            JSONObject()
                .put("next", ring.to)
                .put("auth", Base64Url.encode(ring.token))
                .put("ttl_s", ttlS)
                .put("json", JSONObject(navia.packDirectIfOpen(inner.toString(), from, ring.to)))
                .put("wake", JSONObject().put("kind", wake))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Group ring not packed (${e.javaClass.simpleName})")
        null
    }

    private suspend fun targetsOf(peer: CallPeer, signal: CallSignal): List<String> {
        val reachable = try {
            devices.get().calleeDevices(peer.peerDid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            listOf(peer.peerDid)
        }
        val settled = routes.settledWith(signal.callId) ?: return reachable
        return if (signal is CallSignal.End && signal.reason == CallEndReason.ELSEWHERE) reachable - settled else listOf(settled)
    }

    private suspend fun sendTo(
        peer: CallPeer,
        signal: CallSignal,
        encoded: CallSignalEncodeResult.Encoded,
        from: String,
        target: String,
        mayBeOut: (Boolean) -> Unit,
    ): RelayOutcome {
        val inner = JSONObject().put("id", UUID.randomUUID().toString()).put("type", encoded.type).put("body", encoded.body)
        val mailbox = mailboxes.get().takeIf { it.owns(from) }
        val jwe = try {
            // A mailbox DID is off the main socket: its pack is the one only its own link accepts
            JSONObject(
                if (mailbox != null) {
                    navia.packPeerDirectIfOpen(inner.toString(), from, target).jwe()
                } else {
                    navia.packDirectIfOpen(inner.toString(), from, target)
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Call signal not packed (${e.javaClass.simpleName})")
            return RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = false)
        }
        val auth = try {
            // The root's key derives a token, so a linked device rings with the one the main device gave it
            Base64Url.encode(if (from == peer.ourDid) navia.callTokenIfOpen(peer.ourDid, target) else checkNotNull(devices.get().givenToken(target)) { "no ring token" })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Call token not derived (${e.javaClass.simpleName})")
            return RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = false)
        }
        val wake = when {
            CallConstants.relayRings(signal) -> "ring"
            // The end of a ring we placed tells a device that may still be woken for it (`docs/protocols/calls.md`, "Mediator control plane")
            signal is CallSignal.End && routes.isPlaced(signal.callId) && target != routes.settledWith(signal.callId) -> "cancel"
            else -> null
        }
        val members = {
            JSONObject()
                .put("next", target)
                .put("auth", auth)
                .put("ttl_s", CallConstants.relayTtlSeconds(signal))
                .put("json", JSONObject(jwe.toString()))
                .also { wake?.let { kind -> it.put("wake", JSONObject().put("kind", kind)) } }
        }
        var id = UUID.randomUUID().toString()
        var resent = false
        var staleRetried = false
        var paid = false
        var mayHaveBeenQueued = false
        val finished = withTimeoutOrNull(DEADLINE_MS) {
            while (true) {
                // A call from a mailbox DID signals on that mailbox's own link: its main socket is never asked
                val result = if (mailbox != null) {
                    mailbox.dial(from)
                    mayBeOut(true)
                    mailbox.request(from, CallControlTypes.CALL_RELAY, setOf(MediatorFeature.CALL), members(), AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS).result
                } else {
                    mayBeOut(true)
                    control.request(CallControlTypes.CALL_RELAY, setOf(MediatorFeature.CALL), members(), id = id)
                }
                // Refused or never written: out only if an earlier attempt may be
                val notTaken = result is ControlResult.NotSent || (result is ControlResult.Nacked && result.code != NackCode.REPLAYED)
                if (notTaken) mayBeOut(mayHaveBeenQueued)
                when (result) {
                    ControlResult.Acked -> return@withTimeoutOrNull RelayOutcome.Acked
                    is ControlResult.Nacked -> when (result.code) {
                        NackCode.REPLAYED -> return@withTimeoutOrNull RelayOutcome.Acked
                        NackCode.STALE_SESSION -> {
                            if (staleRetried) return@withTimeoutOrNull RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued)
                            staleRetried = true
                            id = UUID.randomUUID().toString()
                        }
                        NackCode.PAYMENT_REQUIRED -> {
                            if (paid) return@withTimeoutOrNull RelayOutcome.Failed(CallFailure.REFUSED, mayHaveBeenQueued)
                            val funded = pay.fund(listOf(target), MarkKind.RING, ownDid = from.takeIf { mailbox != null }, group = false)
                            if (target !in funded.funded) {
                                val failure = if (target in funded.noToken) CallFailure.NEEDS_SUBSCRIPTION else CallFailure.REFUSED
                                return@withTimeoutOrNull RelayOutcome.Failed(failure, mayHaveBeenQueued)
                            }
                            paid = true
                            id = UUID.randomUUID().toString()
                        }
                        else -> return@withTimeoutOrNull RelayOutcome.Failed(failureOf(result.code), mayHaveBeenQueued)
                    }
                    is ControlResult.Replied -> return@withTimeoutOrNull RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued)
                    ControlResult.TimedOut, ControlResult.ConnectionLost -> {
                        mayHaveBeenQueued = true
                        resent = true
                        if (mailbox == null) awaitConnection() else delay(RETRY_PAUSE_MS)
                    }
                    is ControlResult.NotSent -> {
                        if (result.reason == ControlResult.NotSent.Reason.NAVIA_CLOSED || result.reason == ControlResult.NotSent.Reason.FEATURE_NOT_LISTED) {
                            return@withTimeoutOrNull RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued)
                        }
                        if (mailbox == null) awaitConnection() else delay(RETRY_PAUSE_MS)
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            RelayOutcome.Acked
        }
        return finished ?: RelayOutcome.Failed(CallFailure.NO_REPLY, mayHaveBeenQueued || resent)
    }

    private class OwnMark(val stands: Boolean, val noToken: Boolean)

    private suspend fun ownMark(ourDid: String): OwnMark = try {
        pay.fund(emptyList(), MarkKind.IN, ourDid, group = false).let { OwnMark(it.ownStands, it.ownNoToken) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Own in mark not placed (${e.javaClass.simpleName})")
        OwnMark(stands = false, noToken = false)
    }

    /**
     * Whether a signal of [peer] can go out on a mailbox link: [CallPeer.wireDid] is a mailbox DID on the open Navia and has a row for its link.
     * It reads only, so no pack runs and nothing that a pack could advance is touched.
     */
    suspend fun canPack(peer: CallPeer): Boolean = try {
        navia.isMailboxDidIfOpen(peer.wireDid) && mailboxes.get().owns(peer.wireDid)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Call pack check failed (${e.javaClass.simpleName})")
        false
    }

    private suspend fun awaitConnection() {
        val current = control.connection.value?.id
        withTimeoutOrNull(RECONNECT_WAIT_MS) { control.connection.first { it != null && it.session != null && it.id != current } }
        delay(RETRY_PAUSE_MS)
    }

    private fun failureOf(code: NackCode): CallFailure = when (code) {
        NackCode.NOT_CALLABLE -> CallFailure.NOT_CALLABLE
        NackCode.RATE_LIMITED -> CallFailure.RATE_LIMITED
        NackCode.UNAVAILABLE -> CallFailure.UNAVAILABLE
        else -> CallFailure.REFUSED
    }

    private companion object {
        const val TAG = "CallSignalSender"
        const val DEADLINE_MS = 60_000L
        const val ANNOUNCE_WAIT_MS = 3_000L
        const val RECONNECT_WAIT_MS = 10_000L
        const val RETRY_PAUSE_MS = 250L
        const val GROUP_CANCEL_TTL_S = 60L
    }
}

/** The TURN credentials of a call (`docs/protocols/calls.md`, "Mediator control plane"): one request per call and per refresh, one release per username. */
@Singleton
class IceServersClient @Inject constructor(
    private val control: MediatorControlClient,
    private val mailboxes: dagger.Lazy<MailboxLinks>,
) {
    /** [via] is the DID this device speaks as in the call: a mailbox DID asks on its own link, anything else on the main socket. */
    suspend fun request(via: String? = null): GrantResult {
        val result = ask(via, CallControlTypes.ICE_SERVERS_REQUEST, JSONObject())
        return when (result) {
            is ControlResult.Replied -> if (result.type == CallControlTypes.ICE_SERVERS) parse(result.body) else GrantResult.Refused(CallFailure.UNAVAILABLE)
            is ControlResult.Nacked -> GrantResult.Refused(
                when (result.code) {
                    NackCode.NOT_CALLABLE -> CallFailure.NOT_CALLABLE
                    NackCode.RATE_LIMITED -> CallFailure.RATE_LIMITED
                    else -> CallFailure.UNAVAILABLE
                },
            )
            ControlResult.TimedOut -> GrantResult.Refused(CallFailure.NO_REPLY)
            else -> GrantResult.Refused(CallFailure.UNAVAILABLE)
        }
    }

    /** Best effort: the credentials expire by themselves after 600 s. */
    suspend fun release(username: String, via: String? = null) {
        ask(via, CallControlTypes.ICE_SERVERS_RELEASE, JSONObject().put("username", username))
    }

    private suspend fun ask(via: String?, type: String, members: JSONObject): ControlResult {
        val mailbox = via?.let { mailboxes.get() }?.takeIf { it.mustStayOffMain(via) }
        if (mailbox == null) return control.request(type, setOf(MediatorFeature.ICE_SERVERS), members)
        mailbox.dial(via)
        return mailbox.request(via, type, setOf(MediatorFeature.ICE_SERVERS), members, AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS).result
    }

    private fun parse(body: String): GrantResult {
        return try {
            val json = JSONObject(body)
            // The mediator names the policy it expects: a grant that is not relay-only is never used
            if (json.optString("ice_transport_policy") != "relay") return GrantResult.Refused(CallFailure.REFUSED)
            val servers = json.getJSONArray("ice_servers").objects().map { entry ->
                IceServer(entry.getJSONArray("urls").strings(), entry.getString("username"), entry.getString("credential"))
            }
            if (servers.isEmpty()) GrantResult.Refused(CallFailure.UNAVAILABLE) else GrantResult.Granted(IceServersGrant(servers, json.getLong("ttl_s")))
        } catch (e: Exception) {
            GrantResult.Refused(CallFailure.UNAVAILABLE)
        }
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

    private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
}

sealed interface GrantResult {
    data class Granted(val grant: IceServersGrant) : GrantResult

    data class Refused(val failure: CallFailure) : GrantResult
}
