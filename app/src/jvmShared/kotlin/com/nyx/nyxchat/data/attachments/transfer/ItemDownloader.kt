package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.attachments.control.BlobControlResult
import com.nyx.nyxchat.data.attachments.control.BlobDownloadGrant
import com.nyx.nyxchat.data.attachments.control.BlobGrants
import com.nyx.nyxchat.data.attachments.control.BlobRetry
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.BlobFormatException
import com.nyx.nyxchat.data.attachments.crypto.BlobRandomAccess
import com.nyx.nyxchat.data.attachments.crypto.BlobVerifier
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.security.MonotonicClock
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The download of one received item (`docs/protocols/attachments.md`, "On the device"), for the download job's pass (an item
 * the user tapped) and for the automatic downloads.
 *
 * - **What is never asked for**. An item whose blob this device
 *   already found `EXPIRED` under another row, or `CORRUPT` under a row with the same descriptor
 *   values, takes that state with no grant ([DownloadStore.heldCopy]). One whose blob is
 *   `AVAILABLE` under another row gets a copy of that file, checked under its own descriptor: the
 *   same blob id with another key or digest is `CORRUPT`. Each row keeps a file of its own, so
 *   deleting one message never takes another's.
 * - **The grant**. Asked for over `[relay]`, for the descriptor's `ct_size`, on the
 *   connection that is open: the request never dials. `gone` makes the item `EXPIRED`; nothing is reported to
 *   the sender. A missing `blob/1`, on this connection or for good, waits for the next connection:
 *   a receiver has no `FAILED`. Any other refusal is sorted by [BlobControlFailure.retry], and one
 *   for good leaves the item `REMOTE` again, for a tap to try once more.
 * - **Grants kept**. The mediator grants an account at most 16 downloads of one blob over
 *   the blob's lifetime, and charges `ct_size` to the day's download bytes for each, so an item's
 *   grant is kept in memory and used again by its next attempt while it lasts: a relay token
 *   until [GRANT_REUSE_MARGIN_MS] before its `valid_for` ends, as long as what the host served
 *   under it and the rest of the object stay within `ct_size` + 8 MiB. A host that refuses it drops it. One run of an item asks for at
 *   most [GRANT_BUDGET] grants: then it stops, `REMOTE` again, and a tap starts a new run.
 * - **The GET**. From the start, or with `Range` from the end of the `.part` an earlier
 *   attempt stored, appending to it. A host that refuses the grant it has (`401`, `403`, `404`,
 *   `410`) gets a fresh one at once, a few times.
 * - **The checks**, made by [BlobVerifier] as the bytes land: what the `.part` holds is
 *   checked again first; then each piece from the network before it is written, the header as soon
 *   as it is there, each chunk under its expected final flag as its last byte lands, and the
 *   transfer aborted the moment it would pass `ct_size`. The host's whole answer ending short of it
 *   is a truncated object. At the end, the digest and the padding; then the `.part`, synced to the
 *   device and exactly `ct_size` long, is renamed to the item's file, its first bytes are sniffed
 *   for `sniffed_type` and the row becomes `AVAILABLE`.
 *   Any check that fails makes the item `CORRUPT` and deletes its file.
 * - **What the `.part` holds** is always a prefix of what the checks took, in order: a write that
 *   fails ends the writing of that GET there, and what it held in its buffer is never written
 *   again. Each GET ends by flushing its writes; one that cannot, or a file whose length is not what
 *   was checked, ends the attempt, and the next one checks the file again and resumes from its end.
 *   The device, not the object: never `CORRUPT`.
 * - **The file** is named in the row before it is written, by a random local id.
 * - **What it writes** goes by compare-and-set from `DOWNLOADING` ([DownloadStore.update]): a row
 *   deleted meanwhile is [DownloadOutcome.Gone], with its files deleted.
 * - **The session** is checked before anything, before the grant and before each GET: once
 *   it is not usable the download stops by a [CancellationException], with what landed kept for
 *   the resume after the next PIN.
 *
 * One download per item at a time: a second call for an item already downloading waits for the
 * first and then finds it settled. Each call is one attempt; the back-off between attempts is its
 * caller's. No blob id, URL, handle, token, key or digest reaches a log: only codes and types do.
 */
