package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.devices.InboundDevices
import com.nyx.nyxchat.data.devices.Placement
import com.nyx.nyxchat.data.diag.DiagDrop
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.local.database.dao.InboxJournalDao
import com.nyx.nyxchat.data.local.database.entity.InboxJournalEntity
import com.nyx.nyxchat.data.local.database.entity.InboxState
import com.nyx.nyxchat.data.ratchet.DropReason
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.data.ratchet.RatchetWire
import com.nyx.nyxchat.data.ratchet.ReceiveOutcome
import com.nyx.nyxchat.data.websocket.WebSocketManager.Companion.INVITE_FLOW_TAG
import com.nyx.nyxchat.data.websocket.WebSocketManager.Companion.TAG
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.auth.chatsDamage
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.model.InboundChannel
import com.nyx.nyxchat.domain.model.MessageId
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.utils.isBusyStore
import com.nyx.nyxchat.utils.isDiskFailure
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * The inbound pipeline: three single-coroutine stages on the injected scope that take the frames
 * [InboundQueues] holds through decode ([FrameDecoder]) to the handlers, and the journal that makes
 * a delivery survive a process that dies in the middle of it.
 *
 * ## Ordering
 * Queued deliveries are applied in the order they arrive on the socket. OkHttp hands frames over
 * one at a time on its reader thread; [InboundQueues.enqueue] sorts each one by its shape
 * ([MediatorEnvelope.lane]), queues it and hands that thread straight back, and the stages take it
 * from there:
 *  1. **decode** unpacks the main lane in arrival order: the queued deliveries, and every frame
 *     that is not one JSON object;
 *  2. **control decode** unpacks the control lane: JSON objects with neither `delivery_id` nor
 *     `json` at the top level, the shape of the mediator's direct frames (its ACKs, NACKs and
 *     content replies), so an answer of the mediator's never waits behind a backlog of
 *     deliveries. A frame there whose parse shows a queued delivery after all, a key spelled with
 *     escapes, goes back to the main lane;
 *  3. **dispatch** drops a message whose id breaks `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle" ([MessageId]) with
 *     an ACK only, settles a transport frame (ACK- and NACK-typed frames, every direct frame
 *     of the mediator's, and a frame that failed to unpack) with an ACK only, journals every other
 *     message, runs every registered handler for one message and waits for all of them to return
 *     before it starts the next message, then ACKs the delivery to the mediator once they succeeded.
 *
 * Both decode stages run [FrameDecoder.decode] and hand every decoded frame to the one dispatch
 * stage, so handlers still run one message at a time. A frame of the control lane that is not the
 * mediator's, such as a raw object that fails to unpack, reaches the handlers in the order it was
 * decoded, which can be ahead of deliveries that arrived before it.
 *
 * Every stage, and the ACK, first drops a frame of a connection that `disconnect` ended
 * ([ConnectionView.isRetired]), with no Navia call, no record and no ACK.
 *
 * Causally ordered frames depend on this. The gateway sends a whistle `accept` and then the
 * `delivered` receipt for the open text (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"); the receipt only resolves
 * once the accept has rebound the organisation participant, so the accept's handlers have to
 * finish first.
 *
 * The decode stages hand off to dispatch through an unbounded queue and move straight on to the
 * next frame, so an ACK frame reaches its waiter even while a handler is still running. That is
 * what lets a handler await a mediator ACK while the pipeline keeps flowing. The mediator bounds
 * the main lane's queues: it keeps at most its delivery window of unACKed deliveries in flight,
 * and a delivery is ACKed only after its handlers have returned. It answers each frame the app
 * writes with at most one direct frame, which bounds the control lane by what the app sends.
 *
 * The control stage runs no handler and calls Navia only through the unpack on an open Navia, so
 * the session close's wait for the handlers ([awaitIdle]) covers the control lane through the
 * dispatch stage alone: a control-lane frame that is not the mediator's goes through dispatch like
 * any other, and the mediator's own answers only complete waiters, which `disconnect` fails.
 *
 * A message is journaled (`inbox_journal`, see [dispatch]) only when a complete handler set is about
 * to run it on a live connection: the dispatch stage writes the row, PENDING and carrying the
 * unpacked document, and only while its connection has not been ended by `disconnect` and at least
 * one handler is registered. Until then it stays eligible for redelivery, so a message still queued
 * when the process dies, or when the app lock or a logout ends the connection, reaches the handlers
 * through the mediator's next delivery of it. A frame whose sender Navia did not prove never
 * unpacks, so it is never journaled and no handler sees it. The row's keys are the frame's digest
 * and (sender, message id), so a sender Navia did prove, such as a group co-member who knows an
 * in-flight id, cannot claim another sender's id. An ACK-typed frame is transport only and is never
 * journaled. DONE and DEAD rows older than [AppConstants.WebSocket.INBOX_JOURNAL_RETENTION_MS] are
 * pruned once a connection has stayed authenticated for
 * [AppConstants.WebSocket.INBOX_JOURNAL_PRUNE_SETTLE_MS], at most once per
 * [AppConstants.WebSocket.INBOX_JOURNAL_PRUNE_INTERVAL_MS].
 *
 * ## Navia lifecycle
 * Every Navia call the inbound side makes, the decode stages' unpack and the store probe and the
 * delivery ACK, goes through `NaviaManager`'s `IfOpen` operations, which fail with
 * [com.nyx.nyxchat.data.navia.NaviaClosedException] on a closed Navia instead of opening it, so
 * none of them reopens the store behind the app lock. The message handlers use the lazy
 * operations, and `disconnect` does not stop a handler that is already running. The session close
 * lets such a handler finish: once the socket is down it waits, for a bounded time, for
 * [awaitIdle], and only then shuts Navia. The handler runs on the Navia that is still open, and the
 * [KeyGate], closed by then, keeps it from opening one. Its message is complete: its row goes DONE
 * and its ACK is dropped, so the mediator's redelivery after the next PIN is ACKed as a duplicate.
 * A handler that outlasts the wait meets a shut Navia, and the gate refuses to open it again
 * ([com.nyx.nyxchat.domain.auth.KeyGateClosedException]). Its work stops there, and its message is
 * left incomplete: the row stays PENDING with its attempt given back, and [replayInbox] runs the
 * handlers over it again at the next session start, on a Navia the next PIN opened. [dispatch] logs
 * a warning, in every build, for each message during whose handlers the gate refused to open Navia,
 * and the refusal itself is logged by the gate. Nothing crashes: the refusal is an exception like
 * any other handler failure. Work a handler hands to a coroutine of its own is not waited for, so a
 * handler does its Navia reads before it returns.
 *
 * The journal is reached through a [dagger.Lazy]: building this class, connecting and dialling read
 * no database, so nothing here derives the database key before the first message of a session is
 * journaled.
 *
 * @param ratchet the ratchet layer: opens the frames of type `navia-ratchet/1.0/msg` inside the
 *   journal transaction, and its presence is what makes the pipeline refuse a bare peer frame
 *   outside the allow-list. Null in a test that exercises the pipeline without it; production
 *   always sets it.
 */
internal class InboundPipeline(
    private val scope: CoroutineScope,
    private val queues: InboundQueues,
    private val decoder: FrameDecoder,
    private val connection: ConnectionView,
    private val sender: MediatorSender,
    private val drain: InboundDrain,
    private val inboxJournalDao: dagger.Lazy<InboxJournalDao>,
    private val keyGate: KeyGate,
    private val ratchet: dagger.Lazy<RatchetService>?,
    private val wallClockMs: () -> Long,
    private val callSink: dagger.Lazy<CallFrameSink>? = null,
    private val blocked: BlockedInbound? = null,
    private val lockDeadlineCheck: LockDeadlineCheck? = null,
    private val devices: dagger.Lazy<InboundDevices>? = null,
) {
    /**
     * The database closed under a query. From then on an attempt could be spent and not given back, so
     * no frame is taken in until [replayInbox] runs for the next PIN. Under [dispatchMutex], as the
     * two sets below.
     */
    private var databaseClosed = false

    /** The rows whose spent attempt the database did not take back. */
    private val unreleased = linkedSetOf<String>()

    /** The digests of the frames whose handling met a damaged page. */
    private val setAside = hashSetOf<String>()

    /** Bare peer frames refused for not being in the allow-list ([RatchetWire.BARE_TYPES]), counted and logged by [dispatchLocked]. */
    private val bareRefused = AtomicInteger(0)

    /** Ratchet frames settled without a handler (duplicates, stale frames, refusals), counted and logged by [admit]. */
    private val ratchetDropped = AtomicInteger(0)

    /**
     * Held by [dispatch] for the whole of one message, from its handler snapshot and retire check
     * until its last handler has returned, so [awaitIdle] can wait out the message in the handlers.
     */
    private val dispatchMutex = Mutex()

    private val messageHandlers = ConcurrentHashMap<String, suspend (String) -> Unit>()

    /** The journal prune the last authenticated connection scheduled; see [schedulePrune]. */
    @Volatile
    private var pruneJob: Job? = null

    /**
     * When the inbound journal was last pruned, by the wall clock, or 0 when it has not been in
     * this process.
     */
    private val lastJournalPruneAtMs = AtomicLong(0L)

    init {
        startStages()
    }

    /**
     * Suspends until no message is in the hands of the dispatch stage: at once while the stage
     * waits for its next message, and otherwise once the message it is on has been through all
     * its handlers.
     *
     * Called after the connection is retired, one return is enough. [dispatch] checks a message's
     * connection under the same lock, so every message it takes up afterwards belongs to the
     * connection that ended and is dropped before any handler, unrecorded, for the mediator to
     * redeliver. The session close relies on this: it lets a message whose handlers were running
     * when the socket went down finish on the Navia that is still open, and only then shuts Navia
     * (see "Navia lifecycle" above). It waits as long as the handlers take; the
     * caller sets the bound.
     */
    suspend fun awaitIdle() {
        dispatchMutex.withLock { }
    }

    /**
     * Sends the ACK of [message]'s delivery: on its whistle link when it came from one, otherwise
     * on the main socket ([launchAck]). Nothing is sent once the origin is retired.
     */
    private fun launchAck(message: DecodedMessage, ackTarget: String) {
        val origin = message.origin
        if (origin == null) {
            message.frameDigest?.let { drain.onSettled(message.generation, it) }
            launchAck(ackTarget, message.generation)
        } else if (origin.isRetired()) {
            Logger.d(INVITE_FLOW_TAG, "ACK dropped: its whistle link was retired")
        } else {
            origin.ack(ackTarget)
        }
    }

    /**
     * Sends the ACK for [ackTarget], a delivery that arrived on the connection of [generation], in
     * its own coroutine, so the dispatch stage moves straight on to the next message. Nothing is
     * sent once the connection has been retired.
     */
    private fun launchAck(ackTarget: String, generation: Int) {
        if (connection.isRetired(generation)) {
            Logger.d(INVITE_FLOW_TAG, "ACK dropped: its connection was closed by disconnect")
            return
        }
        scope.launch {
            sender.sendAck(ackTarget, generation)
        }
    }

    /**
     * Starts the three inbound stages, once per process, on the injected scope: the main decode,
     * the control decode and the dispatch.
     *
     * Each stage is a single coroutine, so it is sequential by construction and runs safely on
     * the IO dispatcher it inherits. The two decode stages run side by side and share only what
     * is safe across threads: [AckTracker] and the [com.nyx.nyxchat.data.websocket.control.ControlCorrelator],
     * the dispatch queue, and the unpack counts, which only a frame with a delivery id reaches, and
     * the control stage hands such a frame back to the main lane. All three idle in `receive`
     * between frames and outlive any one connection. Frames queued before a socket drops on its own,
     * or is redialled, are still applied in order, and their ACK goes out on whichever socket is
     * current. The copy of such a message that the mediator redelivers after the reconnect lands
     * behind the original, and [dispatch] re-ACKs it as a duplicate once the original's handlers
     * have returned. Frames still queued when the connection is retired (the app lock, a logout) are
     * dropped by the first stage that meets them, unrecorded and unACKed, and the mediator
     * redelivers them after login. The scope lives as long as the process; a teardown added to it
     * later closes the [InboundQueues] channels as well.
     */
    private fun startStages() {
        scope.launch(CoroutineName("ws-inbound-decode")) {
            for (frame in queues.mainFrames) {
                try {
                    runIsolated("decode") { decoder.decode(frame, MediatorEnvelope.Lane.MAIN) }
                } finally {
                    releaseUnlessHeld(frame)
                }
            }
        }
        scope.launch(CoroutineName("ws-control-decode")) {
            for (frame in queues.controlFrames) {
                if (frame.endsConnection) {
                    decoder.endConnection(frame.generation)
                    continue
                }
                try {
                    runIsolated("control decode") { decoder.decode(frame, MediatorEnvelope.Lane.CONTROL) }
                } finally {
                    releaseUnlessHeld(frame)
                }
            }
        }
        scope.launch(CoroutineName("ws-call-decode")) {
            for (frame in queues.callFrames) {
                try {
                    runIsolated("call decode") { decodeCall(frame) }
                } finally {
                    releaseUnlessHeld(frame)
                }
            }
        }
        scope.launch(CoroutineName("ws-inbound-dispatch")) {
            for (message in queues.decoded) {
                try {
                    runIsolated("dispatch") { dispatch(message) }
                } finally {
                    if (message.chargedChars != NO_CHARGE) queues.release(message.chargedChars)
                }
            }
        }
    }

    /**
     * Gives back [frame]'s share of the inbound budget when the stage that met it is done with it
     * and passed it on to no one: a frame decoded into a [DecodedMessage] keeps its share until the
     * dispatch stage is done, and one handed back to the main lane until that lane's stage is.
     */
    /** A call-lane frame: unpacked, ACKed and handled by the call layer, never journaled (`docs/protocols/calls.md`, "On the device"). */
    private suspend fun decodeCall(frame: InboundFrame) {
        val origin = frame.origin
        if (if (origin != null) origin.isRetired() else connection.isRetired(frame)) return
        // Past the lock deadline nothing unpacks: the frame stays unACKed and the mediator redelivers it after login
        if (lockDeadlineCheck?.lockIfDeadlinePassed() == true) return
        val sink = callSink?.get() ?: return
        sink.onCallFrame(frame.text, origin) { deliveryId ->
            if (origin == null) {
                launchAck(deliveryId, frame.generation)
            } else if (!origin.isRetired()) {
                origin.ack(deliveryId)
            }
        }
    }

    private fun releaseUnlessHeld(frame: InboundFrame) {
        if (frame.charged) queues.release(frame.text.length)
    }

    /**
     * Runs one pipeline step so that its failure stays with that step.
     *
     * The loop outlives anything a step throws, because a stopped stage would strand every later
     * frame in its queue. A cancellation is rethrown only when the stage's own job is being
     * cancelled; a stray one, such as a [kotlinx.coroutines.TimeoutCancellationException]
     * leaking out of a handler's `withTimeout`, is logged and the loop carries on. The log names
     * the exception type only: a throwable passed to [Logger] skips its sanitiser.
     */
    private suspend fun runIsolated(step: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            Logger.e(TAG, "Inbound $step step raised a stray ${e.javaClass.simpleName} - continuing")
        } catch (e: Exception) {
            Logger.e(TAG, "Inbound $step step failed: ${e.javaClass.simpleName}")
        } catch (e: StackOverflowError) {
            Logger.e(TAG, "Inbound $step step failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The dispatch stage: journals one message, hands it to every handler, waits for all of them,
     * then ACKs the delivery once they have succeeded.
     *
     * The handler set is snapshotted first, and a message of a connection that `disconnect` ended
     * ([ConnectionView.isRetired]) is then dropped with no row, no handler and no ACK, so the
     * mediator redelivers it after login. The snapshot comes first because that makes it complete
     * whenever the message is not retired. `WebSocketInitializer` removes the handlers only after
     * it has called `disconnect`, and `disconnect` retires the connection before that removal
     * reaches the handler map. A snapshot that already misses a removed handler was therefore
     * taken after the connection was retired, and the retire check that follows it sees that. So a
     * message that passes the check runs on every handler the session registered.
     *
     * Each message runs under [dispatchMutex], from the snapshot and the retire check to the return
     * of its last handler. So once `disconnect` has retired a connection, one pass through that lock
     * ([awaitIdle]) outlasts every handler that will ever run a message of it: a message already
     * past the check holds the lock until its handlers return, and any later one is dropped by the
     * check. The session close waits on that before it shuts Navia. [replayInbox] takes the same
     * lock.
     *
     * A message whose id falls outside `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle" ([MessageId.isValid]) is dropped
     * next, ahead of the journal, its first database write, so no handler sees it and nothing is
     * keyed on the id. That holds for every inbound type, invites and group control frames
     * included, as it does on the organisation gateway. The drop still ACKs the delivery, so the
     * mediator settles it rather than redelivering a message that can never be stored, and that
     * ACK waits behind the handlers of the messages ahead of it like any other, because this stage
     * is a single coroutine. An ACK-typed frame with such an id is ACKed only when it arrived as a
     * queued delivery, by that delivery id; the mediator's own ACK is dropped without one.
     *
     * A transport frame, ACK- or NACK-typed or any direct frame of the mediator's, is transport
     * only: it writes no row and reaches no handler. The mediator's own direct frames carry a null
     * target and stay unACKed; an ACK- or NACK-typed queued delivery is ACKed by its delivery id,
     * every copy of it.
     *
     * ## The inbound journal
     * Every message Navia unpacked, whose sender is proven by what unpack returns, goes through
     * `inbox_journal` ([InboxJournalDao]), keyed by the frame's digest ([FrameDigest]) and, as a
     * second unique key, by (sender, message id):
     *  1. [InboxJournalDao.admit] finds the frame's row or writes it PENDING, with the unpacked
     *     document, in one transaction, and counts the run about to start as an attempt. Nothing
     *     has run yet, so a process that dies before the commit leaves no trace and the
     *     redelivered frame is admitted afresh; one that dies during the handlers has spent the
     *     attempt, so a frame that kills the process cannot run first at every session start for
     *     good;
     *  2. a row that is DONE or DEAD is a duplicate: its delivery is ACKed and nothing else
     *     happens, whatever became of the original's ACK. A PENDING row is a frame whose handlers
     *     did not finish, and they run again from the row;
     *  3. the handlers run from the row. When every one returns, the row goes DONE and loses its
     *     payload, and only then is the delivery ACKed. A handler that throws leaves the row
     *     PENDING and sends no ACK, so the mediator redelivers; the
     *     [AppConstants.WebSocket.INBOX_MAX_HANDLER_ATTEMPTS]th failure marks the row DEAD, logs it
     *     and ACKs, so one frame cannot hold a delivery slot for good. Handlers that met a closed
     *     key gate, or a connection `disconnect` ended, are interrupted rather than failed: the row
     *     stays PENDING and gives its attempt back. So does one that met a disk that takes no write, or a
     *     database another connection held, and the mediator's next delivery tries it again. So does one that met a damaged page, and it is
     *     set aside until the next start of the process: run again first at every PIN, it would meet
     *     the page every time. It is not ACKed, and the messages after it go on.
     *
     * A PENDING row is also replayed at every session start ([replayInbox]), before the first
     * frame of the new socket. Every handler is idempotent, because a frame whose first run died
     * part way runs them all again. A delivery needs a handler set: a message that finds none is
     * left unjournaled and unACKed for the mediator to redeliver.
     *
     * A frame whose sender Navia did not prove, or that is expired or not yet valid, does not
     * unpack, so it never reaches the journal or a handler: its delivery is ACKed and nothing more
     * happens ([FrameDecoder.decode]). The sender is part of the second key, so a sender Navia did prove
     * that knows an in-flight id cannot claim another sender's message.
     *
     * Each handler is isolated, so one that throws still lets the others see the message.
     */
    private suspend fun dispatch(message: DecodedMessage) {
        // What a frame calls for may go only on the mailbox it came on
        withContext(MailboxReach(message.origin?.takeIf { it.isMailbox }?.whistleDid)) {
            dispatchMutex.withLock { dispatchLocked(message) }
        }
    }

    /** The body of [dispatch]. The caller holds [dispatchMutex]. */
    private suspend fun dispatchLocked(message: DecodedMessage) {
        // First, before the retire check: see dispatch's KDoc for why this snapshot is then complete.
        val handlers = messageHandlers.values.toList()
        if (connection.isRetired(message)) {
            Logger.d(TAG, "Message of a connection closed by disconnect - left for redelivery")
            return
        }

        val messageId = message.messageId

        // the protocol: the id is the receiver's storage and dedupe key, so one outside the limits is
        // settled here, before the journal and before any handler keys a row on it.
        // The log line carries no id.
        if (messageId != null && !MessageId.isValid(messageId)) {
            Logger.w(TAG, "Inbound message id outside the protocol limits - dropped; ACKed when it has a delivery target")
            DiagLog.event(DiagCode.RECV_DROP, DiagKey.REASON to DiagDrop.BAD_ID)
            message.ackTarget?.let { ackTarget -> launchAck(message, ackTarget) }
            return
        }

        // Transport only: no row, no handler. The mediator's direct frames have a null target; an
        // ACK- or NACK-typed queued delivery is ACKed by its delivery id, every copy of it.
        if (message.transportOnly) {
            message.ackTarget?.let { ackTarget -> launchAck(message, ackTarget) }
            return
        }

        // A peer frame that is neither in the ratchet nor one of the types that go bare is refused:
        // downgrade protection. It is ACKed, so it holds no
        // delivery slot, and counted, so the drops are not silent.
        if (ratchet != null && message.ratchetFrame == null && message.type !in RatchetWire.BARE_TYPES) {
            val refused = bareRefused.incrementAndGet()
            DiagLog.event(DiagCode.RECV_DROP, DiagKey.REASON to DiagDrop.BARE_FRAME)
            Logger.w(TAG, "Bare peer frame outside the allow-list refused ($refused so far) - ACKed when it has a delivery target")
            message.ackTarget?.let { ackTarget -> launchAck(message, ackTarget) }
            return
        }

        // Every message that is not transport only was unpacked with a proven sender, and has all
        // three; a transport frame returned above.
        val senderDid = message.senderDid
        val frameDigest = message.frameDigest
        if (messageId == null || senderDid == null || frameDigest == null) {
            Logger.e(TAG, "Decoded message without a sender or a digest - dropped")
            return
        }

        // A row with nothing to run it would turn the redelivery into a duplicate that no handler
        // ever sees.
        if (handlers.isEmpty()) {
            Logger.w(TAG, "No message handler registered - message left for redelivery")
            return
        }
        val candidate = InboxJournalEntity(
            frameDigest = frameDigest,
            senderDid = senderDid,
            messageId = messageId,
            payload = message.handlerJson,
            state = InboxState.PENDING.name,
            attempts = 0,
            receivedAt = wallClockMs(),
        )
        dispatchJournaled(message, handlers, candidate)
    }

    /**
     * Journals [candidate], then runs the handlers from its row and settles it; see the journal
     * section of [dispatch].
     */
    private suspend fun dispatchJournaled(message: DecodedMessage, handlers: List<suspend (String) -> Unit>, candidate: InboxJournalEntity) {
        if (databaseClosed) {
            Logger.w(TAG, "The database is closed to this session - message left for redelivery")
            return
        }
        releaseOwedAttempts()
        if (candidate.frameDigest in setAside) {
            Logger.d(TAG, "Message set aside over a damaged page - left for redelivery")
            return
        }
        // Another run would spend an attempt on top of the one the disk has not let us give back
        if (candidate.frameDigest in unreleased) return
        // The run is counted here, as the row is taken in, so a run that never settles still
        // spends its attempt; a row whose attempts are all spent comes back DEAD.
        val row = settingAside(candidate.frameDigest) { admit(message, candidate) } ?: return
        if (row.state != InboxState.PENDING.name) {
            Logger.w(INVITE_FLOW_TAG, "⚠️ MESSAGE ALREADY PROCESSED - Skipping duplicate")
            // Still ACK it: the mediator holds this delivery until it is ACKed, whatever became
            // of the original's ACK.
            message.ackTarget?.let { ackTarget -> launchAck(message, ackTarget) }
            return
        }
        if (row.frameDigest in setAside) {
            // Another copy of the message was
            settle(row, HandlerOutcome.INTERRUPTED)
            return
        }

        Logger.i(INVITE_FLOW_TAG, "🔄 NOTIFYING ${handlers.size} MESSAGE HANDLERS")
        val outcome = runHandlers(handlers, row.frameDigest, row.payload ?: candidate.payload.orEmpty(), message)
        if (settle(row, outcome)) {
            // The delivery leaves only once the row is DONE, or DEAD after its last attempt.
            message.ackTarget?.let { ackTarget -> launchAck(message, ackTarget) }
        }
    }

    /** Runs [query]; a closed database stops the intake, and a damaged page sets the frame [digest] aside. */
    private inline fun <T> settingAside(digest: String, query: () -> T): T = try {
        onSharedConnection(query)
    } catch (e: Exception) {
        noteRefusal(e, digest)
        throw e
    }

    private fun noteRefusal(failure: Exception, digest: String?) {
        if (failure.chatsDamage() == null) {
            if (failure.isLockRefusal()) databaseClosed = true
        } else if (digest != null && setAside.add(digest)) {
            Logger.w(TAG, "An inbound message met a damaged page - set aside until the next start")
        }
    }

    /** Runs [query] again when the connection went under it because another query had met a damaged page. */
    private inline fun <T> onSharedConnection(query: () -> T): T = try {
        query()
    } catch (e: Exception) {
        if (e.chatsDamage()?.elsewhere != true) throw e
        query()
    }

    /** Whether the run was cut short by the state of the phone, the session or the database, and not by the message. */
    private fun Exception.isInterruption(): Boolean = isLockRefusal() || isDiskFailure() || isBusyStore()

    /** Gives the attempts back that a refusing database did not take; what it refuses again stays owed. */
    private suspend fun releaseOwedAttempts() {
        for (digest in unreleased.toList()) {
            try {
                onSharedConnection { inboxJournalDao.get().releaseAttempt(digest) }
                unreleased -= digest
            } catch (e: Exception) {
                if (!e.isInterruption()) throw e
                noteRefusal(e, digest = null)
                return
            }
        }
    }

    /**
     * Takes [message] into the journal and returns its row, or null when the frame is settled
     * without a handler (its delivery is ACKed here).
     *
     * A ratchet frame is opened by [RatchetService.receive] in the same transaction that writes the
     * row: the frame is decrypted, the session blob stored and the row admitted under the inner
     * message's id, with the inner message's handler document as its payload, so a kill leaves either
     * nothing (the redelivered frame decrypts again) or a PENDING row the replay finishes. A frame
     * already in the journal is never decrypted a second time. A frame no session opens, or that is
     * a duplicate, stale or refused, is dropped with an ACK ([DropReason]); a reset is asked for
     * where the failure says the peer's session is lost. Any other failure throws and leaves the
     * frame for the mediator to redeliver.
     */
    private suspend fun admit(message: DecodedMessage, candidate: InboxJournalEntity): InboxJournalEntity? {
        val frame = message.ratchetFrame ?: return inboxJournalDao.get().admit(candidate).row
        val service = checkNotNull(ratchet) { "A ratchet frame needs the ratchet layer" }.get()
        var placement: Placement? = null
        val outcome = service.receive(
            frame,
            candidate,
            beforeOpen = {
                placement = if (devices == null) Placement(frame.peerDid, null, frame.to) else devices.get().place(frame)
                placement != null
            },
        ) { inner ->
            val placed = checkNotNull(placement)
            InboundMessageJson.build(
                id = inner.id,
                type = inner.type,
                from = placed.from,
                to = placed.to,
                body = inner.body,
                receivedAt = message.receivedAt,
                channel = InboundChannel.RATCHET,
                createdTime = frame.createdTimeSeconds,
                sentAt = inner.sentAt,
                via = placed.via,
                dl = inner.dl,
            ).let(InboundMessageJson::render)
        }
        return when (outcome) {
            is ReceiveOutcome.Admitted -> outcome.admission.row
            is ReceiveOutcome.Dropped -> {
                if (outcome.reason == DropReason.RETIRED_DEVICE) Logger.w(TAG, "Ratchet frame from a retired device dropped")
                val dropped = ratchetDropped.incrementAndGet()
                DiagLog.event(DiagCode.RECV_DROP, DiagKey.REASON to outcome.reason.ordinal)
                Logger.w(TAG, "Ratchet frame settled without a handler: ${outcome.reason.name} ($dropped so far)")
                message.ackTarget?.let { ackTarget -> launchAck(message, ackTarget) }
                null
            }
        }
    }

    /**
     * Runs every handler of [handlers] over [handlerJson], each isolated, so one that throws still
     * lets the others see the message. [message] is the delivery the handlers run for, whose
     * connection or whistle link decides whether the session closed under them, or null for a
     * replay, which belongs to none. A message from a blocked contact runs none of them ([BlockedInbound]).
     *
     * A Navia open the key gate refuses while the handlers run means the session closed under them
     * and outlasted its wait for them: see "Navia lifecycle" in the class comment. The count is
     * the process's, so a refusal elsewhere in the meantime warns here too.
     *
     * A run that met a damaged page sets the frame [digest] aside.
     */
    private suspend fun runHandlers(handlers: List<suspend (String) -> Unit>, digest: String, handlerJson: String, message: DecodedMessage?): HandlerOutcome {
        try {
            if (settingAside(digest) { blocked?.drops(handlerJson) } == true) return HandlerOutcome.COMPLETED
        } catch (e: Exception) {
            if (!e.isInterruption()) throw e
            return HandlerOutcome.INTERRUPTED
        }
        val refusalsBefore = keyGate.refusalCount(KeyGate.Site.NAVIA_OPEN)
        var failures = handlers.mapNotNull { runHandler(it, handlerJson) }
        // The page belongs to another query: every handler may see the message again, as after a redelivery
        if (failures.any { it.chatsDamage()?.elsewhere == true }) failures = handlers.mapNotNull { runHandler(it, handlerJson) }
        val interrupted = failures.any { it.isInterruption() }
        val gateRefused = keyGate.refusalCount(KeyGate.Site.NAVIA_OPEN) != refusalsBefore
        failures.firstOrNull { it.chatsDamage() != null }?.let { noteRefusal(it, digest) }
        // A refused Navia open says nothing of the database
        if (!gateRefused) failures.firstOrNull { it.isLockRefusal() && it.chatsDamage() == null }?.let { noteRefusal(it, digest) }
        if (gateRefused) {
            Logger.w(TAG, "Inbound message handlers met the closed key gate - message left incomplete")
        }
        return when {
            interrupted || gateRefused || (message != null && connection.isRetired(message)) -> HandlerOutcome.INTERRUPTED
            failures.isNotEmpty() -> HandlerOutcome.FAILED
            else -> HandlerOutcome.COMPLETED
        }
    }

    /**
     * Runs one [handler], returning what it threw. A cancellation is rethrown only when the
     * stage's own job is being cancelled; a stray one, such as a
     * [kotlinx.coroutines.TimeoutCancellationException] leaking out of the handler's `withTimeout`,
     * is a failure of the handler, not of the stage. The log names the exception type only: a
     * throwable passed to [Logger] skips its sanitiser.
     */
    private suspend fun runHandler(handler: suspend (String) -> Unit, handlerJson: String): Exception? = try {
        handler(handlerJson)
        null
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        Logger.e(TAG, "Inbound handler raised a stray ${e.javaClass.simpleName} - continuing")
        e
    } catch (e: Exception) {
        Logger.e(TAG, "Inbound handler failed: ${e.javaClass.simpleName}")
        e
    } catch (e: StackOverflowError) {
        Logger.e(TAG, "Inbound handler failed: ${e.javaClass.simpleName}")
        IllegalStateException(e)
    }

    /**
     * Settles the PENDING journal [row] after a run of the handlers ended as [outcome]. A database
     * that refuses leaves the row PENDING, with its attempt owed ([unreleased]).
     *
     * @return true when the delivery may be ACKed: the row is DONE, or the attempt was the last
     *   one and the row is DEAD
     */
    private suspend fun settle(row: InboxJournalEntity, outcome: HandlerOutcome): Boolean = try {
        settingAside(row.frameDigest) { record(row, outcome) }
    } catch (e: Exception) {
        if (!e.isInterruption()) throw e
        unreleased += row.frameDigest
        false
    }

    private suspend fun record(row: InboxJournalEntity, outcome: HandlerOutcome): Boolean {
        val journal = inboxJournalDao.get()
        when (outcome) {
            HandlerOutcome.COMPLETED -> {
                journal.markDone(row.frameDigest)
                return true
            }
            HandlerOutcome.FAILED -> {
                val failed = journal.recordFailure(row.frameDigest, AppConstants.WebSocket.INBOX_MAX_HANDLER_ATTEMPTS)
                if (failed?.state == InboxState.DEAD.name) {
                    // Counts only: an id or a DID would reach logcat in every build.
                    Logger.e(TAG, "Inbound message given up on after ${failed.attempts} attempt(s) - ACKed")
                    return true
                }
                Logger.w(TAG, "Inbound handlers failed (attempt ${failed?.attempts ?: row.attempts}) - message left for redelivery")
                return false
            }
            HandlerOutcome.INTERRUPTED -> {
                // The run said nothing about the frame, so it gives its attempt back: a session
                // that closes under the handlers, a full disk, a busy database or a damaged page must not walk a message to DEAD.
                journal.releaseAttempt(row.frameDigest)
                Logger.d(TAG, "Inbound handlers interrupted - message left PENDING")
                return false
            }
        }
    }

    /**
     * Runs the handlers over every PENDING journal row, oldest first: the frames a previous
     * session took in and did not finish, because the process died or the session closed under
     * their handlers. `WebSocketInitializer` calls it once the handlers are registered and before
     * it connects, so these frames are handled before the first frame of the new socket.
     *
     * A row that completes goes DONE; the mediator, which never got its ACK, redelivers the frame,
     * and the redelivery is ACKed as a duplicate. Each run counts an attempt when it is claimed,
     * before the handlers act, so a row whose handlers never return goes DEAD once its attempts
     * are spent, without running again. Nothing is ACKed here: a replay has no connection.
     * Attempts a refusing database did not take back are given back first. A database that closes
     * ends the replay, with the rows left as they are; a row that met a damaged page before in this
     * process is passed over.
     * Returns at once when no handler is registered, leaving the rows for the next session.
     */
    suspend fun replayInbox() {
        dispatchMutex.withLock {
            runIsolated("replay") {
                databaseClosed = false
                releaseOwedAttempts()
                val handlers = messageHandlers.values.toList()
                if (handlers.isEmpty()) {
                    Logger.d(TAG, "No message handler registered - journal replay skipped")
                    return@runIsolated
                }
                val pending = onSharedConnection { inboxJournalDao.get().pending() }.filter { it.frameDigest !in setAside && it.frameDigest !in unreleased }
                if (pending.isNotEmpty()) Logger.i(TAG, "Replaying ${pending.size} pending inbound message(s)")
                for (pendingRow in pending) {
                    if (databaseClosed) break
                    runIsolated("replay row") {
                        // Counted before the handlers run, like a delivery: a row whose handlers
                        // killed or hung the process last time has spent that attempt, and goes
                        // DEAD here once all of them are spent, instead of running first at every
                        // session start.
                        val row = settingAside(pendingRow.frameDigest) { inboxJournalDao.get().claim(pendingRow.frameDigest) } ?: return@runIsolated
                        if (row.state != InboxState.PENDING.name) {
                            Logger.e(TAG, "Inbound message given up on after ${row.attempts} attempt(s) - replay skipped")
                            return@runIsolated
                        }
                        val payload = row.payload ?: return@runIsolated
                        // A replay came on no link: what it calls for on a mailbox waits for that mailbox's next one
                        settle(row, withContext(MailboxReach(null)) { runHandlers(handlers, row.frameDigest, payload, message = null) })
                    }
                }
            }
        }
    }

    /**
     * Registers [handler] under a unique [id], so it is removed by exactly that id.
     *
     * Handlers run one at a time, in arrival order, and the next message waits until every
     * handler has returned for the current one. A handler awaits its own work so that ordering
     * holds end to end. Awaiting a mediator ACK is safe, because the decode stages resolve ACK
     * frames apart from the handlers; everything else a handler waits on has to be bounded.
     */
    fun addMessageHandler(id: String, handler: suspend (String) -> Unit) {
        messageHandlers[id] = handler
        Logger.d(INVITE_FLOW_TAG, "📝 HANDLER REGISTERED - ID: $id, Total: ${messageHandlers.size}")
    }

    fun removeMessageHandler(id: String) {
        val removed = messageHandlers.remove(id)
        if (removed != null) {
            Logger.d(INVITE_FLOW_TAG, "🗑️ HANDLER REMOVED - ID: $id, Remaining: ${messageHandlers.size}")
        } else {
            Logger.w(INVITE_FLOW_TAG, "⚠️ HANDLER NOT FOUND - ID: $id")
        }
    }

    /**
     * The connection of [generation] has just authenticated. Replaces any pending prune with one
     * that deletes the settled (DONE and DEAD) journal rows
     * older than [AppConstants.WebSocket.INBOX_JOURNAL_RETENTION_MS] once the connection has stayed
     * authenticated for [AppConstants.WebSocket.INBOX_JOURNAL_PRUNE_SETTLE_MS]: by then the
     * mediator has redelivered the previous session's backlog and [dispatch] has de-duplicated it
     * against the rows still there. It prunes at most once per
     * [AppConstants.WebSocket.INBOX_JOURNAL_PRUNE_INTERVAL_MS], and not at all once the
     * connection was replaced or lost. [cancelPrune] cancels it. A failed prune is logged by type
     * and changes nothing else; the next authenticated connection tries again.
     */
    @Synchronized
    fun schedulePrune(generation: Int) {
        pruneJob?.cancel()
        pruneJob = scope.launch(CoroutineName("ws-journal-prune")) {
            delay(AppConstants.WebSocket.INBOX_JOURNAL_PRUNE_SETTLE_MS)
            if (!connection.authenticatedOn(generation)) return@launch

            val now = System.currentTimeMillis()
            val last = lastJournalPruneAtMs.get()
            // A clock that went backwards since the last prune does not hold the next one off.
            if (last != 0L && now >= last && now - last < AppConstants.WebSocket.INBOX_JOURNAL_PRUNE_INTERVAL_MS) {
                return@launch
            }

            try {
                val pruned = inboxJournalDao.get().pruneSettledBefore(now - AppConstants.WebSocket.INBOX_JOURNAL_RETENTION_MS)
                lastJournalPruneAtMs.set(now)
                Logger.d(TAG, "Pruned $pruned journal row(s)")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Type only: a throwable skips the Logger sanitiser. The scope has no exception
                // handler, so an escaping exception would end the process.
                Logger.w(TAG, "Journal prune failed (${e.javaClass.simpleName})")
            }
        }
    }

    /** Stops the journal prune a connection scheduled: the session ended. */
    @Synchronized
    fun cancelPrune() {
        pruneJob?.cancel()
        pruneJob = null
    }
}
