package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.call.CallSignalCodec
import com.nyx.nyxchat.data.diag.DiagDrop
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.diag.naviaErr
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.ratchet.RatchetFrame
import com.nyx.nyxchat.data.ratchet.RatchetWire
import com.nyx.nyxchat.data.websocket.WebSocketManager.Companion.AUTH_FAILURE_PREFIX
import com.nyx.nyxchat.data.websocket.WebSocketManager.Companion.INVITE_FLOW_TAG
import com.nyx.nyxchat.data.websocket.WebSocketManager.Companion.TAG
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.data.websocket.control.MediatorDirectFrame
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.InboundChannel
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.logging.redact
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.onClosed
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import uniffi.navia_core.DidCommException
import uniffi.navia_core.UnpackedMessage
import java.util.concurrent.atomic.AtomicInteger

/**
 * The two decode stages' work: unpacking one inbound frame, resolving the mediator's ACKs, NACKs
 * and replies, and settling a frame that fails to unpack. The result is queued for the dispatch
 * stage ([InboundPipeline]).
 *
 * ## ACK contract with the mediator
 * The queued-frame rules assume a mediator that issues delivery ids: the mediator, whose
 * `build_delivery_frame` gives every queued delivery a top-level `delivery_id`. On a mediator that
 * issues none, a queued frame looks like a direct one: it is ACKed by its inner DIDComm message id,
 * and an ACK-typed one is not ACKed at all. The ACK correlation does not depend on that framing,
 * because only an ACK from the configured mediator DID completes a waiter.
 * - **Inbound**: a queued delivery carries the `delivery_id` the mediator's delivery window is
 *   keyed by, so that is what we ACK; [MediatorEnvelope.parse] reads it even from a frame org.json
 *   cannot parse. A frame without one is ACKed by its inner DIDComm message id.
 * - **ACK frames**: only an ACK or NACK that arrived as a direct frame, without a `delivery_id`,
 *   and whose `from` is the configured mediator DID completes a waiter. Navia binds an authcrypt
 *   `from` to the sender's key and unpacks nothing else, so only the mediator's key passes the last
 *   check, however the frame is wrapped. The mediator's own ACK is never ACKed. An ACK-typed frame
 *   that arrived as a queued delivery is therefore not the mediator's ACK: it completes no waiter,
 *   authenticated or not, and it is ACKed by its `delivery_id` so it cannot hold a delivery slot.
 * - **Control plane**: the ACK of the connection AUTH carries the connection's session
 *   (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"), kept here for the manager to publish. The mediator's direct frames
 *   are never ACKed, whatever their type: its NACKs and content replies complete their control
 *   waiter like its ACKs do, and a NACK-typed frame that arrived as a queued delivery is ACKed by
 *   its `delivery_id` alone, like an ACK-typed one.
 *
 * @param hasRatchet whether the ratchet layer is present: it makes the pipeline refuse a bare peer
 *   frame outside the allow-list, and it is absent only in a test that exercises the pipeline without it
 * @param mediatorClockOffset the device clock's lead over the mediator's on the current connection,
 *   which the manager seeds and resets
 */
