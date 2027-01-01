package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.AttachmentSources
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.attachments.control.BlobControlResult
import com.nyx.nyxchat.data.attachments.control.BlobGrants
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.attachments.export.ExportSweeper
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.domain.attachment.model.OutboxReplay
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.domain.whistle.SentByItself
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The transfer layer (`docs/protocols/attachments.md`, "On the device"): it hands the queue to the transfer jobs
 * and to the automatic downloads, and follows the session, while they do the work ([TransferJob],
 * [TransferRunner], [AutoDownloads]).
 *
 * - **The note to self** is prepared and then kept, never uploaded: a preparation pass that has
 *   prepared every item of a note message moves it `SENT` and its items `AVAILABLE`
 *   ([TransferStore.keepLocal], [TransferRunner]); one whose items are encrypted already, a voice
 *   note, is kept as it is handed over ([enqueueSend]). It asks for no upload job, and its
 *   preparation pass needs no network ([TransferScheduler.scheduleLocal]).
 * - **A scheduled message** is prepared and kept, like the note to self: its pass needs no
 *   network ([TransferScheduler.scheduleLocal]), and its items stop at `ENCRYPTED`, with no grant
 *   and no upload, until the send at its time moves it to `SENDING`; then [resend]'s first
 *   incomplete step takes it on from there, and the upload follows as for any message.
 * - **Sending.** [enqueueSend] asks the scheduler for the preparation and the upload, while the app
 *   is visible, as the user sends; a pass of the same phase that runs already takes the message
 *   instead ([TransferRunner.offerWork]). The jobs carry no identifier: each pass reads its queue
 *   from SQLCipher. A preparation that ends hands what it prepared to the upload
 *   ([afterPreparation]): to the upload pass still running, or to a new upload job.
 * - **After the PIN.** A job the system started in a process with no session ended without doing
 *   anything; [rescheduleAfterPin] hands the platform what is left. A job that ended waiting for a
 *   socket or a foreground start ([rescheduleLater]) is rescheduled at the next authenticated
 *   connection or the next return to the foreground, while the session is usable. A watchdog
 *   covers what neither event follows (a connection that authenticated before the job armed the
 *   flag, a job the platform refused with the app and the socket both up): while the flag is armed
 *   and the app is visible, the socket authenticated and the session usable, it reschedules after
 *   5 s, then after twice as long each time the flag is armed again, up to 60 s. A real trigger
 *   (a connection, a foreground start), a send, a cancel and the PIN start it again at 5 s;
 *   [rescheduleLater] does not, so a pass that keeps ending waiting is retried ever more slowly.
 *   A job that ended asking the platform to retry it ([rescheduleOnNextEvent]) leaves the watchdog
 *   asleep: the platform's back-off is the delay, and a connection or a foreground start still
 *   reschedules it.
 *   In the background, with the socket down or with no usable session, it does nothing, and the
 *   lock and the logout clear it. Nothing here dials.
 * - **The stale sweep**, at [rescheduleAfterPin] once the session is usable: the
 *   attachment files no row references and no voice draft holds go, at the first PIN of the
 *   process and the first after each lock, and the `FAILED` messages whose blobs are past their
 *   replay window are marked expired before sending. `tmp/` is the start's and the lock's to empty.
 * - **The app lock**: [stopForLock] stops every pass in
 *   flight (a chunk in flight is aborted; the grant and the persisted offset resume it after the
 *   PIN), cancels the jobs, stops the preparation and the automatic downloads; [cleanUpAfterLock]
 *   empties `tmp/` and arms the next PIN's sweep, reading no row. A logout stops them the same
 *   way and empties `tmp/` and `cacheDir/export/` ([stopAtLogout]); the PIN empties
 *   `cacheDir/export/` as well ([rescheduleAfterPin]).
 * - **Outbox replays and resends**. [replayOf] tells the outbox what a replay needs: a
 *   job, scheduled only while the app is visible, for an item still to prepare or upload. [resend]
 *   takes each item back to its first incomplete step while every blob is within
 *   `uploaded_at + R − 1 day` by the local clock; past it, the message stays `FAILED`, its items
 *   expired before sending, and [resendAsNew] puts a new message in its place, its items
 *   encrypted again from this device's own copies under new keys and uploaded anew.
 * - **Cancel** ([cancel]) deletes the blobs the message uploaded, then its rows, then its files.
 *   It is the only early deletion of a blob in a direct or group conversation, for a
 *   message still `SENDING` or `FAILED`; a scheduled message has no blob to delete; a message sent or received keeps its blob on the mediator
 *   until it expires, whoever fetched it.
 * - **Receiving.** [onDescriptorStored] hands a stored descriptor's message to the automatic
 *   downloads, which only record it; a tap ([download]) goes to the download job, as an upload
 *   does. After the PIN both resume what the lock stopped. The control on the ring
 *   ([stopDownload]) ends a download, tapped or automatic, keeping what landed for a later tap.
 * - **Failures told** ([sendFailures]): the reasons [TransferFailures] records, as the bubbles say
 *   them, for the chat on screen.
 * - **A whistle source's fetched blobs** are deleted by [WhistleBlobDeletes], which
 *   the PIN wakes for what a lock or a process death left owed.
 *
 * Built after a PIN only: by the PIN's reschedule, a send, a resend, an outbox replay, a stored
 * descriptor, a tap, the lock's cleanup, or a job past its session check.
 */
