package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One pass over the transfer queue (`docs/protocols/attachments.md`, "On the device"), run by a transfer job.
 *
 * **The session gate.** A pass checks `sessionUsable` ([SessionUsableCheck]) before anything else,
 * and again before each message. Everything that touches storage, the queue in SQLCipher, the
 * preparer and the uploader, the dispatch and the socket, is reached through `dagger.Lazy` and only
 * after that check, so a job the system starts in a process with no session opens neither SQLCipher
 * nor Navia and ends ([TransferPassResult.NoSession]); the next PIN reschedules what is left.
 *
 * **The queue** is read from SQLCipher, never from the job: every `SENDING` message with an item to
 * prepare, upload or send, oldest first, and, for a pass that prepares, every `SCHEDULED` message
 * with an item to prepare, which is prepared and left as it is: nothing of it is uploaded or
 * sent before its time moves it to `SENDING`. For each message, a pass that prepares encrypts its
 * `PREPARING` items ([ItemPreparer]); a pass that uploads uploads its `ENCRYPTED` and `UPLOADING`
 * items ([ItemUploader]) and, once every item is `UPLOADED`, sends its descriptor through the chat
 * send path ([AttachmentDispatch]). A pass that only uploads leaves an item still to prepare to the
 * preparation, and waits for a preparation running in this process before it ends, for at most
 * [PREPARATION_WAIT_MS]; a preparation that outlasts the wait hands what it prepared to a new
 * upload job when it ends ([TransferManager.afterPreparation]).
 *
 * **Failures**. A permanent one fails the message and its items by
 * compare-and-set from `SENDING` ([TransferStore.failMessage]) and is recorded with its reason
 * ([TransferFailures]); the pass goes on with the next message. A transient one is tried again
 * inside the pass, after the wait it names or a growing back-off, a few times; so is anything a
 * step throws that nobody expected (a bug, a storage failure). Once those tries are spent, the
 * message waits and the pass goes on with the next one, so one message that keeps failing holds
 * up no other; the pass then ends with [TransferPassResult.Retry] and the job asks the platform for
 * its own back-off. What stays stored (the grant, the persisted offset) resumes it. A message whose
 * tries were spent in [MAX_STALLED_PASSES] passes in a row, with nothing of it stored further along
 * meanwhile, fails for good ([SendFailure.RETRIES_SPENT]). A pass that only prepares ([PrepareService])
 * has no platform back-off: the service runs it again itself, after a short wait,
 * [MAX_STALLED_PASSES] passes in all and under the same stall limit, so an unreadable pick ends in
 * Retry rather than `PREPARING` for good; a pass still wanting a try after those is left to the
 * next connection, foregrounding or PIN.
 *
 * **Downloads.** A pass of [TransferPhase.DOWNLOAD] downloads the received items the user tapped
 * ([TappedDownloads]), one at a time ([ItemDownloader]), each with a few tries inside the pass; an
 * item whose tries were spent in [MAX_STALLED_PASSES] passes in a row, with nothing more of it
 * landed meanwhile, stops and waits for another tap. What it settles is never reported to the
 * sender.
 *
 * **Never dials.** A grant request goes out only on a connection that is open; the descriptor is
 * sent only while the socket is authenticated. The pass waits for the socket, for at most
 * [AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS], where a text send waits too: before the
 * descriptor, and once per message in a run, when a grant request found no usable connection
 * ([UploadOutcome.WaitForConnection]) and the socket is authenticated again, which asks once
 * more at once. A second such answer, or a socket still down after the wait, ends the pass with
 * [TransferPassResult.WaitForConnection], and the next connection, foregrounding or the
 * manager's watchdog reschedules it ([TransferManager]); that ending is not a stalled pass
 * ([MAX_STALLED_PASSES]). Only the socket manager redials. On the whistle lane there is no one
 * socket to wait for: a message or a download whose account has no link up (the request woke it)
 * is passed over for the rest of the run, and the pass goes on with the other accounts' work; the
 * link's authentication starts the next pass ([WhistleTransfers]).
 *
 * **One at a time, per phase.** Preparing and uploading each run under their own lock, so the
 * preparation of a new item does not wait behind a long upload. Work handed over while a pass of its
 * phase runs is taken by that pass, which goes over the queue once more before it ends
 * ([offerWork]). [cancelRunning] stops a pass in flight: the app lock, or a cancel of the message it
 * works on; it ends with [TransferPassResult.Stopped].
 *
 * **One conversation at a time, on the whistle lane.** A run given a `conversationId` reads only
 * that conversation's messages and tapped downloads, and its phase locks are that conversation's, so
 * the runs of two whistle accounts go side by side and one account's long upload holds nothing of
 * another's; [conversationsWithWork] names the conversations a caller starts a run for
 * ([WhistleTransfers]). A run with none, the main lane's, reads the whole lane under the lane's
 * locks. A turn of such an account ([runInTurn]) waits for no preparation: it sends what is ready.
 *
 * **Stalled passes and the network.** A pass whose tries were spent while [networkReady] says no
 * (the whistle lane's is Tor being ready, and the main lane's is Tor being ready while all chats go
 * through it) is not counted among the [MAX_STALLED_PASSES]: the
 * network, not the item, ran out, so a short offline period does not fail it.
 */