@Singleton
class ItemDownloader internal constructor(
    private val store: DownloadStore,
    private val grants: BlobGrants,
    private val downloads: BlobDownloads,
    private val files: AttachmentFileStore,
    private val session: SessionUsableCheck,
    private val ioDispatcher: CoroutineDispatcher,
    private val openPart: (File, Boolean) -> FileOutputStream = ::FileOutputStream,
    private val clock: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
    private val cipher: BlobCipher = BlobCipher(),
    private val whistleLanes: WhistleBlobLanes = NoWhistleBlobLanes,
) {
    @Inject
    constructor(
        store: DownloadStore,
        grants: BlobGrants,
        downloads: BlobDownloads,
        files: AttachmentFileStore,
        session: SessionUsableCheck,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        cipher: BlobCipher,
        whistleLanes: WhistleBlobLanes,
        monotonicClock: MonotonicClock,
    ) : this(
        store = store,
        grants = grants,
        downloads = downloads,
        files = files,
        session = session,
        ioDispatcher = ioDispatcher,
        openPart = ::FileOutputStream,
        // A grant's validity runs from when it came, whatever the wall clock does meanwhile
        clock = monotonicClock::elapsedRealtimeMs,
        cipher = cipher,
        whistleLanes = whistleLanes,
    )

    private val locks = ItemLocks()

    /** The grant each item was last given, kept for its next GET while it lasts; by item id. */
    private val heldGrants = ConcurrentHashMap<String, HeldGrant>()

    /** The grants each item asked for in its current run; by item id. */
    private val grantsAsked = ConcurrentHashMap<String, Int>()

    /** Downloads [itemId], a `DOWNLOADING` row. */
    suspend fun download(itemId: String): DownloadOutcome = locks.withLock(itemId) { downloadLocked(itemId) }

    private suspend fun downloadLocked(itemId: String): DownloadOutcome {
        ensureSession()
        val item = store.item(itemId)?.takeIf { it.transferState == TransferState.DOWNLOADING.name } ?: return DownloadOutcome.Gone
        val origin = store.origin(item.messageId) ?: return DownloadOutcome.Gone
        // A whistle thread's blob and a mailbox chat's are fetched by their own lane, over the account's own link and Tor, never the main account's
        val lane = whistleLanes.laneOf(item.conversationId)?.let { DownloadLane(it.grants, it.downloads) } ?: if (origin.conversationType == ConversationType.WHISTLE) {
            Logger.w(TAG, "Item's whistle thread has no blob lane; not downloaded")
            return stop(item)
        } else {
            DownloadLane(grants, downloads)
        }
        if (item.blobId == null || item.blobKey == null || item.digest == null) return settle(item, TransferState.CORRUPT)

        val held = store.heldCopy(item)
        if (held != null && held.transferState != TransferState.AVAILABLE.name) {
            return settle(item, TransferState.valueOf(held.transferState))
        }
        val named = named(item) ?: return DownloadOutcome.Gone
        val heldFile = held?.localFile?.let(files::fileFor)
        if (heldFile != null && withContext(ioDispatcher) { heldFile.isFile }) return copy(named, heldFile)
        return fetch(lane, named)
    }

    /** [item] with a file named in its row, which it gets now if it has none; null when its row is gone. */
    private suspend fun named(item: AttachmentEntity): AttachmentEntity? {
        if (item.localFile != null) return item
        val named = item.copy(localFile = files.newLocalFileName())
        return named.takeIf { store.update(it, from = TransferState.DOWNLOADING) }
    }

    /** Makes [item] a checked copy of [source], the file of another row of the same blob. */
    private suspend fun copy(item: AttachmentEntity, source: File): DownloadOutcome {
        val verifier = verifierFor(item) ?: return settle(item, TransferState.CORRUPT)
        val part = files.partialFileFor(item.localFile!!)
        try {
            withContext(ioDispatcher) {
                files.fileFor(item.localFile).delete()
                part.parentFile?.mkdirs()
                source.inputStream().use { input ->
                    VerifyingSink(verifier, openPart(part, false)).use { sink ->
                        input.copyTo(sink, COPY_BUFFER_BYTES)
                        if (!sink.flushToFile()) throw IOException("The copy did not reach its file")
                    }
                }
            }
            verifier.finish()
        } catch (e: VerificationFailedException) {
            return settle(item, TransferState.CORRUPT)
        } catch (e: BlobFormatException) {
            return settle(item, TransferState.CORRUPT)
        } catch (e: IOException) {
            // The device, not the object: try again later. The type only.
            Logger.w(TAG, "Copying a held attachment failed: ${e.javaClass.simpleName}")
            return DownloadOutcome.Retry(RETRY_AFTER_MS)
        }
        return complete(item, part)
    }

    /** Fetches [item]'s object from the host, from what its `.part` already holds. */
    private suspend fun fetch(lane: DownloadLane, item: AttachmentEntity): DownloadOutcome {
        val blobId = item.blobId!!
        val ciphertextSize = NyxBlob.ciphertextSize(item.paddedSize)
        val part = files.partialFileFor(item.localFile!!)
        val verifier = verifierFor(item) ?: return settle(item, TransferState.CORRUPT)
        try {
            withContext(ioDispatcher) { resumeFrom(item, part, verifier) }
        } catch (e: BlobFormatException) {
            return settle(item, TransferState.CORRUPT)
        } catch (e: IOException) {
            Logger.w(TAG, "Reading a partial download failed: ${e.javaClass.simpleName}")
            return DownloadOutcome.Retry(RETRY_AFTER_MS)
        }

        var current = item
        var grantsLeft = MAX_GRANTS
        grants@ while (verifier.received < ciphertextSize) {
            ensureSession()
            val held = reusableGrant(item.id, ciphertextSize - verifier.received) ?: run {
                if (grantsLeft-- == 0) return DownloadOutcome.Retry(RETRY_AFTER_MS)
                if (!takeFromBudget(item.id)) {
                    Logger.w(TAG, "Download stopped: its grants were spent")
                    return stop(current)
                }
                when (val result = lane.grants.requestDownload(blobId, ciphertextSize, TRANSPORTS)) {
                    is BlobControlResult.Success -> HeldGrant(result.value, clock()).also { heldGrants[item.id] = it }
                    is BlobControlResult.Failed -> {
                        // Never written: the mediator counted no grant, and neither does the run
                        if (result.failure is BlobControlFailure.NotSent) giveBack(item.id)
                        return refused(current, result.failure)
                    }
                }
            }
            var gets = 0
            while (verifier.received < ciphertextSize) {
                ensureSession()
                if (gets++ == MAX_GETS_PER_GRANT) return DownloadOutcome.Retry(RETRY_AFTER_MS)
                val offset = verifier.received
                val sink = withContext(ioDispatcher) {
                    part.parentFile?.mkdirs()
                    VerifyingSink(verifier, openPart(part, true))
                }
                var answered = false
                val result = try {
                    lane.downloads.get(held.grant.target, blobId, ciphertextSize, offset, sink).also { answered = true }
                } finally {
                    // Cancelled, or what nobody expected: what landed goes to the part as far as it can, for the next attempt to check
                    if (!answered) withContext(NonCancellable + ioDispatcher) { sink.closeQuietly() }
                }
                held.served += verifier.received - offset
                if (sink.failure != null) {
                    withContext(NonCancellable + ioDispatcher) { sink.closeQuietly() }
                    return settle(current, TransferState.CORRUPT)
                }
                // Every byte checked is in the part, or this attempt ends and the next one goes by the file;
                // a cancel that comes now still closes the file
                if (!withContext(NonCancellable + ioDispatcher) { sink.flushToFile() && part.length() == verifier.received }) {
                    Logger.w(TAG, "A download's part does not hold what landed")
                    return DownloadOutcome.Retry(RETRY_AFTER_MS)
                }
                current = progressed(current, verifier.received) ?: return gone(current)
                when (result) {
                    is BlobGetResult.Received -> {
                        // The host's whole answer ended short of the object, or it ended a range with nothing
                        val endedShort = offset == 0L || result.bytes == 0L
                        if (verifier.received < ciphertextSize && endedShort) return settle(current, TransferState.CORRUPT)
                    }
                    is BlobGetResult.Failed -> when (afterFailedGet(result.failure)) {
                        GetFailure.NEW_GRANT -> {
                            heldGrants.remove(item.id, held)
                            continue@grants
                        }
                        GetFailure.CORRUPT -> return settle(current, TransferState.CORRUPT)
                        GetFailure.STOPPED -> return stop(current)
                        GetFailure.RETRY -> return DownloadOutcome.Retry(retryAfterMs((result.failure as? BlobHttpFailure.Status)?.retryAfterSeconds))
                    }
                }
            }
        }

        try {
            verifier.finish()
        } catch (e: BlobFormatException) {
            return settle(current, TransferState.CORRUPT)
        }
        return complete(current, part)
    }

    /**
     * Feeds [verifier] what [part] holds. A finished file whose row write never landed, with no
     * part beside it, becomes the part again and is checked like one.
     */
    private fun resumeFrom(item: AttachmentEntity, part: File, verifier: BlobVerifier) {
        val finished = files.fileFor(item.localFile!!)
        if (finished.exists()) {
            if (part.exists()) finished.delete() else finished.renameTo(part)
        }
        if (!part.isFile) return
        part.inputStream().use { input ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                verifier.update(buffer, 0, read)
            }
        }
    }

    /**
     * Renames [part], once it is on the device and exactly the object's length, to [item]'s file,
     * sniffs the object's first bytes, and stores the item `AVAILABLE`. A part that is not, or a
     * sync or a rename that fails, leaves it to the next attempt, which checks the part again.
     */
    private suspend fun complete(item: AttachmentEntity, part: File): DownloadOutcome {
        val finished = files.fileFor(item.localFile!!)
        val ciphertextSize = NyxBlob.ciphertextSize(item.paddedSize)
        val renamed = withContext(ioDispatcher) {
            try {
                // The bytes reach the device before a name or a row says they are there
                openPart(part, true).use { it.fd.sync() }
                part.length() == ciphertextSize && part.renameTo(finished)
            } catch (e: IOException) {
                Logger.w(TAG, "Storing a download failed: ${e.javaClass.simpleName}")
                false
            }
        }
        if (!renamed) return DownloadOutcome.Retry(RETRY_AFTER_MS)
        val sniffed = withContext(ioDispatcher) { sniff(finished, item) }
        val available = item.copy(transferState = TransferState.AVAILABLE.name, transferredBytes = ciphertextSize, sniffedType = sniffed ?: item.sniffedType)
        if (!store.update(available, from = TransferState.DOWNLOADING)) return gone(item)
        forget(item.id)
        return DownloadOutcome.Settled(TransferState.AVAILABLE)
    }

    /**
     * What the object's first bytes are, from its first chunk once the whole object is
     * verified, so the bubble can hold them against the claimed type. The sniffer reads headers
     * only and decodes nothing, so this is safe on peer bytes in this process. Null, leaving the
     * column as it was, when the chunk does not open or the file cannot be read, which the next
     * open of the item reports on its own.
     */
    private fun sniff(file: File, item: AttachmentEntity): String? {
        if (item.size == 0L) return SniffedType.UNKNOWN.mediaType
        return try {
            FileInputStream(file).use { stream ->
                val head = cipher.openChunkReader(BlobRandomAccess.of(stream.channel), item.blobKey!!, item.size, item.paddedSize).readChunk(0)
                try {
                    MediaSniffer.sniff(head).mediaType
                } finally {
                    head.fill(0)
                }
            }
        } catch (e: BlobFormatException) {
            null
        } catch (e: IOException) {
            null
        }
    }

    /**
     * Ends [item] in [state] for good, with its files deleted first, so a row that does not hold a
     * verified object never names one.
     */
    private suspend fun settle(item: AttachmentEntity, state: TransferState): DownloadOutcome {
        forget(item.id)
        deleteFiles(item)
        val settled = item.copy(transferState = state.name, localFile = null, transferredBytes = 0)
        if (!store.update(settled, from = TransferState.DOWNLOADING)) return DownloadOutcome.Gone
        // The state only: never the blob or the item
        Logger.d(TAG, "Attachment download ended $state")
        return DownloadOutcome.Settled(state)
    }

    /** Leaves [item] `REMOTE` again after a refusal for good, with what landed kept for a later tap. */
    private suspend fun stop(item: AttachmentEntity): DownloadOutcome {
        forget(item.id)
        if (!store.update(item.copy(transferState = TransferState.REMOTE.name), from = TransferState.DOWNLOADING)) return gone(item)
        return DownloadOutcome.Stopped
    }

    /** The row is gone, or no longer this download's: its files go when the row did. */
    private suspend fun gone(item: AttachmentEntity): DownloadOutcome {
        forget(item.id)
        if (store.item(item.id) == null) deleteFiles(item)
        return DownloadOutcome.Gone
    }

    /** Stores how much of the object has landed; null when the row is gone or no longer this download's. */
    private suspend fun progressed(item: AttachmentEntity, received: Long): AttachmentEntity? {
        if (received == item.transferredBytes) return item.takeIf { store.item(it.id)?.transferState == TransferState.DOWNLOADING.name }
        val next = item.copy(transferredBytes = received)
        return next.takeIf { store.update(it, from = TransferState.DOWNLOADING) }
    }

    private suspend fun deleteFiles(item: AttachmentEntity) {
        val name = item.localFile ?: return
        withContext(ioDispatcher) {
            files.fileFor(name).delete()
            files.partialFileFor(name).delete()
        }
    }

    /**
     * [itemId]'s kept grant, when it still covers a GET of the [remaining] bytes now: a relay
     * token that is still valid and whose bytes allowance
     * (`ct_size` + 8 MiB) holds them. One that does not is dropped.
     */
    private fun reusableGrant(itemId: String, remaining: Long): HeldGrant? {
        val held = heldGrants[itemId] ?: return null
        val age = clock() - held.issuedAt
        val inTime = age >= 0 && age < held.grant.validForSeconds * 1_000 - GRANT_REUSE_MARGIN_MS
        val inAllowance = held.served + remaining <= held.grant.ciphertextSize + RELAY_ALLOWANCE_SLACK_BYTES
        if (inTime && inAllowance) return held
        heldGrants.remove(itemId, held)
        return null
    }

    /** Counts a grant [itemId] is about to ask for; false, counting nothing, once its run spent [GRANT_BUDGET]. */
    private fun takeFromBudget(itemId: String): Boolean {
        var taken = false
        grantsAsked.compute(itemId) { _, asked ->
            val count = asked ?: 0
            taken = count < GRANT_BUDGET
            if (taken) count + 1 else count
        }
        return taken
    }

    private fun giveBack(itemId: String) {
        grantsAsked.computeIfPresent(itemId) { _, asked -> (asked - 1).takeIf { it > 0 } }
    }

    /** [itemId]'s run ended: its kept grant and its count go. */
    private fun forget(itemId: String) {
        heldGrants.remove(itemId)
        grantsAsked.remove(itemId)
    }

    /** What a refused grant request means for the item. */
    private suspend fun refused(item: AttachmentEntity, failure: BlobControlFailure): DownloadOutcome {
        if (failure is BlobControlFailure.Refused && failure.code == NackCode.GONE) return settle(item, TransferState.EXPIRED)
        // A receiver has no FAILED: without blob/1 it waits, whether or not this is the second connection without it
        if (failure is BlobControlFailure.FeatureMissing) return DownloadOutcome.WaitForConnection
        return when (failure.retry) {
            BlobRetry.NEXT_CONNECTION -> DownloadOutcome.WaitForConnection
            BlobRetry.LATER -> DownloadOutcome.Retry(retryAfterMs((failure as? BlobControlFailure.Refused)?.retryAfterSeconds))
            BlobRetry.NEVER -> {
                Logger.w(TAG, "Download grant refused for good: $failure")
                stop(item)
            }
        }
    }

    /** The grants and the GET an item is fetched by: the main account's, or its whistle thread's. */
    private class DownloadLane(val grants: BlobGrants, val downloads: BlobDownloads)

    private enum class GetFailure { NEW_GRANT, CORRUPT, STOPPED, RETRY }

    /** What a failed GET means for the item. */
    private fun afterFailedGet(failure: BlobHttpFailure): GetFailure = when (failure) {
        is BlobHttpFailure.Status -> when (failure.code) {
            // The token is past its time, or the session is gone: a fresh grant says
            // whether the blob is still there
            HTTP_UNAUTHORIZED, HTTP_FORBIDDEN, HTTP_NOT_FOUND, HTTP_GONE -> GetFailure.NEW_GRANT
            // The object ends before the offset asked for: shorter than its ct_size
            HTTP_RANGE_NOT_SATISFIABLE -> GetFailure.CORRUPT
            HTTP_TIMEOUT, HTTP_TOO_MANY_REQUESTS, in HTTP_SERVER_ERRORS -> GetFailure.RETRY
            else -> {
                Logger.w(TAG, "Download refused by the host: ${failure.code}")
                GetFailure.STOPPED
            }
        }
        // Cut off as longer than the object
        BlobHttpFailure.TooLarge -> GetFailure.CORRUPT
        BlobHttpFailure.Network, BlobHttpFailure.Timeout, BlobHttpFailure.Tls, BlobHttpFailure.Malformed, BlobHttpFailure.LocalIo -> GetFailure.RETRY
        BlobHttpFailure.Refused, BlobHttpFailure.BadRequest -> {
            Logger.w(TAG, "Download not sent: $failure")
            GetFailure.STOPPED
        }
    }

    /** A verifier for [item]'s descriptor values, or null when the format cannot hold them. */
    private fun verifierFor(item: AttachmentEntity): BlobVerifier? = try {
        BlobVerifier(item.blobKey!!, item.size, item.paddedSize, item.digest!!)
    } catch (e: BlobFormatException) {
        null
    }

    private fun ensureSession() {
        // A logout or the lock deadline stops it; what landed resumes it after the next PIN
        if (!session.checkSessionUsable()) throw CancellationException("Session not usable")
    }

    private fun retryAfterMs(seconds: Long?): Long = seconds?.takeIf { it > 0 }?.let { it * 1_000 } ?: RETRY_AFTER_MS

    /**
     * Writes into [file], through a buffer, what [verifier] took: each piece is checked before it is
     * written. A check that fails is kept in [failure] and ends the write with an [IOException],
     * which the HTTP call reads as its sink failing.
     *
     * A write to the file that fails breaks the sink: every later write fails, and what the buffer
     * held is never written again, so the file stays a prefix of what was checked, in order. Only
     * [flushToFile] says that all of it reached the file.
     */
    private class VerifyingSink(private val verifier: BlobVerifier, private val file: FileOutputStream) : OutputStream() {
        private val buffered = BufferedOutputStream(file, COPY_BUFFER_BYTES)
        private var broken = false

        var failure: BlobFormatException? = null
            private set

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (failure != null) throw VerificationFailedException()
            if (broken) throw IOException("An earlier write failed")
            try {
                verifier.update(b, off, len)
            } catch (e: BlobFormatException) {
                failure = e
                throw VerificationFailedException()
            }
            writeThrough { buffered.write(b, off, len) }
        }

        override fun flush() {
            if (broken) throw IOException("An earlier write failed")
            writeThrough { buffered.flush() }
        }

        /** Flushes what the buffer holds and closes the file: true when every byte taken reached it. */
        fun flushToFile(): Boolean {
            val flushed = !broken &&
                try {
                    flush()
                    true
                } catch (e: IOException) {
                    // The device, not the object; the type only
                    Logger.w(TAG, "Writing a download failed: ${e.javaClass.simpleName}")
                    false
                }
            closeFile()
            return flushed
        }

        /** Also when cancelled: what the buffer holds goes to the file as far as it can, and the file is closed. */
        fun closeQuietly() {
            try {
                if (!broken) flush()
            } catch (e: IOException) {
                // What was written is checked again from the file by the next attempt
            }
            closeFile()
        }

        /** Closes the file only: the buffer of a broken sink must not be written again. */
        override fun close() {
            if (!broken) flush()
            closeFile()
        }

        private fun closeFile() {
            try {
                file.close()
            } catch (e: IOException) {
                // Nothing more is written to it
            }
        }

        private inline fun writeThrough(write: () -> Unit) {
            try {
                write()
            } catch (e: IOException) {
                broken = true
                throw e
            }
        }
    }

    /** An item's last grant, kept in memory for its next GET. Its target is a capability: nothing of it is logged. */
    private class HeldGrant(val grant: BlobDownloadGrant, val issuedAt: Long) {
        /** What the host served under it so far, against a relay token's bytes allowance. */
        @Volatile
        var served: Long = 0
    }

    /** A piece of the object failed a check; carries nothing of it. */
    private class VerificationFailedException : IOException("Download failed verification")

    /** One download per item at a time, in this process. */
    private class ItemLocks {
        private val held = HashMap<String, CompletableDeferred<Unit>>()

        suspend fun <T> withLock(key: String, block: suspend () -> T): T {
            while (true) {
                val mine = CompletableDeferred<Unit>()
                val other = synchronized(held) {
                    val current = held[key]
                    if (current == null) held[key] = mine
                    current
                } ?: break
                other.await()
            }
            try {
                return block()
            } finally {
                synchronized(held) { held.remove(key) }?.complete(Unit)
            }
        }
    }

    private companion object {
        const val TAG = "ItemDownloader"

        const val NANOS_PER_MILLI = 1_000_000L

        /** Every transfer is `relay`. */
        val TRANSPORTS = listOf(BlobTransport.RELAY)

        /** Grants one attempt may ask for: the first, and fresh ones for a host that refused the one it had. */
        const val MAX_GRANTS = 3

        /**
         * Grants one run of an item may ask for, of the 16 the mediator gives an account for one
         * blob over its lifetime; the rest are left to a tap.
         */
        const val GRANT_BUDGET = 12

        /** How long before its `valid_for` ends a kept grant is no longer used: a GET must start in time. */
        const val GRANT_REUSE_MARGIN_MS = 20_000L

        /** What a relay token serves beyond `ct_size`. */
        const val RELAY_ALLOWANCE_SLACK_BYTES = 8L * 1024 * 1024

        /** GETs under one grant; a relay serves at most 8 MiB a range, so 100 MiB takes 13. */
        const val MAX_GETS_PER_GRANT = 32

        const val COPY_BUFFER_BYTES = 64 * 1024

        /** The wait before the next attempt when nothing names one. */
        const val RETRY_AFTER_MS = 2_000L

        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_NOT_FOUND = 404
        const val HTTP_TIMEOUT = 408
        const val HTTP_GONE = 410
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
        const val HTTP_TOO_MANY_REQUESTS = 429
        val HTTP_SERVER_ERRORS = 500..599
    }
}