internal class FrameDecoder(
    private val naviaManager: NaviaManager,
    private val ackTracker: AckTracker,
    private val controlCorrelator: ControlCorrelator,
    private val lockDeadlineCheck: LockDeadlineCheck,
    private val queues: InboundQueues,
    private val drain: InboundDrain,
    private val connection: ConnectionView,
    private val events: ConnectionEvents,
    private val clockFault: ClockFault,
    private val mediatorClockOffset: MediatorClockOffset,
    private val wallClockMs: () -> Long,
    private val hasRatchet: Boolean,
    /** Takes the mediator's `call-ring-dismissed`: the connection it arrived on and the relay it names. */
    private val ringDismissed: suspend (connectionId: Int, requestId: String) -> Unit,
) {
    /**
     * Frames Navia's unpack refused as expired or not yet valid, which this device's clock decides:
     * a phone set a day or more ahead of the senders expires every frame, one set far behind
     * refuses the frames of a sender whose clock is right. Each is ACKed, so none holds a delivery
     * slot, and counted here and in the log, so the drops are not silent.
     */
    private val timeDropped = AtomicInteger(0)

    /** How many frames Navia refused as expired or not yet valid. For the tests. */
    fun timeDroppedCount(): Int = timeDropped.get()

    /**
     * Transient unpack failures counted per frame, so a frame that fails the same way on every
     * delivery is settled at [AppConstants.WebSocket.MAX_TRANSIENT_UNPACK_ATTEMPTS]. Only the main
     * decode stage touches it: only a frame with a delivery id is counted, and the control stage
     * hands such a frame back to the main lane.
     */
    private val unpackAttempts = UnpackAttempts()

    /** The control stage reached the end of the connection of [generation]: the requests still waiting on it fail. */
    fun endConnection(generation: Int) = controlCorrelator.onConnectionEnded(generation)

    /**
     * The decode stages: decodes one inbound frame of [lane] and queues the result for the dispatch stage.
     *
     * The mediator can hand us four shapes:
     *  - `{"delivery_id": "<uuid>", "json": { ...JWE... }}` — a queued message on a mediator that
     *    issues delivery ids.
     *  - `{"json": { ...JWE... }}` — the same, on an older mediator.
     *  - a bare JWE object — the mediator's own direct frames, its ACKs, NACKs and content replies,
     *    which reach the control stage ([MediatorEnvelope.Lane.CONTROL]).
     *  - a bare plain-text string — an auth rejection, which is not DIDComm at all.
     *
     * A frame on the control lane whose parse shows a queued delivery after all
     * ([MediatorEnvelope.Inbound.isQueuedShape]: a top-level key spelled with escapes) goes back to
     * the main lane untouched and is decoded there, behind the frames already queued.
     *
     * A message that unpacks reaches the handlers as [InboundMessageJson.build]'s document. Navia's
     * unpack returns a message only when its sender is proven (an authcrypt layer whose key is the
     * `from`'s) and its `created_time` and `expires_time` are set and current, so `from` is the
     * proven sender and the handlers check nothing of the kind.
     *
     * An ACK frame completes outbound waiters in [AckTracker] only when it arrived as a direct
     * frame, without a `delivery_id`, and its `from` is the configured mediator DID
     * ([BuildConfig.FIXED_MEDIATOR_DID]); its NACK ends the waiter of the id it names with the
     * refusal ([AckTracker.onNackReceived]). The mediator's own ACK arrives that way and
     * is never ACKed back. An ACK-typed frame that arrived as a queued delivery is not the
     * mediator's ACK: it completes no waiter, authenticated or not, and it is ACKed by that
     * delivery id alone, which keeps it out of the mediator's delivery window. An ACK the gate
     * does not count is logged as a warning with its id count and a fixed reason.
     *
     * The same gate decides for the control plane. The mediator's own ACK also completes control
     * waiters ([ControlCorrelator.onAck]), and the one that names the AUTH id of the current
     * connection leaves its session for `authenticate` to publish. Its NACK completes them with
     * its code ([ControlCorrelator.onNack]), and a direct frame of the mediator's of any other type
     * that names a request by `request_id` is a content reply ([ControlCorrelator.onReply]). Each
     * completes only a waiter registered on the connection the frame arrived on. Every direct frame
     * of the mediator's is transport only and never ACKed, whatever its type; one that answers no
     * request is dropped. A NACK-typed frame the gate does not count is logged like an ACK, and one
     * that arrived as a queued delivery is ACKed by that delivery id alone.
     *
     * A frame that fails to unpack, other than the auth rejection, reaches no handler, whatever it
     * claims for itself. Its delivery is ACKed when the failure is a verdict on the frame
     * ([DidCommException.UnpackingException], [DidCommException.SenderNotProven],
     * [DidCommException.Expired], [DidCommException.NotYetValid], the last two only on an
     * authenticated connection), or when the same frame has
     * failed in any other way on [AppConstants.WebSocket.MAX_TRANSIENT_UNPACK_ATTEMPTS] deliveries
     * while the Navia store answered reads; the unpack-failure branch below explains why. The ACK
     * is queued behind the handlers of the messages ahead of it, like any other.
     *
     * A frame of a connection `disconnect` ended ([ConnectionView.isRetired]) is dropped before anything else:
     * no parse, no unpack, no count and no store probe, so the mediator redelivers it after login.
     * Next comes the app lock's deadline check ([LockDeadlineCheck]), run for its side effect only.
     * The [ConnectionView.isRetired] check runs again before the store probe, after it and before the count
     * ([settleUnpackFailure]), and before the result is queued, since the unpack and the probe
     * suspend. The unpack runs on an open Navia only ([NaviaManager.unpackIfOpen]):
     * a frame that finds Navia closed is dropped the same way, never counted, handed out or ACKed.
     * A [CancellationException] from the unpack travels up untouched, and that frame is not
     * counted, handed out or ACKed either.
     */
    suspend fun decode(frame: InboundFrame, lane: MediatorEnvelope.Lane) {
        if (connection.isRetired(frame)) {
            Logger.d(TAG, "Frame of a connection closed by disconnect - left for redelivery")
            return
        }

        // The app lock's deadline check, before the unpack, for what it does: past the deadline it
        // locks, and the close then retires this connection. This frame goes on whatever it
        // returns, as main-lane deliveries are stored and receipted until the close.
        lockDeadlineCheck.lockIfDeadlinePassed()

        val message = frame.text
        // A whistle link answers the mediator's plain-text refusals itself and offers deliveries only
        if (frame.origin == null && message.startsWith(AUTH_FAILURE_PREFIX)) {
            // Plain-text rejection from the mediator, sent right before it closes the socket.
            Logger.e(TAG, "🚫 MEDIATOR REJECTED AUTHENTICATION")
            events.onAuthRejected()
            return
        }

        try {
            val envelope = MediatorEnvelope.parse(message)
            if (frame.origin != null && envelope.deliveryId == null) {
                // The link offers queued deliveries; a frame without a delivery id is not one and
                // has nothing to ACK, so it is dropped before it is unpacked
                Logger.w(TAG, "A whistle link offered a frame without a delivery id - dropped")
                return
            }
            if (lane == MediatorEnvelope.Lane.CONTROL && envelope.isQueuedShape) {
                // A queued delivery whose top-level key the lane classifier could not read, spelled
                // with escapes. It is decoded on the main lane, whose checks run again there.
                Logger.d(TAG, "Queued delivery on the control lane - handed to the main lane")
                // The frame keeps its share of the budget through the hand-back
                frame.charged = false
                val handedBack = InboundFrame(frame.text, frame.generation, frame.origin).also { it.charged = true }
                queues.mainFrames.trySend(handedBack).onClosed { queues.release(handedBack.text.length) }
                return
            }

            // A link's frames are read by its own clock estimate and do not feed the main connection's
            val receivedAt = envelope.receivedAt?.let {
                frame.origin?.onDeviceClock(it, wallClockMs()) ?: mediatorClockOffset.adjust(it, wallClockMs())
            }
            val frameDigest = FrameDigest.of(envelope.redeliveryKey)
            if (frame.origin == null && envelope.deliveryId != null && receivedAt != null) {
                drain.onRead(frame.generation, frameDigest, receivedAt)
            }

            // Try to unpack the message as a DIDComm message
            try {
                val unpackedMessage = naviaManager.unpackIfOpen(envelope.payload)
                clockFault.noteFrameUnpacked()

                Logger.i(INVITE_FLOW_TAG, "📨 DIDCOMM MESSAGE UNPACKED")
                Logger.d(INVITE_FLOW_TAG, "  🆔 ID: ${redact(unpackedMessage.id)}")
                Logger.i(INVITE_FLOW_TAG, "  🏷️ Type: ${unpackedMessage.msgType}")
                Logger.d(INVITE_FLOW_TAG, "  📤 From: ${redact(unpackedMessage.from)}")
                Logger.d(INVITE_FLOW_TAG, "  📥 To: ${unpackedMessage.to.size} recipient(s)")

                // A delivery addressed to a whistle account is handled only when it came on that
                // account's link, and one that came on a link only when it is addressed to that
                // account alone: whichever way it crosses, it is settled like an unpackable frame
                if (crossesSockets(frame.origin, unpackedMessage.to)) {
                    settleCrossSocket(frame, envelope, frameDigest)
                    return
                }

                // Exact match, not `contains("ack")`: types such as feedback/acknowledge/callback
                // would otherwise be classified as ACKs and never acknowledged back, stalling the
                // mediator's delivery window for good.
                val isAck = unpackedMessage.msgType == DidCommTypes.ACK
                val isNack = unpackedMessage.msgType == DidCommTypes.NACK

                // Why this frame is not the mediator's own direct frame, or null when it is
                val notFromMediator = when {
                    frame.origin != null -> "arrived on a whistle link"
                    envelope.deliveryId != null -> "arrived as a queued delivery"
                    unpackedMessage.from != BuildConfig.FIXED_MEDIATOR_DID -> "sender is not the mediator"
                    else -> null
                }

                resolveMediatorFrame(frame, unpackedMessage, isAck, isNack, notFromMediator)

                // Transport only: no row, no handler, and no ACK but by a delivery id
                val transportOnly = isAck || isNack || notFromMediator == null || CallSignalCodec.isCallType(unpackedMessage.msgType)

                // A peer frame in the ratchet stays sealed here: it is opened in the journal
                // transaction, so the session blob and the journal row commit together
                val ratchetFrame = ratchetFrameOf(unpackedMessage, frameDigest, transportOnly)
                // The handlers read the body as the value it encodes (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet");
                // InboundMessageJson owns decoding it from the FFI's body text. `from` is the
                // sender Navia proved: unpack returns nothing for a frame whose sender it did not.
                val handlerJson =
                    if (ratchetFrame != null) {
                        ""
                    } else {
                        InboundMessageJson.build(
                            id = unpackedMessage.id,
                            type = unpackedMessage.msgType,
                            from = unpackedMessage.from,
                            to = unpackedMessage.to,
                            body = unpackedMessage.body,
                            receivedAt = receivedAt,
                            channel = if (hasRatchet) InboundChannel.BARE else null,
                            createdTime = if (hasRatchet) unpackedMessage.createdTime.toLong() else null,
                        ).let(InboundMessageJson::render)
                    }

                // The mediator's own frames are direct socket frames without a delivery_id
                // (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle") and are never ACKed, whatever their type: the mediator
                // ACKs our ACK, and answering that would loop. An ACK- or NACK-typed frame that
                // arrived as a queued delivery is by construction not the mediator's. It is ACKed by
                // that delivery id alone, never the inner-id fallback, so the loop stays closed and
                // ten such frames cannot fill the mediator's delivery window for good.
                val ackTarget =
                    if (transportOnly) {
                        val deliveryTarget = MediatorEnvelope.ackTargetFor(envelope.deliveryId)
                        if (deliveryTarget != null) {
                            Logger.d(INVITE_FLOW_TAG, "Transport frame delivered as a queued delivery - settled by its delivery id")
                        } else {
                            Logger.d(INVITE_FLOW_TAG, "⏭️ Direct frame - not ACKed")
                        }
                        deliveryTarget
                    } else {
                        Logger.d(
                            INVITE_FLOW_TAG,
                            "📤 ACK queued behind the handlers (${if (envelope.deliveryId != null) "delivery_id" else "message id"})",
                        )
                        MediatorEnvelope.ackTargetFor(envelope.deliveryId, unpackedMessage.id)
                    }

                if (connection.isRetired(frame)) {
                    Logger.d(TAG, "Frame of a connection closed by disconnect - left for redelivery")
                    return
                }
                queues.decoded.send(
                    DecodedMessage(
                        handlerJson = handlerJson,
                        messageId = unpackedMessage.id,
                        ackTarget = ackTarget,
                        generation = frame.generation,
                        transportOnly = transportOnly,
                        senderDid = unpackedMessage.from,
                        frameDigest = frameDigest,
                        chargedChars = frame.holdCharge(),
                        type = unpackedMessage.msgType,
                        ratchetFrame = ratchetFrame,
                        receivedAt = receivedAt,
                        origin = frame.origin,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: NaviaClosedException) {
                // Not a fault of the frame: Navia was closed, by the app lock or a logout, and
                // is never reopened from here. Nothing is handed out, counted or ACKed.
                Logger.d(TAG, "Navia closed - frame left for redelivery")
                return
            } catch (e: Exception) {
                settleFailedUnpack(e, envelope, frame, frameDigest)
            } catch (e: StackOverflowError) {
                settleFailedUnpack(IllegalStateException(e), envelope, frame, frameDigest)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Type only: a throwable skips the Logger sanitiser, and a parse error can quote the frame.
            Logger.e(TAG, "Error processing message: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Hands the mediator's own ACK, NACK or content reply in [unpacked] to the waiters it completes,
     * and logs one the gate does not count. [notFromMediator] says why the frame is not the mediator's
     * direct frame, or is null when it is.
     */
    private suspend fun resolveMediatorFrame(
        frame: InboundFrame,
        unpacked: UnpackedMessage,
        isAck: Boolean,
        isNack: Boolean,
        notFromMediator: String?,
    ) {
        // Resolve outbound ACK waiters here, ahead of the dedupe in dispatch() and apart
        // from the handlers: an ACK that repeats ids we are still waiting on always
        // reaches its waiter, duplicate or not. The waiters are the connection AUTH and the
        // per-DID advertises, each taking the ACK as the mediator's word that it registered
        // a DID, so only the mediator's own ACK counts: a direct socket frame without a
        // delivery_id whose from is the configured mediator DID. Navia unpacks only a frame
        // whose sender it proved, and binds the authcrypt from to the sender's key, so the
        // DID check holds however the frame is wrapped. Anyone who can route to one of our
        // DIDs can queue an ACK-typed frame authcrypted from a DID of their own; it unpacks,
        // but as a queued delivery, so a queued ACK-typed frame never counts. The control plane's NACKs and content
        // replies pass the same gate (docs/protocols/whistles.md, "Transport: one socket over Tor per whistle"), and
        // complete a control waiter only of the connection the frame arrived on. The warnings
        // carry the id count only, and no line carries an id or a reply's body.
        if (isAck) {
            val ackedIds = MediatorEnvelope.ackIds(unpacked.body)
            if (notFromMediator != null) {
                Logger.w(INVITE_FLOW_TAG, "ACK ignored: $notFromMediator (${ackedIds.size} id(s))")
            } else {
                // Before the waiter completes, so the session is there when authenticate() resumes
                events.keepSessionOfAuthAck(frame.generation, ackedIds, unpacked.body)
                val matched = ackTracker.onAckReceived(ackedIds)
                val requests = controlCorrelator.onAck(frame.generation, ackedIds)
                Logger.i(
                    INVITE_FLOW_TAG,
                    "✅ ACK received from server - ${ackedIds.size} id(s), $matched matched a pending send, $requests a control request",
                )
            }
        } else if (isNack) {
            val nack = MediatorDirectFrame.nackOf(unpacked.body)
            if (notFromMediator != null) {
                Logger.w(INVITE_FLOW_TAG, "NACK ignored: $notFromMediator (${nack.ids.size} id(s))")
            } else {
                val requests = controlCorrelator.onNack(frame.generation, nack.ids, nack.code, nack.retryAfterSeconds)
                val sends = ackTracker.onNackReceived(nack.ids, nack.code, nack.retryAfterSeconds)
                Logger.i(
                    INVITE_FLOW_TAG,
                    "NACK received from the mediator - ${nack.code.wire}, ${nack.ids.size} id(s), $requests matched a control request, $sends a pending send",
                )
            }
        } else if (notFromMediator == null) {
            val requestId = MediatorDirectFrame.requestIdOf(unpacked.body)
            // It names a relay that was ACKed long since, so it answers no waiter: the call layer knows the relay
            if (requestId != null && unpacked.msgType == DidCommTypes.CALL_RING_DISMISSED) {
                ringDismissed(frame.generation, requestId)
            } else if (requestId != null) {
                val requests = controlCorrelator.onReply(
                    connectionId = frame.generation,
                    requestId = requestId,
                    type = unpacked.msgType,
                    body = unpacked.body,
                )
                Logger.i(INVITE_FLOW_TAG, "Content reply received from the mediator - $requests matched a control request")
            } else {
                Logger.w(INVITE_FLOW_TAG, "Direct mediator frame that answers no request - dropped")
            }
        }
    }

    /**
     * Settles a frame that failed to unpack with [failure]: the unpack-failure branch of
     * [decode], which explains how each kind of failure is told apart.
     */
    private suspend fun settleFailedUnpack(failure: Exception, envelope: MediatorEnvelope.Inbound, frame: InboundFrame, frameDigest: String) {
        // If unpacking fails, it might not be a DIDComm message
        // Type only: Logger.e is not debug-gated, and a failure's message can carry ids,
        // DIDs or text quoted from the frame; a Rust panic message can hold anything.
        Logger.e(INVITE_FLOW_TAG, "⚠️ UNPACKING FAILED: ${failure.javaClass.simpleName}")
        DiagLog.event(DiagCode.RECV_DECRYPT_FAIL, DiagKey.ERR to naviaErr(failure))

        // A frame that will never unpack is ACKed by its mediator delivery id, behind the
        // handlers like any other delivery. The mediator keeps 10 unACKed deliveries per
        // consumer, reclaims them after 60 s and has no dead-letter queue, so ten frames that
        // never unpack would stop delivery to this device for good, across app restarts too.
        //
        // Navia tells the two kinds of failure apart:
        //  - UnpackingException is a fault of the frame itself (malformed, a wrong signature,
        //    addressed to keys this store does not hold, an illegal argument, unsupported or
        //    incompatible crypto, a DID of a method Navia's resolver refuses). Redelivery
        //    changes nothing, so it is ACKed at once.
        //  - SenderNotProven, Expired and NotYetValid are verdicts of Navia 2.0.0's unpack on
        //    the frame: no authcrypt layer that proves the `from`, an `expires_time` that has
        //    passed, a `created_time` more than a day ahead of this clock. They are settled
        //    the same way, ACKed at once and never shown to a handler. The two time verdicts
        //    come from this device's clock, so a phone whose clock is wrong drops every
        //    frame this way: each is counted ([timeDroppedCount]) and logged by type, and a
        //    delivery is ACKed only on an authenticated connection. A clock a day off
        //    fails the mediator's own AUTH ACK the same way, so such a phone never
        //    authenticates and leaves its queue with the mediator.
        //  - DatabaseException is a store, I/O or DID-resolution failure that may clear, so the
        //    frame is left for redelivery. Navia 1.5.0 reports a key-store failure the same
        //    way, and while the store is down every frame fails like this, so the store is
        //    probed with a read first. A store that stays down leaves the frame unACKed and
        //    uncounted, however often it comes back, and an outage leaves the inbox in place.
        //  - A DatabaseException while the store answers can be a fault of the frame itself:
        //    Navia 1.5.0 still reports two that way (a did:peer or did:key DID the frame names
        //    that does not resolve, a key the frame names that its DID document does not
        //    list). Those fail the same way on every delivery, and so can navia-didcomm's
        //    own InvalidState, which arrives the same way. That residual is why such
        //    failures are counted per frame and
        //    the delivery that reaches MAX_TRANSIENT_UNPACK_ATTEMPTS is ACKed, as is every
        //    later one in case that ACK was lost. The accepted risk is the loss of a message
        //    that keeps failing across three deliveries while the store answers, against a
        //    delivery slot held for good.
        //  - Every other failure is settled the way a DatabaseException is: the store is
        //    probed, the failure counts while it answers, and the delivery that reaches the cap
        //    is ACKed. Navia's unpack also fails with GeneralException (an interface that is
        //    not open, or a runtime task that failed, a panic in it included), UniFFI reports
        //    a Rust panic at the FFI as InternalException, and the code between the unpack and
        //    the queue can throw too. None of these tells a fault of the frame from a fault of
        //    Navia. A Navia that cannot serve the unpack fails the probe read as well, which
        //    takes the same interface, lock and runtime, so its failures stay uncounted; a
        //    frame that fails on every delivery while the store answers is settled at the cap
        //    instead of holding its delivery slot for good.
        //  - A NaviaClosedException and a CancellationException are caught above and never
        //    get here: neither says anything about the frame.
        //  - A frame without a delivery_id has nothing the mediator could match, so it stays
        //    unACKed and uncounted, and the store is left unprobed.
        //
        // The organisation gateway settles at the same delivery in `settle_unpack_failure`.
        // It keeps a key-store failure out of the count by the messaging library error kind
        // (`IoError`, on the messaging library 1.1.3). Navia 1.5.0's FFI hands that failure to the
        // app as the same DatabaseException as the frame-fault residual, so the app probes
        // the store instead.
        if (connection.isRetired(frame)) {
            Logger.d(TAG, "Frame of a connection closed by disconnect - left for redelivery")
            return
        }
        val ackTarget = settleUnpackFailure(failure, envelope, frame)

        // The frame goes no further: no handler sees a frame Navia did not unpack, whatever
        // it claims for itself. Only its delivery's ACK is left, queued behind the handlers
        // of the messages ahead of it like every ACK.
        if (connection.isRetired(frame)) {
            Logger.d(TAG, "Frame of a connection closed by disconnect - left for redelivery")
            return
        }
        if (ackTarget != null) {
            queues.decoded.send(
                DecodedMessage(
                    handlerJson = "",
                    messageId = null,
                    ackTarget = ackTarget,
                    generation = frame.generation,
                    transportOnly = true,
                    frameDigest = frameDigest,
                    chargedChars = frame.holdCharge(),
                    origin = frame.origin,
                ),
            )
        }
    }

    /**
     * Whether a delivery that arrived on [origin] (null for the main socket) and is addressed to
     * [to] crosses sockets: a main-socket delivery that names a whistle or mailbox account, or a link delivery
     * whose recipients are not exactly its own account.
     */
    private suspend fun crossesSockets(origin: InboundOrigin?, to: List<String>): Boolean {
        if (origin != null) return to != listOf(origin.whistleDid)
        return to.any { naviaManager.isWhistleDidIfOpen(it) || naviaManager.isMailboxDidIfOpen(it) }
    }

    /**
     * Settles a delivery that [crossesSockets] the way an unpackable frame is settled: ACKed by its
     * delivery id behind the handlers of the messages ahead of it, with no row and no handler. The
     * ACK goes to the delivery's own origin. A frame with no delivery id has nothing to ACK.
     */
    private suspend fun settleCrossSocket(frame: InboundFrame, envelope: MediatorEnvelope.Inbound, frameDigest: String) {
        Logger.w(TAG, "A delivery crossed sockets - settled without a handler")
        if (connection.isRetired(frame)) return
        val ackTarget = MediatorEnvelope.ackTargetFor(envelope.deliveryId) ?: return
        queues.decoded.send(
            DecodedMessage(
                handlerJson = "",
                messageId = null,
                ackTarget = ackTarget,
                generation = frame.generation,
                transportOnly = true,
                frameDigest = frameDigest,
                chargedChars = frame.holdCharge(),
                origin = frame.origin,
            ),
        )
    }

    /**
     * The sealed [RatchetFrame] of [unpacked] when it is a peer frame of type
     * `navia-ratchet/1.0/msg` whose body is `{v: 1, ct}`, and null for every other message. A
     * ratchet frame whose body is not that carries nothing to open: it comes back as a [RatchetFrame]
     * with an empty ciphertext, which the journal transaction settles as malformed rather than hand to a handler.
     * Without the ratchet layer no frame is a ratchet frame.
     */
    private fun ratchetFrameOf(unpacked: UnpackedMessage, frameDigest: String, transportOnly: Boolean): RatchetFrame? {
        if (!hasRatchet || transportOnly || unpacked.msgType != RatchetWire.TYPE_MSG) return null
        val ourDid = unpacked.to.firstOrNull() ?: return null
        return RatchetFrame(
            ourDid = ourDid,
            peerDid = unpacked.from,
            to = unpacked.to,
            ct = RatchetWire.ctOf(unpacked.body) ?: ByteArray(0),
            frameDigest = frameDigest,
            createdTimeSeconds = unpacked.createdTime.toLong(),
            devices = RatchetWire.devicesOf(unpacked.body),
        )
    }

    /**
     * Decides what a frame that failed to unpack with [failure] is ACKed by: its delivery id when
     * the frame is settled, or null to leave it for the mediator to redeliver. The rule is spelled
     * out in [decode]'s unpack-failure branch.
     *
     * Only a frame with a delivery id is counted, since only such a frame can ever be ACKed. A
     * [DidCommException.UnpackingException] is a fault of the frame and is settled at once, and so
     * are the verdicts of Navia 2.0.0's unpack: [DidCommException.SenderNotProven],
     * [DidCommException.Expired] and [DidCommException.NotYetValid]. The two time verdicts come
     * from this device's clock, so they count in [timeDroppedCount] (a direct frame too) and settle a
     * delivery only on an authenticated connection ([ConnectionView.authenticatedOn]): the mediator's AUTH ACK is
     * stamped with its own time, so a phone whose clock is a day or more off fails that unpack and
     * never authenticates, and ACKing the queue it is handed meanwhile would delete messages the
     * mediator holds safely. Before the AUTH ACK is accepted such a delivery stays unACKed. So does
     * one that arrives after the clock was set on a live connection ([ClockFault.clockMovedSinceAuth]): the
     * frame is left for the mediator, [ClockFault.raised] is raised and the connection is redialled,
     * whose AUTH proves the clock again. Every
     * other failure is counted only after [storeAnswersReads] succeeds. For a
     * [DidCommException.DatabaseException] that is because Navia 1.5.0 reports a key-store
     * failure through it as well, and while the store is down every frame fails this way, so such
     * a failure is left for redelivery uncounted. The organisation gateway reaches the same
     * outcome by the messaging library error kind (`IoError`, on 1.1.3); at the app's FFI the store
     * failure and the frame-fault residual arrive as one `DatabaseException`, hence the probe.
     *
     * The rest reach here as a [DidCommException.GeneralException] (Navia's interface is not
     * open, or the runtime task running the unpack failed, a panic in it included), a
     * `uniffi.navia_core.InternalException` (a Rust panic caught at the FFI), any other
     * DidCommException subtype (Navia 1.5.0's unpack raises none), or an exception from outside
     * Navia. They go the same way as a DatabaseException, store probe and retire check included,
     * since none tells a fault of the frame from a fault of Navia. The probe read takes the same
     * interface, lock and runtime as the unpack, so a Navia that cannot serve the unpack fails it
     * as well and leaves its failures uncounted, while a frame that fails on every delivery with
     * the store answering is settled at the cap rather than holding its delivery slot for good.
     * [decode] handles a [NaviaClosedException] and rethrows a [CancellationException]
     * before calling this, so neither is ever counted or ACKed.
     *
     * The count is per frame ([MediatorEnvelope.Inbound.redeliveryKey]) because the mediator mints
     * a new delivery id for every delivery of it; the delivery that reaches the cap is ACKed by its
     * own id, which the mediator accepts for that stored message. Log lines carry counts only.
     *
     * The store probe suspends, so a `disconnect` can retire the frame's connection ([generation])
     * while it runs, with Navia still open. Such a frame is left uncounted: it was not a delivery
     * the live connection applied, and counting it would ACK the frame one live delivery early.
     */
    private suspend fun settleUnpackFailure(
        failure: Exception,
        envelope: MediatorEnvelope.Inbound,
        frame: InboundFrame,
    ): String? {
        val generation = frame.generation
        val origin = frame.origin
        if (failure is DidCommException.Expired || failure is DidCommException.NotYetValid) {
            // Counted before the delivery id is looked at, so the mediator's own direct frames
            // that fail the same way (its AUTH ACK first among them) show in the count too
            val dropped = timeDropped.incrementAndGet()
            DiagLog.event(DiagCode.RECV_DROP, DiagKey.REASON to DiagDrop.CLOCK)
            val deliveryId = MediatorEnvelope.ackTargetFor(envelope.deliveryId)
            if (origin != null) {
                // A link's delivery arrives on a link whose AUTH ACK unpacked, so its clock was right
                // then; the main connection's clock fault and redial are not this frame's business
                return if (deliveryId != null && !origin.isRetired()) {
                    Logger.w(INVITE_FLOW_TAG, "Frame of a whistle link dropped on this device's clock ($dropped so far) - ACKed by its delivery_id")
                    deliveryId
                } else {
                    null
                }
            }
            clockFault.noteTimeVerdict(mediatorFrame = envelope.deliveryId == null, generation = generation)
            if (connection.authenticatedOn(generation) && clockFault.clockMovedSinceAuth(generation)) {
                // The AUTH proved the clock right, so a verdict now may be the clock set since:
                // the frame stays with the mediator and the redial's AUTH proves the clock again
                Logger.w(
                    INVITE_FLOW_TAG,
                    "Frame refused on this device's clock ($dropped so far) - the clock was set since the AUTH, left for redelivery",
                )
                clockFault.raise()
                events.forceReconnect(generation, "Clock set since the AUTH", cancelSocket = false)
                return null
            }
            return if (deliveryId != null && connection.authenticatedOn(generation)) {
                Logger.w(INVITE_FLOW_TAG, "📤 Frame dropped on this device's clock ($dropped so far) - ACKed by its delivery_id")
                deliveryId
            } else {
                Logger.w(
                    INVITE_FLOW_TAG,
                    "Frame refused on this device's clock ($dropped so far) - " +
                        if (deliveryId == null) "a direct frame, nothing to ACK" else "connection not authenticated, left for redelivery",
                )
                null
            }
        }
        val deliveryId = MediatorEnvelope.ackTargetFor(envelope.deliveryId) ?: return null
        return when (failure) {
            is DidCommException.UnpackingException, is DidCommException.SenderNotProven -> {
                Logger.w(INVITE_FLOW_TAG, "📤 ACK queued behind the handlers for an unpackable delivery (delivery_id)")
                deliveryId
            }
            // DatabaseException and every other failure
            else ->
                if (!storeAnswersReads()) {
                    Logger.d(INVITE_FLOW_TAG, "🔄 Key store unavailable; frame left for redelivery, uncounted")
                    null
                } else if (connection.isRetired(frame)) {
                    // decode drops the frame on its next retire check.
                    null
                } else {
                    countTransientUnpackFailure(envelope, deliveryId)
                }
        }
    }

    /**
     * Records a transient unpack failure of the frame [envelope] carries and returns [deliveryId]
     * once that frame has failed on [AppConstants.WebSocket.MAX_TRANSIENT_UNPACK_ATTEMPTS]
     * deliveries, or null to leave it for redelivery.
     */
    private fun countTransientUnpackFailure(envelope: MediatorEnvelope.Inbound, deliveryId: String): String? {
        val failures = unpackAttempts.record(envelope.redeliveryKey)
        return if (failures >= AppConstants.WebSocket.MAX_TRANSIENT_UNPACK_ATTEMPTS) {
            Logger.w(
                INVITE_FLOW_TAG,
                "📤 ACK queued behind the handlers for a frame that failed to unpack on $failures deliveries " +
                    "(${unpackAttempts.size} frame(s) counted)",
            )
            deliveryId
        } else {
            Logger.d(INVITE_FLOW_TAG, "🔄 Frame left for redelivery after $failures transient unpack failure(s)")
            null
        }
    }

    /**
     * True when the Navia store serves a read, false when it is down.
     *
     * Reads [AppConstants.WebSocket.STORE_PROBE_KEY] under
     * [AppConstants.WebSocket.STORE_PROBE_CATEGORY], an entry the app keeps absent, so a healthy
     * store answers with an empty string. A [DidCommException.DatabaseException] from the read, or
     * any other failure, counts as a store that is down, and so the unpack failure that led here
     * is left uncounted. The read runs on an open Navia only ([NaviaManager.getIfOpen]): a closed
     * Navia ([NaviaClosedException]) counts as a store that is down and is never reopened.
     * Cancellation travels up untouched.
     */
    private suspend fun storeAnswersReads(): Boolean = try {
        naviaManager.getIfOpen(AppConstants.WebSocket.STORE_PROBE_CATEGORY, AppConstants.WebSocket.STORE_PROBE_KEY)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Type only: a throwable skips the Logger sanitiser. A ValidationException here is a
        // programming error in the probe names rather than an outage, and the type shows it.
        Logger.w(INVITE_FLOW_TAG, "Store probe failed (${e.javaClass.simpleName}); frame left for redelivery, uncounted")
        false
    }
}