@Singleton
class TransferRunner internal constructor(
    private val session: SessionUsableCheck,
    private val store: Lazy<TransferStore>,
    private val preparer: Lazy<ItemPreparer>,
    private val uploader: Lazy<ItemUploader>,
    private val dispatch: Lazy<AttachmentDispatch>,
    private val webSocketRepository: Lazy<WebSocketRepository>,
    private val downloads: Lazy<DownloadStore>,
    private val downloader: Lazy<ItemDownloader>,
    private val tapped: TappedDownloads,
    private val failures: TransferFailures,
    private val sleep: suspend (Long) -> Unit,
    private val lane: TransferLane = TransferLane.MAIN,
    private val networkReady: () -> Boolean = { true },
    /** Told each time an upload or a descriptor of this lane has used the network. */
    private val usedNetwork: () -> Unit = {},
) {
    @Inject
    constructor(
        session: SessionUsableCheck,
        store: Lazy<TransferStore>,
        preparer: Lazy<ItemPreparer>,
        uploader: Lazy<ItemUploader>,
        dispatch: Lazy<AttachmentDispatch>,
        webSocketRepository: Lazy<WebSocketRepository>,
        downloads: Lazy<DownloadStore>,
        downloader: Lazy<ItemDownloader>,
        tapped: TappedDownloads,
        failures: TransferFailures,
        route: MediatorRouteStore,
        tor: TorController,
        turns: Lazy<DialTurns>,
    ) : this(
        session, store, preparer, uploader, dispatch, webSocketRepository, downloads, downloader, tapped, failures, { delay(it) },
        // While all chats go through Tor, a pass that spent its tries with Tor not ready does not count among the stalled ones
        networkReady = { !route.isTor || tor.status.value == TorStatus.Ready },
        // A turn that dials another account right behind this one would tie the two together
        usedNetwork = { turns.get().owe() },
    )

    /** The three phase locks of one conversation's runs, or of the whole lane's when no conversation is named. */
    private class PhaseLocks {
        val prepare = Mutex()
        val upload = Mutex()
        val download = Mutex()
    }

    private val locks = ConcurrentHashMap<String, PhaseLocks>()

    private fun locksOf(conversationId: String?): PhaseLocks = locks.computeIfAbsent(conversationId.orEmpty()) { PhaseLocks() }

    /** Guards the counts and the offers below. */
    private val state = Any()

    /** Passes of each phase running in this process, and whether work was offered to them since their last read of the queue. */
    private val active = TransferPhase.entries.associateWithTo(mutableMapOf()) { 0 }
    private val offered = TransferPhase.entries.associateWithTo(mutableMapOf()) { false }

    /**
     * Preparations announced or running in this process, by the conversation they were announced for (the main lane's for
     * the whole lane), and a count of the items they finished: an upload pass waits on those of its own rather than ending
     * with an item still to prepare.
     */
    private val preparations = MutableStateFlow(emptyMap<String, Int>())
    private val prepared = MutableStateFlow(0L)

    /** The body of each pass in flight, with the message it is on, for [cancelRunning]. */
    private val running = ConcurrentHashMap<Deferred<TransferPassResult>, String>()

    /**
     * Runs one pass over the queue for [phases], over the messages of [conversationId] alone when it is
     * given. [onPhase] is called as each phase starts work on a message, so the job's notification can
     * say what it is doing.
     */
    suspend fun run(phases: Set<TransferPhase>, conversationId: String? = null, onPhase: suspend (TransferPhase) -> Unit = {}): TransferPassResult = runPass(phases, conversationId, waitForPreparation = true, onPhase)

    /**
     * [run] for a conversation whose turn has come: an item still being prepared is left for a later turn, so the turn lasts
     * no longer than its network work.
     */
    suspend fun runInTurn(phases: Set<TransferPhase>, conversationId: String): TransferPassResult = runPass(phases, conversationId, waitForPreparation = false) {}

    private suspend fun runPass(phases: Set<TransferPhase>, conversationId: String?, waitForPreparation: Boolean, onPhase: suspend (TransferPhase) -> Unit): TransferPassResult {
        val preparing = TransferPhase.PREPARE in phases
        try {
            if (!session.checkSessionUsable()) return TransferPassResult.NoSession
            return coroutineScope {
                // Lazy, so it is recorded for [cancelRunning] before it starts
                val body = async(start = CoroutineStart.LAZY) { passes(phases, onPhase, Run(conversationId, waitForPreparation)) }
                running[body] = ""
                try {
                    body.await()
                } catch (e: CancellationException) {
                    // [cancelRunning] stopped the body; this caller goes on
                    if (!isActive) throw e
                    TransferPassResult.Stopped
                } finally {
                    running.remove(body)
                }
            }
        } finally {
            if (preparing) preparationEnded(conversationId)
        }
    }

    /**
     * The conversations of this lane with work for a pass: a message to prepare, upload or send, or a
     * download the user tapped. Empty with no usable session, and nothing is read then.
     */
    suspend fun conversationsWithWork(): Set<String> {
        if (!session.checkSessionUsable()) return emptySet()
        val queued = store.get().queuedConversations(lane)
        val downloading = downloads.get().downloading(lane).filter { it.id in tapped }.map { it.conversationId }
        return queued + downloading
    }

    /** Whether a pass of [phases] over [conversationId] would use the network now ([workAtHand]). */
    suspend fun hasNetworkWork(conversationId: String, phases: Set<TransferPhase>): Boolean = workAtHand(conversationId, phases).isNotEmpty()

    /**
     * What a pass of [phases] over [conversationId] would move over the network now, by id: each message with an item ready to
     * upload, or with all of them up and its descriptor still to go, and each download the user tapped. A message that waits
     * only for its peer is not here: nothing this device does would send it.
     */
    suspend fun workAtHand(conversationId: String, phases: Set<TransferPhase>): Set<String> {
        val fetches = if (TransferPhase.DOWNLOAD in phases) tappedDownloads(conversationId) else emptyList()
        val sends = if (TransferPhase.UPLOAD in phases) store.get().queue(lane, conversationId).filter { isReady(it) } else emptyList()
        return (fetches + sends).toSet()
    }

    /** Whether any of [work], taken from [workAtHand] before a turn, did not go: it failed, or it is still at hand. */
    suspend fun leftBehind(conversationId: String, phases: Set<TransferPhase>, work: Set<String>): Boolean {
        val still = workAtHand(conversationId, phases)
        return work.any { id ->
            id in still ||
                store.get().message(id)?.status == MessageStatus.FAILED.name ||
                downloads.get().item(id).let { it != null && it.transferState != TransferState.AVAILABLE.name }
        }
    }

    private suspend fun isReady(messageId: String): Boolean {
        val states = store.get().items(messageId).map { it.transferState }
        if (states.isEmpty() || states.any { it !in TransferStore.OUTGOING_STATES }) return false
        if (states.any { it == TransferState.ENCRYPTED.name || it == TransferState.UPLOADING.name }) return true
        return states.all { it == TransferState.UPLOADED.name } && !dispatch.get().awaitsPeer(messageId)
    }

    /** Whether the lane has something left to send that this device can still move on: what waits for its peer alone does not count. */
    suspend fun hasSends(): Boolean = store.get().queue(lane).any { !store.get().staysLocal(it) && !waitsForPeer(it) }

    private suspend fun waitsForPeer(messageId: String): Boolean = store.get().items(messageId).all { it.transferState == TransferState.UPLOADED.name } && dispatch.get().awaitsPeer(messageId)

    /** Whether [conversationId] still has something for a pass of [phases] to send or fetch, ready or not. */
    suspend fun hasQueued(conversationId: String, phases: Set<TransferPhase>): Boolean = (TransferPhase.UPLOAD in phases && store.get().queue(lane, conversationId).isNotEmpty()) ||
        (TransferPhase.DOWNLOAD in phases && hasTappedDownload(conversationId))

    private suspend fun hasTappedDownload(conversationId: String): Boolean = tappedDownloads(conversationId).isNotEmpty()

    private suspend fun tappedDownloads(conversationId: String): List<String> = downloads.get().downloading(lane).filter { it.conversationId == conversationId && it.id in tapped }.map { it.id }

    /**
     * Hands work of [phase] to a pass of that phase running in this process.
     *
     * @return true when one runs and will read the queue again before it ends; false when none runs,
     *   and the caller schedules a job
     */
    fun offerWork(phase: TransferPhase): Boolean = synchronized(state) {
        if (active.getValue(phase) == 0) return false
        offered[phase] = true
        true
    }

    /**
     * A preparation is about to start in this process (PrepareService, or the whistle lane's for [conversationId]): an upload
     * pass of the same waits for it.
     */
    fun expectPreparation(conversationId: String? = null) {
        preparations.update { it + (conversationId.orEmpty() to (it[conversationId.orEmpty()] ?: 0) + 1) }
    }

    /** The preparation [expectPreparation] announced did not start. */
    fun preparationNotStarted(conversationId: String? = null) {
        preparationEnded(conversationId)
    }

    /**
     * Drops every preparation announced and not yet run, at the app lock: the lock stops the
     * preparation, and the next PIN announces again what it starts.
     */
    fun forgetPreparations() {
        preparations.value = emptyMap()
        prepared.update { it + 1 }
    }

    /** Stops the passes in flight on [messageId], or every pass in flight when it is null. */
    fun cancelRunning(messageId: String? = null) {
        for ((body, current) in running) {
            if (messageId == null || current == messageId) body.cancel(CancellationException("Transfer stopped"))
        }
    }

    private fun preparationEnded(conversationId: String?) {
        preparations.update {
            val left = (it[conversationId.orEmpty()] ?: 0) - 1
            if (left > 0) it + (conversationId.orEmpty() to left) else it - conversationId.orEmpty()
        }
        prepared.update { it + 1 }
    }

    /** What one run of [passes] carries from one read of the queue to the next. */
    private class Run(val conversationId: String?, val waitForPreparation: Boolean) {
        /** Messages whose tries this run spent: later reads of the queue in this run pass over them. */
        val deferred = mutableSetOf<String>()

        /** The longest wait one of them named, once one did: the run then ends asking for the job's back-off. */
        var retryAfterMs: Long? = null

        /** Messages whose grant request already found no usable connection once in this run, and was asked again at once. */
        val askedAgain = mutableSetOf<String>()
    }

    /** Goes over the queue, again for each offer that came meanwhile. */
    private suspend fun passes(phases: Set<TransferPhase>, onPhase: suspend (TransferPhase) -> Unit, run: Run): TransferPassResult {
        val counted = phases.toList()
        synchronized(state) { counted.forEach { active[it] = active.getValue(it) + 1 } }
        var ended = false
        try {
            while (true) {
                synchronized(state) { counted.forEach { offered[it] = false } }
                val result = pass(phases, onPhase, run)
                if (result != PassEnd.Done) return result.asResult()
                val again = synchronized(state) {
                    if (counted.any { offered.getValue(it) }) {
                        true
                    } else {
                        counted.forEach { active[it] = active.getValue(it) - 1 }
                        ended = true
                        false
                    }
                }
                if (!again) return run.retryAfterMs?.let { TransferPassResult.Retry(it) } ?: TransferPassResult.Done
            }
        } finally {
            if (!ended) synchronized(state) { counted.forEach { active[it] = active.getValue(it) - 1 } }
        }
    }

    private sealed interface PassEnd {
        data object Done : PassEnd
        data class End(val result: TransferPassResult) : PassEnd

        fun asResult(): TransferPassResult = when (this) {
            Done -> TransferPassResult.Done
            is End -> result
        }
    }

    /** One read of the queue and the work on it, under the locks of [phases]. */
    private suspend fun pass(phases: Set<TransferPhase>, onPhase: suspend (TransferPhase) -> Unit, run: Run): PassEnd {
        while (true) {
            val preparedBefore = prepared.value
            val outcome = withPhaseLocks(phases, locksOf(run.conversationId)) { queuePass(phases, onPhase, run) }
            if (outcome !is QueueOutcome.PreparationPending) return (outcome as QueueOutcome.Ended).end
            // An item is still being prepared in this process: wait for it, unlocked, then go again.
            // Bounded, so a preparation that never ran cannot hold the job past its own limits.
            if (!preparing(run) && prepared.value == preparedBefore) return PassEnd.Done
            withTimeoutOrNull(PREPARATION_WAIT_MS) { prepared.first { it != preparedBefore } } ?: return PassEnd.Done
        }
    }

    private fun preparing(run: Run): Boolean = run.conversationId.orEmpty() in preparations.value

    private suspend fun <T> withPhaseLocks(phases: Set<TransferPhase>, locks: PhaseLocks, block: suspend () -> T): T {
        val prepareHeld = TransferPhase.PREPARE in phases
        val uploadHeld = TransferPhase.UPLOAD in phases
        val downloadHeld = TransferPhase.DOWNLOAD in phases
        // Always in this order, so a pass of several phases never deadlocks with one of fewer
        if (prepareHeld) locks.prepare.lock()
        try {
            if (uploadHeld) locks.upload.lock()
            try {
                if (downloadHeld) locks.download.lock()
                try {
                    return block()
                } finally {
                    if (downloadHeld) locks.download.unlock()
                }
            } finally {
                if (uploadHeld) locks.upload.unlock()
            }
        } finally {
            if (prepareHeld) locks.prepare.unlock()
        }
    }

    private sealed interface QueueOutcome {
        data class Ended(val end: PassEnd) : QueueOutcome

        /** Every other message is done; one still waits for its preparation, which runs elsewhere in this process. */
        data object PreparationPending : QueueOutcome
    }

    private suspend fun queuePass(phases: Set<TransferPhase>, onPhase: suspend (TransferPhase) -> Unit, run: Run): QueueOutcome {
        if (!session.checkSessionUsable()) return QueueOutcome.Ended(PassEnd.End(TransferPassResult.NoSession))
        val sending = TransferPhase.PREPARE in phases || TransferPhase.UPLOAD in phases
        var pendingPreparation = false
        // The `SENDING` messages, then the scheduled ones, which the preparation alone takes: they
        // are prepared ahead of their time and kept, and their upload waits for the send that moves
        // them to `SENDING`
        val queue = if (sending) loggedRead { queueOf(phases, run.conversationId) } else emptyList()
        for (messageId in queue) {
            if (messageId in run.deferred) continue
            currentCoroutineContext().ensureActive()
            if (!session.checkSessionUsable()) return QueueOutcome.Ended(PassEnd.End(TransferPassResult.NoSession))
            markRunning(messageId)
            val before = loggedRead { store.get().items(messageId) }
            when (val outcome = message(messageId, before, phases, onPhase, run)) {
                MessageOutcome.Done -> Unit
                MessageOutcome.PreparationPending -> pendingPreparation = true
                is MessageOutcome.End -> {
                    val result = outcome.result
                    // A whistle account whose link is down was woken by the request: its message
                    // waits for the link's authentication, and the other accounts' work goes on
                    if (result == TransferPassResult.WaitForConnection && lane == TransferLane.WHISTLE) {
                        run.deferred += messageId
                        continue
                    }
                    if (result !is TransferPassResult.Retry) return QueueOutcome.Ended(PassEnd.End(result))
                    // Its tries are spent for this run: the rest of the queue goes on without it
                    if (waitsForBackOff(messageId, before, outcome.local)) {
                        run.deferred += messageId
                        run.retryAfterMs = maxOf(run.retryAfterMs ?: 0, result.afterMs)
                    }
                }
            }
        }
        if (TransferPhase.DOWNLOAD in phases) {
            downloadQueue(onPhase, run)?.let { return QueueOutcome.Ended(PassEnd.End(it)) }
        }
        val waitsForPreparation = pendingPreparation && run.waitForPreparation && TransferPhase.PREPARE !in phases && preparing(run)
        return if (waitsForPreparation) QueueOutcome.PreparationPending else QueueOutcome.Ended(PassEnd.Done)
    }

    /**
     * The messages one read of the queue gives [phases]: the ones being sent, and for the preparation alone the scheduled
     * ones, whose upload waits for the send that moves them.
     */
    private suspend fun queueOf(phases: Set<TransferPhase>, conversationId: String?): List<String> {
        val sending = store.get().queue(lane, conversationId)
        if (phases != setOf(TransferPhase.PREPARE)) return sending
        return sending + store.get().scheduledQueue(lane, conversationId)
    }

    /** A storage read of the queue; a failure is logged with its type only, so it shows in the log, and goes on to the job. */
    private suspend fun <T> loggedRead(read: suspend () -> T): T = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "Transfer queue read failed: ${e.javaClass.simpleName}")
        throw e
    }

    /**
     * The download phase: every `DOWNLOADING` item the
     * user tapped, oldest message first, each with a few tries inside the pass. An item nobody
     * tapped is the automatic downloads'. A settled item's tap is forgotten.
     *
     * @return how the pass ends, or null when it goes on
     */
    private suspend fun downloadQueue(onPhase: suspend (TransferPhase) -> Unit, run: Run): TransferPassResult? {
        for (item in downloads.get().downloading(lane)) {
            if (run.conversationId != null && item.conversationId != run.conversationId) continue
            if (item.id !in tapped || item.id in run.deferred) continue
            currentCoroutineContext().ensureActive()
            if (!session.checkSessionUsable()) return TransferPassResult.NoSession
            markRunning(item.messageId)
            onPhase(TransferPhase.DOWNLOAD)
            when (val result = downloadWithRetries(item.id)) {
                null -> Unit
                is TransferPassResult.Retry -> if (downloadWaitsForBackOff(item)) {
                    run.deferred += item.id
                    run.retryAfterMs = maxOf(run.retryAfterMs ?: 0, result.afterMs)
                }
                // As for a message: the link was woken, and the other accounts' downloads go on
                TransferPassResult.WaitForConnection -> if (lane == TransferLane.WHISTLE) {
                    run.deferred += item.id
                } else {
                    return result
                }
                else -> return result
            }
        }
        return null
    }

    /** Downloads [itemId] with a few tries: null once it is settled or stopped, otherwise how the pass ends. */
    private suspend fun downloadWithRetries(itemId: String): TransferPassResult? {
        var backOff = 0L
        for (tried in 1..MAX_ATTEMPTS) {
            val outcome = try {
                downloader.get().download(itemId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a message can name the file or the row
                Logger.e(TAG, "Download step failed: ${e.javaClass.simpleName}")
                DownloadOutcome.Retry(UNEXPECTED_RETRY_MS)
            }
            when (outcome) {
                is DownloadOutcome.Settled, DownloadOutcome.Stopped, DownloadOutcome.Gone -> {
                    tapped.remove(itemId)
                    failures.progressed(itemId)
                    return null
                }
                // A job never dials: the next connection or foregrounding resumes it
                DownloadOutcome.WaitForConnection -> return TransferPassResult.WaitForConnection
                is DownloadOutcome.Retry -> {
                    backOff = maxOf(outcome.afterMs, backOff * 2).coerceAtMost(MAX_BACK_OFF_MS)
                    if (tried == MAX_ATTEMPTS) break
                    sleep(backOff)
                }
            }
        }
        return TransferPassResult.Retry(backOff)
    }

    /**
     * The tries of [item], as the pass reached it, are spent. It waits for the job's back-off,
     * unless this was the [MAX_STALLED_PASSES]th pass in a row in which nothing more of it landed:
     * then it stops, `REMOTE` again, and a tap tries once more.
     *
     * @return true when it waits
     */
    private suspend fun downloadWaitsForBackOff(item: AttachmentEntity): Boolean {
        val now = downloads.get().item(item.id) ?: return false
        if (now.transferredBytes != item.transferredBytes) {
            failures.progressed(item.id)
            return true
        }
        // The network ran out, not the item: this pass is not one of the stalled
        if (!networkReady()) return true
        if (failures.stalled(item.id) < MAX_STALLED_PASSES) return true
        downloads.get().transition(item.id, listOf(TransferState.DOWNLOADING), TransferState.REMOTE)
        tapped.remove(item.id)
        failures.progressed(item.id)
        Logger.w(TAG, "Attachment download stopped: its tries were spent")
        return false
    }

    /** Records [messageId] as what the pass of this coroutine works on, for [cancelRunning]. */
    private suspend fun markRunning(messageId: String) {
        val body = currentCoroutineContext()[Job] ?: return
        running.keys.firstOrNull { it === body }?.let { running[it] = messageId }
    }

    private sealed interface MessageOutcome {
        data object Done : MessageOutcome
        data object PreparationPending : MessageOutcome

        /** [local] when the step that failed used no network, so the state of the network says nothing about it. */
        data class End(val result: TransferPassResult, val local: Boolean = false) : MessageOutcome
    }

    /** The work on one message, whose items were [before] as the pass reached it: its items in order, then its descriptor. */
    private suspend fun message(messageId: String, before: List<AttachmentEntity>, phases: Set<TransferPhase>, onPhase: suspend (TransferPhase) -> Unit, run: Run): MessageOutcome {
        val items = before.toMutableList()
        if (lane == TransferLane.WHISTLE) {
            // What the account was granted in a chat now on a mailbox is prepared again, by a pass that prepares; no other one sends it
            if (store.get().holdsAccountBlobs(messageId)) {
                if (TransferPhase.PREPARE !in phases) return MessageOutcome.PreparationPending
                store.get().encryptAccountBlobsAgain(messageId)
            }
            // Read anew: a preparing pass may have made such an item again since the queue was read, and the old row is not to be sent
            items.clear()
            items.addAll(store.get().items(messageId))
        }
        // A message with an item that left the pipeline (failed, or never one of ours) is not ours to send
        if (items.isEmpty() || items.any { it.transferState !in TransferStore.OUTGOING_STATES }) return MessageOutcome.Done

        if (TransferPhase.PREPARE in phases) {
            for (index in items.indices) {
                if (items[index].transferState != TransferState.PREPARING.name) continue
                onPhase(TransferPhase.PREPARE)
                val item = items[index]
                when (val step = withRetries(messageId) { attempt { prepareAttempt(item) } }) {
                    is Step.Done -> {
                        items[index] = step.item
                        prepared.update { it + 1 }
                    }
                    is Step.Stop -> return (step.outcome as? MessageOutcome.End)?.copy(local = true) ?: step.outcome
                }
            }
        }

        // The note to self of an account of one device is kept here, prepared and not sent: no grant, no upload, no descriptor
        if (store.get().staysLocal(messageId)) {
            if (items.any { it.transferState == TransferState.PREPARING.name }) return MessageOutcome.PreparationPending
            store.get().keepLocal(messageId)
            return MessageOutcome.Done
        }

        if (TransferPhase.UPLOAD !in phases) return MessageOutcome.Done

        // What is prepared uploads now, while the rest is still being prepared
        for (index in items.indices) {
            val state = items[index].transferState
            if (state != TransferState.ENCRYPTED.name && state != TransferState.UPLOADING.name) continue
            onPhase(TransferPhase.UPLOAD)
            var current = items[index]
            val step = withRetries(messageId, refresh = { store.get().item(current.id)?.also { current = it } != null }) { attempt { uploadAttempt(messageId, current, run) } }
            when (step) {
                is Step.Done -> items[index] = step.item
                is Step.Stop -> return step.outcome
            }
        }

        if (items.any { it.transferState == TransferState.PREPARING.name }) return MessageOutcome.PreparationPending
        if (items.all { it.transferState == TransferState.UPLOADED.name }) {
            // Sent only on an authenticated socket: a job never dials. A socket that is
            // reconnecting authenticates within the wait, as a text send's does. A whistle thread's
            // descriptor goes on the account's own link, which the send wakes and waits on no
            // socket of the main account: with the link down the message stays queued for it.
            if (lane == TransferLane.MAIN && !webSocketRepository.get().awaitConnected(AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS)) {
                return MessageOutcome.End(TransferPassResult.WaitForConnection)
            }
            // Asked again: the chat may have got its mailbox while this pass ran, and an object the account was granted is not named from it
            if (store.get().holdsAccountBlobs(messageId)) return MessageOutcome.Done
            onPhase(TransferPhase.UPLOAD)
            dispatch.get().dispatchUploaded(messageId)
            usedNetwork()
        }
        return MessageOutcome.Done
    }

    private suspend fun prepareAttempt(item: AttachmentEntity): Attempt = when (val outcome = preparer.get().prepare(item)) {
        is PrepareOutcome.Prepared -> Attempt.Success(outcome.item)
        is PrepareOutcome.Failed -> Attempt.Permanent(TransferFailure(outcome.reason, null))
        is PrepareOutcome.Retry -> Attempt.Transient(outcome.afterMs)
    }

    private suspend fun uploadAttempt(messageId: String, item: AttachmentEntity, run: Run): Attempt = when (val outcome = uploader.get().upload(item).also { usedNetwork() }) {
        is UploadOutcome.Uploaded -> Attempt.Success(outcome.item)
        is UploadOutcome.Failed -> Attempt.Permanent(TransferFailure(outcome.reason, outcome.retryAfterSeconds))
        is UploadOutcome.Retry -> Attempt.Transient(outcome.afterMs)
        UploadOutcome.WaitForConnection -> if (askedAgain(messageId, run)) {
            Attempt.Again
        } else {
            Attempt.Stop(MessageOutcome.End(TransferPassResult.WaitForConnection))
        }
        // Cancelled, deleted or failed meanwhile: nothing left to send for it
        UploadOutcome.Gone -> Attempt.Stop(MessageOutcome.Done)
    }

    /**
     * A grant request of [messageId] found no usable connection: whether to ask once more at once.
     * That is so the first time in [run], once the socket is authenticated, after waiting up to
     * [AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS] for it. The connection the answer names may
     * be the one that has just authenticated, which no event would announce again. The second
     * time, the pass ends, so a mediator that lacks `blob/1` on a connection is judged by its
     * connections, not by this loop.
     */
    private suspend fun askedAgain(messageId: String, run: Run): Boolean = lane == TransferLane.MAIN && run.askedAgain.add(messageId) && webSocketRepository.get().awaitConnected(AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS)

    /**
     * Runs one attempt of a step. Anything it throws that nobody expected, a bug or a storage
     * failure, is a transient failure of this message only, so the rest of the queue still goes.
     */
    private suspend fun attempt(block: suspend () -> Attempt): Attempt = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The type only: a message can name the file or the row
        Logger.e(TAG, "Transfer step failed: ${e.javaClass.simpleName}")
        Attempt.Transient(UNEXPECTED_RETRY_MS)
    }

    /**
     * [messageId] spent its tries in this pass. It waits for the job's back-off, unless this was
     * the [MAX_STALLED_PASSES]th pass in a row that stored nothing of it further along than
     * [before]: then it fails for good. A pass that found [networkReady] false is not counted, unless the step that failed
     * was [local].
     *
     * @return true when it waits; false when it failed
     */
    private suspend fun waitsForBackOff(messageId: String, before: List<AttachmentEntity>, local: Boolean): Boolean {
        if (progressOf(store.get().items(messageId)) != progressOf(before)) {
            failures.progressed(messageId)
            return true
        }
        // The network ran out, not the message: this pass is not one of the stalled
        if (!local && !networkReady()) return true
        if (failures.stalled(messageId) < MAX_STALLED_PASSES) return true
        fail(messageId, TransferFailure(SendFailure.RETRIES_SPENT, null))
        return false
    }

    /** How far along each item is stored: its step, and the bytes the host holds of it. */
    private fun progressOf(items: List<AttachmentEntity>) = items.map { Triple(it.id, it.transferState, it.transferredBytes) }

    private sealed interface Attempt {
        data class Success(val item: AttachmentEntity) : Attempt
        data class Permanent(val failure: TransferFailure) : Attempt
        data class Transient(val afterMs: Long) : Attempt
        data class Stop(val outcome: MessageOutcome) : Attempt

        /** Ask again at once: no wait, and the try still counts toward [MAX_ATTEMPTS]. */
        data object Again : Attempt
    }

    private sealed interface Step {
        data class Done(val item: AttachmentEntity) : Step
        data class Stop(val outcome: MessageOutcome) : Step
    }

    /**
     * Runs [attempt] until it succeeds, stops, or fails for good, which fails [messageId]. A
     * transient failure waits the time it names, or a back-off that doubles from it, and tries again,
     * at most [MAX_ATTEMPTS] times in one pass; then the message waits for the job's own back-off.
     * [refresh] reloads the row before another try, false when it is gone.
     */
    private suspend fun withRetries(messageId: String, refresh: suspend () -> Boolean = { true }, attempt: suspend () -> Attempt): Step {
        var backOff = 0L
        for (tried in 1..MAX_ATTEMPTS) {
            when (val result = attempt()) {
                is Attempt.Success -> return Step.Done(result.item)
                is Attempt.Stop -> return Step.Stop(result.outcome)
                Attempt.Again -> if (!refresh()) return Step.Stop(MessageOutcome.Done)
                is Attempt.Permanent -> {
                    fail(messageId, result.failure)
                    return Step.Stop(MessageOutcome.Done)
                }
                is Attempt.Transient -> {
                    backOff = maxOf(result.afterMs, backOff * 2).coerceAtMost(MAX_BACK_OFF_MS)
                    if (tried == MAX_ATTEMPTS) break
                    sleep(backOff)
                    if (!refresh()) return Step.Stop(MessageOutcome.Done)
                }
            }
        }
        return Step.Stop(MessageOutcome.End(TransferPassResult.Retry(backOff)))
    }

    /** A permanent failure of [messageId]: the message and its items fail by compare-and-set. */
    private suspend fun fail(messageId: String, failure: TransferFailure) {
        if (store.get().failMessage(messageId)) {
            failures.record(messageId, failure)
            // The reason only: ids and sizes are the metadata this app keeps out of logs
            Logger.w(TAG, "Attachment message failed: ${failure.reason}")
        }
    }

    internal companion object {
        private const val TAG = "TransferRunner"

        /** Tries of one step, or of one download, within one pass; then the job's own back-off. */
        private const val MAX_ATTEMPTS = 5

        /** Passes in a row that may spend a message's tries with nothing of it stored further along, before it fails. */
        const val MAX_STALLED_PASSES = 5

        /** The wait before trying a step again that threw what nobody expected. */
        private const val UNEXPECTED_RETRY_MS = 1_000L

        /** The longest wait inside a pass; anything longer is the job's back-off. */
        private const val MAX_BACK_OFF_MS = 60_000L

        /** How long an upload pass waits for an item a preparation of this process is still on. */
        const val PREPARATION_WAIT_MS = 10L * 60 * 1000
    }
}

/** The runner of the whistle lane: the main runner's own code over the queue of [TransferLane.WHISTLE]. */
fun whistleLaneRunner(
    session: SessionUsableCheck,
    store: Lazy<TransferStore>,
    preparer: Lazy<ItemPreparer>,
    uploader: Lazy<ItemUploader>,
    dispatch: Lazy<AttachmentDispatch>,
    webSocketRepository: Lazy<WebSocketRepository>,
    downloads: Lazy<DownloadStore>,
    downloader: Lazy<ItemDownloader>,
    tapped: TappedDownloads,
    failures: TransferFailures,
    tor: TorController,
): TransferRunner = TransferRunner(
    session, store, preparer, uploader, dispatch, webSocketRepository, downloads, downloader, tapped, failures,
    sleep = { delay(it) },
    lane = TransferLane.WHISTLE,
    // A pass that spent its tries while Tor was not ready does not count among the stalled ones
    networkReady = { tor.status.value == TorStatus.Ready },
)