@Singleton
class TransferManager internal constructor(
    private val scheduler: TransferScheduler,
    private val runner: Lazy<TransferRunner>,
    private val store: Lazy<TransferStore>,
    private val downloads: Lazy<DownloadStore>,
    private val autoDownloads: Lazy<AutoDownloads>,
    private val tapped: TappedDownloads,
    private val grants: Lazy<BlobGrants>,
    private val blobDeletes: Lazy<WhistleBlobDeletes>,
    private val files: AttachmentFileStore,
    private val exports: ExportSweeper,
    private val sources: AttachmentSources,
    private val failures: TransferFailures,
    private val session: SessionUsableCheck,
    triggers: Flow<Unit>,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val visible: () -> Boolean,
    private val connected: () -> Boolean,
    private val level: StateFlow<PrivacyLevel>,
    private val linkedDevice: suspend () -> Boolean,
    private val whistleTransfers: Lazy<WhistleTransferDriver> = Lazy { NoWhistleTransfers },
    private val whistleLanes: Lazy<WhistleBlobLanes> = Lazy { NoWhistleBlobLanes },
) : OutgoingTransfers {

    @Inject
    constructor(
        scheduler: TransferScheduler,
        runner: Lazy<TransferRunner>,
        store: Lazy<TransferStore>,
        downloads: Lazy<DownloadStore>,
        autoDownloads: Lazy<AutoDownloads>,
        tapped: TappedDownloads,
        grants: Lazy<BlobGrants>,
        blobDeletes: Lazy<WhistleBlobDeletes>,
        files: AttachmentFileStore,
        exports: ExportSweeper,
        sources: AttachmentSources,
        failures: TransferFailures,
        session: SessionUsableCheck,
        webSocketRepository: WebSocketRepository,
        visibility: AppVisibility,
        @WebSocketScope scope: CoroutineScope,
        whistleTransfers: Lazy<WhistleTransferDriver>,
        whistleLanes: Lazy<WhistleBlobLanes>,
        routes: MediatorRouteRepository,
        linked: LinkedAccount,
    ) : this(
        scheduler = scheduler,
        runner = runner,
        store = store,
        downloads = downloads,
        autoDownloads = autoDownloads,
        tapped = tapped,
        grants = grants,
        blobDeletes = blobDeletes,
        files = files,
        exports = exports,
        sources = sources,
        failures = failures,
        session = session,
        // Each new authenticated connection, and each return to the foreground
        triggers = merge(webSocketRepository.isConnected.drop(1).filter { it }.map { }, visibility.starts),
        scope = scope,
        // The local clock, as `uploaded_at` is
        clock = System::currentTimeMillis,
        visible = visibility::isVisible,
        connected = { webSocketRepository.isConnected.value },
        level = routes.privacyLevel,
        linkedDevice = linked::isLinkedDevice,
        whistleTransfers = whistleTransfers,
        whistleLanes = whistleLanes,
    )

    /** A job ended waiting for a socket or a foreground start, and nothing has rescheduled it since. */
    private val waiting = AtomicBoolean(false)

    /** Signalled each time [waiting] is armed, to wake the watchdog while it is idle; conflated, as one look at the flag is enough. */
    private val armed = Channel<Unit>(Channel.CONFLATED)

    /** Counts the events that start the watchdog's delay again at [WATCHDOG_INITIAL_MS]. */
    private val watchdogResets = MutableStateFlow(0)

    override val sendFailures: Flow<Map<String, AttachmentSendFailure>> = failures.recorded
        .map { recorded -> recorded.mapNotNull { (messageId, failure) -> told(failure.reason)?.let { messageId to it } }.toMap() }
        .distinctUntilChanged()

    init {
        scope.launch {
            triggers.collect {
                restartWatchdog()
                if (!session.checkSessionUsable()) return@collect
                // A chat a linked device at Maximum kept back is the main lane's once the main device names its DID, and nothing armed for it
                if (waiting.get() || (level.value.maxAnonymity && linkedDevice())) {
                    waiting.set(false)
                    handToPlatform()
                }
            }
        }
        // A lowered level gives back to the main lane what such a chat kept back, and no other event says so
        scope.launch {
            level.map { it.maxAnonymity }.distinctUntilChanged().drop(1).filter { !it }.collect {
                if (!session.checkSessionUsable()) return@collect
                restartWatchdog()
                autoDownloads.get().recheck()
                handToPlatform()
            }
        }
        scope.launch { watchdog() }
    }

    override fun holdSend(messageId: String) {
        store.get().hold(messageId)
    }

    override fun releaseSend(messageId: String) {
        store.get().release(messageId)
    }

    override suspend fun enqueueSend(messageId: String) {
        val inTurn = store.get().isHeld(messageId)
        releaseSend(messageId)
        failures.clear(messageId)
        restartWatchdog()
        // A voice note of the note to self is encrypted already: it is kept at once, with no job
        if (store.get().keepLocal(messageId)) return
        // Read before the queue is handed over: what follows may arm a timer
        val conversationId = store.get().message(messageId)?.conversationId
        reschedule()
        if (inTurn && conversationId != null) whistleTransfers.get().kickInTurn(conversationId) else kickWhistle(conversationId, asked = byHand())
    }

    /**
     * What an outbox replay of [messageId], a `FAILED` message, needs,
     * judged from its rows as a resend would take them back ([TransferStore.firstIncompleteStep]):
     * [OutboxReplay.SEND] for a text, or when every item is uploaded within its window;
     * [OutboxReplay.TRANSFER] when an item still has to be prepared or uploaded;
     * [OutboxReplay.EXPIRED] when a blob is past `uploaded_at + R − 1 day` by the local clock, or
     * was found so before, and then its items are marked expired before sending
     * ([TransferStore.markExpired]). Nothing else moves.
     */
    override suspend fun replayOf(messageId: String): OutboxReplay {
        val items = store.get().items(messageId)
        if (items.isEmpty()) return OutboxReplay.SEND
        if (isPastWindow(items)) {
            store.get().markExpired(messageId)
            return OutboxReplay.EXPIRED
        }
        val uploaded = items.all { item -> stepOf(item) == TransferState.UPLOADED } && !store.get().holdsAccountBlobs(messageId)
        return if (uploaded) OutboxReplay.SEND else OutboxReplay.TRANSFER
    }

    /** Whether every item of [messageId] is uploaded and inside its replay window; nothing is marked (see [OutgoingAttachments.descriptorReplayable]). */
    override suspend fun descriptorReplayable(messageId: String): Boolean {
        val items = store.get().items(messageId)
        return items.isNotEmpty() && !isPastWindow(items) && items.all { it.transferState == TransferState.UPLOADED.name }
    }

    /**
     * Resumes [messageId], which a resend has just claimed back from `FAILED` to `SENDING`, from its
     * first incomplete step. An item still to prepare or upload goes to a job,
     * which is scheduled only while the app is visible; in the background the next return to the
     * foreground schedules it.
     *
     * @return [ResendStep.DISPATCH] when every item is uploaded within its replay window, for the
     *   caller to send the descriptor now; [ResendStep.TRANSFER] once the items are handed to a
     *   job, or wait for the foreground; [ResendStep.EXPIRED] when a blob is past
     *   `uploaded_at + R − 1 day` by the local clock: the message is `FAILED` again, its
     *   items expired before sending ([TransferStore.failExpired])
     */
    override suspend fun resend(messageId: String): ResendStep {
        val before = store.get().items(messageId)
        if (isPastWindow(before)) {
            store.get().failExpired(messageId)
            return ResendStep.EXPIRED
        }

        failures.clear(messageId)
        val resumed = store.get().resumeItems(messageId)
        val items = if (store.get().encryptAccountBlobsAgain(messageId)) store.get().items(messageId) else resumed
        if (items.isNotEmpty() && items.all { it.transferState == TransferState.UPLOADED.name }) return ResendStep.DISPATCH
        if (!visible()) {
            Logger.i(TAG, "Resend's transfer waits for the foreground")
            arm()
            return ResendStep.TRANSFER
        }
        val conversationId = store.get().message(messageId)?.conversationId
        reschedule()
        kickWhistle(conversationId, asked = byHand())
        return ResendStep.TRANSFER
    }

    /**
     * Sends [messageId], a `FAILED` message past its replay window, again as a new message
     *: a new id, new items, and so a new upload under a new key. Its
     * items are marked expired before sending; then, in one transaction, the new message takes its
     * place and it goes, so a second resend of it finds nothing to send
     * ([TransferStore.replace]). Each new item is prepared again: an item that was
     * encrypted, as every uploaded one was, from this device's own copy of it, which
     * [ItemPreparer] encrypts again under a fresh key; one that never was, from its picked source
     * while this device still holds a grant on it. The new message goes to the preparation and the
     * upload, which are scheduled only while the app is visible; in the background the next return
     * to the foreground schedules them.
     *
     * @return the new message's id, or null, with nothing created, when [messageId] is gone, not
     *   `FAILED`, has no items, or is still within its window, or when an item has nothing left to
     *   be prepared from: the old message then stays `FAILED`, its items expired before sending,
     *   with "Source no longer available" recorded for it
     */
    override suspend fun resendAsNew(messageId: String): String? {
        val store = store.get()
        val failed = store.message(messageId)?.takeIf { it.status == MessageStatus.FAILED.name } ?: return null
        val items = store.items(messageId)
        if (items.isEmpty() || !isPastWindow(items)) return null

        store.markExpired(messageId)
        val preparedFrom = items.map { item ->
            val source = sourceOf(item)
            if (source == null) {
                failures.record(messageId, TransferFailure(SendFailure.SOURCE_GONE, null))
                return null
            }
            item to source
        }
        val replacement = store.replace(messageId, preparedFrom, timestamp = clock()) ?: return null
        files.deleteFiles(replacement.leftoverFiles)
        failures.clear(messageId)
        if (visible()) {
            reschedule()
            kickWhistle(failed.conversationId, asked = byHand())
        } else {
            Logger.i(TAG, "New message's transfer waits for the foreground")
            arm()
        }
        return replacement.messageId
    }

    /**
     * What the new item in place of [item] is prepared from: this device's own copy of
     * [item] when [item] was encrypted and the file is still there, or else its picked source
     * while this device holds a grant on it; null when neither is left.
     */
    private suspend fun sourceOf(item: AttachmentEntity): String? {
        val copy = item.localFile?.takeIf { item.blobKey != null && item.digest != null && item.paddedSize > 0 }
        if (copy != null) return copy.takeIf { files.exists(it) }
        // Or a copy it was given and was not yet encrypted from: a forwarded item, or one of a share
        return item.sourceUri?.takeIf { if (AttachmentFileStore.isLocalFileName(it)) files.exists(it) else sources.isGranted(it) }
    }

    /**
     * Cancels [messageId] before its descriptor left: a
     * pass working on it stops, each blob it uploaded is deleted on the mediator, then its rows go,
     * then its files, then the picked sources of the items not yet encrypted
     * ([AttachmentSources.releaseGrant]): a camera recording's raw file is deleted, a camera frame
     * dropped from memory and a kept grant given back, as encryption would have done. A blob
     * whose delete cannot be sent (no socket, a refusal) is left to expire after R; the rows go all
     * the same.
     */
    override suspend fun cancel(messageId: String): Boolean {
        val message = store.get().message(messageId) ?: return false
        if (message.status !in CANCELLABLE_STATUSES) return false
        // A message whose conversation is unknown has no lane to ask a grant of, and deletes nothing
        if (store.get().conversationTypeOf(messageId) == null) return false
        val lane = store.get().laneOf(messageId)

        runner.get().cancelRunning(messageId)
        whistleTransfers.get().cancelRunning(messageId)
        // A whistle thread's blob, and a mailbox chat's, is deleted on the account's own link, never the main socket
        val blobGrants = if (lane == TransferLane.WHISTLE) whistleLanes.get().laneOf(message.conversationId)?.grants else grants.get()
        for (blobId in store.get().deletableBlobs(messageId)) {
            val deleted = try {
                blobGrants?.delete(blobId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (!isDeleted(deleted)) Logger.w(TAG, "Blob of a cancelled message not deleted; it expires on its own")
        }
        val pickedSources = store.get().items(messageId).mapNotNull(TransferStore::pickedSourceOf)
        val localFiles = store.get().delete(messageId)
        files.deleteFiles(localFiles)
        pickedSources.forEach(sources::releaseGrant)
        failures.clear(messageId)
        restartWatchdog()
        // Another message may have waited behind the pass that stopped
        reschedule()
        kickWhistle(message.conversationId, asked = false)
        return true
    }

    /**
     * After a PIN, once the session is usable: `cacheDir/export/` is emptied once more (the attachments protocol; the
     * export provider empties it at the start of each process), then the stale sweep
     * ([sweepStale]), then what the lock stopped and the jobs a process with no session ended are
     * handed to the platform again, and the deletes of fetched whistle blobs are woken. With no
     * usable session it touches no file and no row.
     */
    override suspend fun rescheduleAfterPin() {
        if (!session.checkSessionUsable()) return
        restartWatchdog()
        exports.empty()
        sweepStale()
        handToPlatform()
        autoDownloads.get().resumeAfterPin()
        whistleTransfers.get().resume()
        blobDeletes.get().wake()
    }

    /** Hands the message to the automatic downloads, which only record it here. */
    override fun onDescriptorStored(messageId: String) {
        autoDownloads.get().enqueue(messageId)
    }

    /**
     * A tap: the item becomes `DOWNLOADING`, is the download
     * job's ([TappedDownloads]), and goes to the download pass running in this process, or to a new
     * download job. Outside visibility the platform refuses the job, and the next connection or
     * foregrounding asks again.
     */
    override suspend fun download(attachmentId: String): Boolean {
        if (!downloads.get().transition(attachmentId, DOWNLOADABLE_STATES, TransferState.DOWNLOADING)) return false
        tapped.add(attachmentId)
        val conversationId = downloads.get().item(attachmentId)?.conversationId
        rescheduleDownloads()
        conversationId?.let { whistleTransfers.get().kickDownload(it) }
        return true
    }

    /**
     * The control on the ring: the download of [attachmentId] ends where it is, with what
     * landed kept in its `.part` for a later tap, and the item is `REMOTE` again. A download the
     * user tapped is the download pass's: the pass working on its message stops, and the other
     * tapped items go to a new job. An automatic one is left to a tap from now on, so the policy
     * does not start it again ([AutoDownloads.leaveToTap]).
     */
    override suspend fun stopDownload(attachmentId: String): Boolean {
        val item = downloads.get().item(attachmentId)?.takeIf { it.transferState == TransferState.DOWNLOADING.name } ?: return false
        val wasTapped = attachmentId in tapped
        if (wasTapped) {
            runner.get().cancelRunning(item.messageId)
            whistleTransfers.get().cancelRunning(item.messageId)
        }
        autoDownloads.get().leaveToTap(attachmentId)
        // The row moves last among the stops, so a write of the download that is late finds it no longer its own
        if (!downloads.get().transition(attachmentId, listOf(TransferState.DOWNLOADING), TransferState.REMOTE)) return false
        tapped.remove(attachmentId)
        // The state only: never the item
        Logger.d(TAG, "Attachment download stopped by the user")
        if (wasTapped) {
            rescheduleDownloads()
            whistleTransfers.get().kickDownload(item.conversationId)
        }
        return true
    }

    /** The line the attachments protocol gives [reason], or null for one the user is not told beyond "Not sent". */
    private fun told(reason: SendFailure): AttachmentSendFailure? = when (reason) {
        SendFailure.SOURCE_GONE -> AttachmentSendFailure.SOURCE_GONE
        SendFailure.TOO_LARGE -> AttachmentSendFailure.TOO_LARGE
        SendFailure.TOO_LONG -> AttachmentSendFailure.TOO_LONG
        SendFailure.PREPARE_FAILED -> AttachmentSendFailure.PREPARE_FAILED
        SendFailure.ATTACHMENTS_UNAVAILABLE -> AttachmentSendFailure.SERVER_UNAVAILABLE
        SendFailure.DAILY_LIMIT -> AttachmentSendFailure.DAILY_LIMIT
        SendFailure.NOT_ACCEPTED -> AttachmentSendFailure.NOT_ACCEPTED
        SendFailure.REFUSED, SendFailure.UPLOAD_REFUSED, SendFailure.LOCAL_FILE, SendFailure.RETRIES_SPENT -> null
    }

    /** Fails [messageId] and its items in transfer, for a `PREPARING` item whose source grant is gone. */
    override suspend fun failForLostSource(messageId: String): Boolean {
        val failed = store.get().failMessage(messageId)
        if (failed) failures.record(messageId, TransferFailure(SendFailure.SOURCE_GONE, null))
        return failed
    }

    /**
     * A job ended waiting for a socket or a foreground start: the next connection or foregrounding
     * reschedules, or else the watchdog does, with the delay it had (it grows each time this is
     * called, until a real trigger, a send, a cancel or a PIN starts it again).
     */
    fun rescheduleLater() {
        arm()
    }

    /**
     * A job ended asking the platform to run it again after its back-off: the next connection or
     * foregrounding reschedules it at once, as for [rescheduleLater], but the watchdog stays asleep,
     * so that it does not replace the platform's back-off with a job that runs now.
     */
    fun rescheduleOnNextEvent() {
        waiting.set(true)
    }

    /** Arms [waiting] and wakes the watchdog. */
    private fun arm() {
        waiting.set(true)
        armed.trySend(Unit)
    }

    /** Starts the watchdog's delay again at [WATCHDOG_INITIAL_MS], also for one that is asleep. */
    private fun restartWatchdog() {
        watchdogResets.update { it + 1 }
    }

    /**
     * Reschedules what is left while nothing else would: [waiting] is armed, the app is visible,
     * the socket authenticated and the session usable. Idle until [arm] wakes it; each look sleeps
     * the delay first, 5 s, then twice the last, up to 60 s, and one that finds a condition
     * missing goes idle again: the event that makes it true (a connection, a foreground start, the
     * PIN) reschedules by itself. It clears [waiting] before it hands the queue over, so it runs
     * again only for a pass that ends waiting again, and never to look at the queue on its own.
     */
    private suspend fun watchdog() {
        var delayMs = WATCHDOG_INITIAL_MS
        var seenResets = watchdogResets.value
        while (true) {
            armed.receive()
            while (waiting.get()) {
                if (watchdogResets.value != seenResets) {
                    seenResets = watchdogResets.value
                    delayMs = WATCHDOG_INITIAL_MS
                }
                // A restart, or a lock, cuts the sleep short and goes round again
                if (withTimeoutOrNull(delayMs) { watchdogResets.first { it != seenResets } } != null) continue
                if (!waiting.get() || !visible() || !connected() || !session.checkSessionUsable()) break
                delayMs = (delayMs * 2).coerceAtMost(WATCHDOG_MAX_MS)
                Logger.d(TAG, "Transfer wait over without an event; rescheduling")
                waiting.set(false)
                scope.launch {
                    try {
                        handToPlatform()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The type only; armed again, so the next look tries once more
                        Logger.e(TAG, "Watchdog reschedule failed: ${e.javaClass.simpleName}")
                        arm()
                    }
                }
            }
        }
    }

    /** What [waiting] stands for: the upload and preparation, then the tapped downloads, handed to the platform. */
    private suspend fun handToPlatform() {
        reschedule()
        rescheduleDownloads()
    }

    /**
     * A pass that only prepared ended ([PrepareService]): what it prepared goes on to the
     * upload. The upload pass still running takes it; when none runs, as when
     * it stopped waiting for a long preparation, a new upload job is scheduled, or, outside
     * visibility, the next connection or foregrounding schedules it.
     */
    suspend fun afterPreparation() {
        if (!session.checkSessionUsable()) return
        val work = store.get().unfinished() ?: return
        if (!work.uploadable || runner.get().offerWork(TransferPhase.UPLOAD)) return
        schedule(preparation = false, upload = true, work)
    }

    /**
     * The app lock's part that cannot wait: every pass in flight stops, every job is cancelled, the
     * preparation stops, and so do the automatic downloads. The whistle lane stops and its blob lanes
     * forget their accounts ([WhistleBlobLanes.clear]). A logout does the same ([stopAtLogout]).
     */
    fun stopForLock() {
        runner.get().cancelRunning()
        whistleTransfers.get().stop()
        // The whistle accounts the lanes remember are not kept past the lock or a logout
        whistleLanes.get().clear()
        scheduler.cancelAll()
        runner.get().forgetPreparations()
        autoDownloads.get().stop()
        waiting.set(false)
        restartWatchdog()
    }

    /**
     * The app lock's part that runs alongside the close: `tmp/` is emptied, and the next PIN's
     * stale sweep is armed ([AttachmentFileStore.armNextSweep]). Neither reads a row: the session
     * is no longer usable here. With the transfers and the preparations stopped and the voice
     * drafts discarded ([TransferLockCleanup]), whatever file no row names by now is an orphan, and
     * [rescheduleAfterPin] deletes it and marks the messages past their window once the session is
     * usable again.
     */
    suspend fun cleanUpAfterLock() {
        files.emptyTmp()
        files.armNextSweep()
    }

    /** A logout stops the transfers as the app lock does ([stopForLock]), and empties `tmp/` and `cacheDir/export/`. */
    override suspend fun stopAtLogout() {
        stopForLock()
        exports.empty()
        files.emptyTmp()
    }

    /**
     * The stale sweep: the attachment files no row references and no voice draft
     * holds go ([AttachmentFileStore.sweepOrphanedFiles], at the first PIN of the process and the
     * first after each lock); then every `FAILED` message whose blob is past
     * `uploaded_at + R − 1 day` by the local clock is marked expired before sending. A received
     * item being downloaded, and every message still sending, are left to their own paths. A
     * failure of either step is logged by its type and stops neither the other nor the caller.
     */
    private suspend fun sweepStale() {
        try {
            val deleted = files.sweepOrphanedFiles()
            // A count only: file names are local ids, and nothing else is worth a log line
            if (deleted > 0) Logger.w(TAG, "Deleted $deleted orphaned attachment file(s)")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser
            Logger.e(TAG, "Attachment file sweep failed: ${e.javaClass.simpleName}")
        }
        try {
            val marked = store.get().markExpiredUploadedBefore(clock() - AppConstants.Attachments.REPLAY_WINDOW_MS)
            if (marked > 0) Logger.i(TAG, "Marked $marked message(s) expired before sending")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Marking expired attachment messages failed: ${e.javaClass.simpleName}")
        }
    }

    /** Whether a blob of [items] is past `uploaded_at + R − 1 day` by the local clock, or was found so before. */
    private fun isPastWindow(items: List<AttachmentEntity>): Boolean {
        val now = clock()
        return items.any { item ->
            item.transferState == TransferState.EXPIRED_BEFORE_SENDING.name ||
                (item.blobId != null && item.uploadedAt != null && now >= item.uploadedAt + AppConstants.Attachments.REPLAY_WINDOW_MS)
        }
    }

    /** The step [item] is at, or, `FAILED`, the one a resend would take it back to. */
    private fun stepOf(item: AttachmentEntity): TransferState? = if (item.transferState == TransferState.FAILED.name) {
        TransferStore.firstIncompleteStep(item)
    } else {
        TransferState.entries.firstOrNull { it.name == item.transferState }
    }

    /**
     * Hands the platform what the queue holds: the preparation when an item waits for it, and the
     * upload. A pass of the same phase running in this process takes it instead of a new job. The
     * note to self never uploads and needs no network: it gets a pass of its own, [scheduleLocal],
     * and asks for no upload job.
     */
    private suspend fun reschedule() {
        val work = store.get().unfinished() ?: return
        val runner = runner.get()
        // The note to self and a scheduled message are prepared on this device and need no network
        val local = work.notes || work.scheduled
        val taken = (work.preparing || local) && runner.offerWork(TransferPhase.PREPARE)
        val preparation = work.preparing && !taken
        val upload = work.sends && !runner.offerWork(TransferPhase.UPLOAD)
        if (preparation || upload) schedule(preparation, upload, work)
        if (local && !taken) scheduleLocal()
    }

    /**
     * Hands the platform the downloads the user tapped and that are not finished: to a download
     * pass running in this process, or to a new download job.
     */
    private suspend fun rescheduleDownloads() {
        val items = downloads.get().downloading().filter { it.id in tapped }
        if (items.isEmpty() || runner.get().offerWork(TransferPhase.DOWNLOAD)) return
        val bytes = items.sumOf { item -> (NyxBlob.ciphertextSize(item.paddedSize) - item.transferredBytes).coerceAtLeast(0) }
        when (scheduler.scheduleDownload(bytes)) {
            ScheduleResult.SCHEDULED -> Unit
            ScheduleResult.NOT_ALLOWED -> {
                Logger.i(TAG, "Download job not allowed now; waiting for the foreground")
                arm()
            }
        }
    }

    /**
     * Whether what runs is the person's own act in one chat: not a replay, which a link that came up or the app itself
     * started ([SentByItself]).
     */
    private suspend fun byHand(): Boolean = MailboxReach.current() == null && currentCoroutineContext()[SentByItself] == null

    /**
     * A whistle thread's and a mailbox chat's items run in the foreground only, on their own lane: no job, no scheduler
     * call. Named by the chat, so that nothing done in one chat wakes another's link. [asked] when the person did it.
     */
    private fun kickWhistle(conversationId: String?, asked: Boolean = true) {
        if (conversationId != null) whistleTransfers.get().kick(conversationId, asked)
    }

    /** Asks the scheduler for [preparation] and [upload]; refused, the next connection or foregrounding asks again. */
    private fun schedule(preparation: Boolean, upload: Boolean, work: TransferStore.UnfinishedWork) {
        val runner = runner.get()
        if (preparation) runner.expectPreparation()
        when (scheduler.schedule(prepare = preparation, upload = upload, estimatedUploadBytes = work.uploadBytes)) {
            ScheduleResult.SCHEDULED -> Unit
            ScheduleResult.NOT_ALLOWED -> {
                if (preparation) runner.preparationNotStarted()
                Logger.i(TAG, "Transfer job not allowed now; waiting for the foreground")
                arm()
            }
        }
    }

    /** Asks the scheduler for the pass that prepares and keeps the note to self; refused, the next connection or foregrounding asks again. */
    private fun scheduleLocal() {
        val runner = runner.get()
        runner.expectPreparation()
        when (scheduler.scheduleLocal()) {
            ScheduleResult.SCHEDULED -> Unit
            ScheduleResult.NOT_ALLOWED -> {
                runner.preparationNotStarted()
                Logger.i(TAG, "Local transfer job not allowed now; waiting for the foreground")
                arm()
            }
        }
    }

    /** Whether the blob is gone from the mediator: deleted now, or `gone` already. */
    private fun isDeleted(result: BlobControlResult<Unit>?): Boolean = when (result) {
        is BlobControlResult.Success -> true
        is BlobControlResult.Failed -> (result.failure as? BlobControlFailure.Refused)?.code == NackCode.GONE
        null -> false
    }

    private companion object {
        const val TAG = "TransferManager"

        /** The watchdog's first delay, and where it starts again after a real trigger, a send, a cancel or a PIN. */
        const val WATCHDOG_INITIAL_MS = 5_000L

        /** The longest the watchdog's delay grows to. */
        const val WATCHDOG_MAX_MS = 60_000L

        /** The statuses a message can be cancelled in: on its way, failed, or scheduled and not yet sent. */
        val CANCELLABLE_STATUSES = listOf(MessageStatus.SENDING.name, MessageStatus.FAILED.name, MessageStatus.SCHEDULED.name)

        /** The states of a received item a tap can download: not yet, or not finished. */
        val DOWNLOADABLE_STATES = listOf(TransferState.REMOTE, TransferState.DOWNLOADING)
    }
}
