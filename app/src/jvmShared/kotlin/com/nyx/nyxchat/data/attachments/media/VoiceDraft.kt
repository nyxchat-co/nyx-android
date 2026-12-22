package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.data.attachments.AttachmentDescriptorCodec
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.crypto.BlobBuckets
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.model.VoiceNoteDraft
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A voice note recorded and encrypted, not sent yet (`docs/protocols/attachments.md`, "On the device"): the
 * ciphertext [localFile] under `noBackupFilesDir/attachments`, exactly as it will go on the wire,
 * and its key, in memory only, with the composer state that holds this draft.
 *
 * Sending takes it ([take]) for the item row, which then owns the file and a copy of the key
 * ([sent]); [discard] deletes the file and zeroes the key, and so does the app lock, through
 * [VoiceDrafts.discardAll]. Nothing on disk names the file until it is sent: the file store's hold
 * keeps the sweep away from it meanwhile, and a draft the process drops is an orphan the next
 * process's sweep deletes. Thread-safe: the composer or the lock may discard while a send is
 * storing the rows, and then the draft goes if the rows are not stored.
 */
class VoiceDraft internal constructor(
    /** The file's name under `attachments/`. */
    internal val localFile: String,
    private val file: File,
    key: ByteArray,
    /** The plaintext length. */
    internal val size: Long,
    override val paddedSize: Long,
    digest: ByteArray,
    override val durationMs: Long,
    waveform: ByteArray,
    /** Called once, with this draft's monitor held, when it is sent or discarded. */
    private val onGone: (VoiceDraft) -> Unit = {},
) : VoiceNoteDraft {

    private enum class State { OPEN, SENDING, SENT, DISCARDED }

    /** The ciphertext's key; null once sent or discarded, zeroed first. */
    private var key: ByteArray? = key
    private val digest = digest.copyOf()
    private val waveformBytes = waveform.copyOf()
    private var state = State.OPEN
    private var discardAsked = false

    override val waveform: ByteArray
        get() = waveformBytes.copyOf()

    override val playbackId: String = PLAYBACK_PREFIX + UUID.randomUUID()

    /**
     * What the player reads this draft through, shaped as an item row so the one data source serves
     * both: the file under `attachments/` and a copy of the key, for the open that follows. Null
     * once the draft was sent or discarded, so a player that opens late finds nothing. A draft being
     * sent still plays; its rows then own the file.
     */
    @Synchronized
    internal fun playbackItem(): AttachmentEntity? {
        val key = key ?: return null
        if (state != State.OPEN && state != State.SENDING) return null
        return AttachmentEntity(
            id = playbackId,
            messageId = "",
            conversationId = "",
            messageTimestamp = 0,
            itemIndex = 0,
            kind = AttachmentKind.VOICE.name,
            mediaType = VOICE_MEDIA_TYPE,
            size = size,
            paddedSize = paddedSize,
            durationMs = durationMs,
            blobKey = key.copyOf(),
            localFile = localFile,
            transferState = TransferState.ENCRYPTED.name,
        )
    }

    /** What a send takes from a draft, for the item row; [key] is a copy the caller zeroes once the row is stored. */
    internal class Taken(
        val localFile: String,
        val key: ByteArray,
        val digest: ByteArray,
        val size: Long,
        val paddedSize: Long,
        val durationMs: Long,
        val waveform: ByteArray,
    ) {
        override fun toString(): String = "Taken(size=$size, paddedSize=$paddedSize, durationMs=$durationMs)"
    }

    /**
     * Takes the draft for a send, which then stores the rows and calls [sent] or [notSent]. A draft
     * whose file is gone is discarded here, its key zeroed.
     *
     * @return null when it was sent, discarded, or is being sent, or when its file is gone
     */
    @Synchronized
    internal fun take(): Taken? {
        val key = key ?: return null
        if (state != State.OPEN) return null
        if (!file.isFile) {
            discardNow()
            return null
        }
        state = State.SENDING
        return Taken(localFile, key.copyOf(), digest.copyOf(), size, paddedSize, durationMs, waveformBytes.copyOf())
    }

    /** The rows that name the file and hold the key are stored: the draft's own key goes, and the file is theirs. */
    @Synchronized
    internal fun sent() {
        check(state == State.SENDING) { "Not being sent" }
        state = State.SENT
        dropKey()
        onGone(this)
    }

    /** The rows were not stored: the draft is the composer's again, or goes when [discard] came meanwhile. */
    @Synchronized
    internal fun notSent() {
        check(state == State.SENDING) { "Not being sent" }
        state = State.OPEN
        if (discardAsked) discardNow()
    }

    @Synchronized
    override fun discard() {
        when (state) {
            State.OPEN -> discardNow()
            State.SENDING -> discardAsked = true
            State.SENT, State.DISCARDED -> Unit
        }
    }

    private fun discardNow() {
        state = State.DISCARDED
        dropKey()
        file.delete()
        onGone(this)
    }

    private fun dropKey() {
        key?.fill(0)
        key = null
    }

    override fun toString(): String = "VoiceDraft(durationMs=$durationMs, size=$size)"

    internal companion object {
        /** Keeps a draft's playback id apart from every item's, which is a bare UUID; what follows is random, never the file's name. */
        const val PLAYBACK_PREFIX = "draft-"

        /** What every voice note is recorded as; the data source sniffs the file against it. */
        const val VOICE_MEDIA_TYPE = "audio/mp4"
    }
}

/** What [VoiceDrafts.finalise] came to. */
sealed interface VoiceDraftResult {
    class Ready(val draft: VoiceDraft) : VoiceDraftResult

    /** No draft: the plaintext is deleted, and nothing was kept. */
    data class Failed(val reason: VoiceDraftFailure) : VoiceDraftResult
}

/**
 * Why a recording did not become a draft. The user sees "Couldn't prepare this item" for each but
 * [LOCKED], which the lock screen covers.
 */
enum class VoiceDraftFailure {
    /** [ContainerMetadataGuard] refused the file: the muxer's configuration regressed. */
    GUARD,

    /** A duration or a waveform outside the attachments protocol, or a file over the largest padded size. */
    INVALID,

    /** The file could not be read, or the ciphertext not written. */
    STORAGE,

    /** The session is locked or closed, or the app locked while the note was being encrypted. */
    LOCKED,
}

/**
 * Turns a finished recording into a [VoiceDraft] at once (`docs/protocols/attachments.md`, "On the device"):
 *
 * 1. [ContainerMetadataGuard.checkMp4] checks the file: every container time zero, no `udta`,
 *    `meta` or `uuid` box. A rejection means the muxer's configuration regressed.
 * 2. The file is encrypted into `attachments/<local uuid>.nyxb` under a fresh key, through
 *    [BlobCipher], which computes the digest; the padded size is the size class of the length ([BlobBuckets.pad]).
 * 3. The plaintext in `tmp/` is deleted, however this ends: a failure, a rejection and a
 *    cancellation included. On any of them the partial ciphertext goes too and the key is zeroed.
 *
 * The draft holds the key in memory only. Nothing names its file on disk until it is sent, so the
 * file store holds its name from before the file exists until the draft is sent or discarded
 * ([AttachmentFileStore.hold]), and a PIN's sweep leaves it alone; a process that dies leaves the
 * file to the next process's sweep. The read is cancellable at each block. No file name, key
 * or digest reaches a log.
 *
 * **The app lock** calls [discardAll], which discards every draft handed out and not sent.
 * A note being finalised then is not kept, and neither is one finalised while the session is locked
 * or closed ([VoiceDraftFailure.LOCKED]), so no draft key outlives a lock.
 */
@Singleton
class VoiceDrafts internal constructor(
    private val files: AttachmentFileStore,
    private val cipher: BlobCipher,
    private val ioDispatcher: CoroutineDispatcher,
    /** Whether a session a PIN opened runs unlocked; Navia may still be opening. */
    private val sessionOpen: () -> Boolean,
    private val newKey: () -> ByteArray = cipher::newKey,
) {

    @Inject
    constructor(
        files: AttachmentFileStore,
        cipher: BlobCipher,
        authenticationStateManager: AuthenticationStateManager,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        files = files,
        cipher = cipher,
        ioDispatcher = ioDispatcher,
        sessionOpen = { authenticationStateManager.isFullyAuthenticated() && !authenticationStateManager.isLocked.value },
    )

    /** Guards [open] and [locks]. */
    private val lock = Any()

    /** The drafts handed out and neither sent nor discarded, or being sent. */
    private val open = HashSet<VoiceDraft>()

    /** How often [discardAll] ran, so a finalise it overlapped can tell. */
    private var locks = 0L

    /**
     * Discards every draft handed out (`docs/protocols/attachments.md`, "On the device"):
     * each one's key is zeroed and its file deleted at once; one being sent goes if its rows are not
     * stored ([VoiceDraft.notSent]), and belongs to its message if they are. A [finalise] under way
     * keeps nothing. Not suspending, so the app lock runs it before its first suspension.
     */
    fun discardAll() {
        val drafts = synchronized(lock) {
            locks++
            open.toList()
        }
        drafts.forEach { it.discard() }
    }

    suspend fun finalise(recording: VoiceRecording): VoiceDraftResult {
        val since = synchronized(lock) { locks }
        val localFile = files.newLocalFileName()
        val target = files.fileFor(localFile)
        var key: ByteArray? = null
        var result: VoiceDraftResult? = null
        // Before the file exists, so a sweep running meanwhile leaves it alone
        files.hold(localFile)
        try {
            result = withContext(ioDispatcher) {
                val job = coroutineContext.job
                if (!sessionOpen()) return@withContext VoiceDraftResult.Failed(VoiceDraftFailure.LOCKED)
                if (recording.durationMs !in 1..AttachmentDescriptorCodec.MAX_VOICE_DURATION_MS || recording.waveform.size !in 1..AttachmentDescriptorCodec.MAX_WAVEFORM_BYTES) {
                    return@withContext VoiceDraftResult.Failed(VoiceDraftFailure.INVALID)
                }
                val check = ContainerMetadataGuard.checkMp4(recording.file)
                if (check is GuardResult.Rejected) {
                    Logger.e(TAG, "Voice note carries ${check.found}")
                    return@withContext VoiceDraftResult.Failed(VoiceDraftFailure.GUARD)
                }
                val size = recording.file.length()
                val paddedSize = BlobBuckets.pad(size)
                if (paddedSize > NyxBlob.MAX_PADDED_SIZE) return@withContext VoiceDraftResult.Failed(VoiceDraftFailure.INVALID)

                target.parentFile?.mkdirs()
                val fresh = newKey().also { key = it }
                val sealed = Checked(recording.file.inputStream(), job).use { input ->
                    target.outputStream().buffered().use { output -> cipher.encrypt(input, output, fresh, size, paddedSize) }
                }
                VoiceDraftResult.Ready(VoiceDraft(localFile, target, fresh, sealed.size, sealed.paddedSize, sealed.digest, recording.durationMs, recording.waveform, ::forget))
            }
        } catch (e: IOException) {
            // The type only: a message can name the file
            Logger.w(TAG, "Voice note not encrypted: ${e.javaClass.simpleName}")
            result = VoiceDraftResult.Failed(VoiceDraftFailure.STORAGE)
        } finally {
            val ready = result as? VoiceDraftResult.Ready
            val kept = ready != null && keep(ready.draft, since)
            withContext(NonCancellable + ioDispatcher) {
                recording.file.delete()
                if (!kept) {
                    key?.fill(0)
                    target.delete()
                    files.release(localFile)
                }
            }
            if (ready != null && !kept) result = VoiceDraftResult.Failed(VoiceDraftFailure.LOCKED)
        }
        return checkNotNull(result)
    }

    /**
     * Tracks [draft] for [discardAll], unless the app locked since [since] or the session is not
     * open now. Under [lock], so a lock either finds the draft tracked or is seen here.
     *
     * @return false when the draft must go
     */
    private fun keep(draft: VoiceDraft, since: Long): Boolean {
        synchronized(lock) {
            if (locks != since || !sessionOpen()) return false
            open += draft
            return true
        }
    }

    /**
     * The draft [playbackId] names, as a row for the data source to read; null when it is no draft
     * of this process, or was sent or discarded.
     */
    internal fun playbackItem(playbackId: String): AttachmentEntity? {
        if (!playbackId.startsWith(VoiceDraft.PLAYBACK_PREFIX)) return null
        val draft = synchronized(lock) { open.firstOrNull { it.playbackId == playbackId } }
        return draft?.playbackItem()
    }

    /** [draft] was sent, and a row names its file, or discarded, and its file is gone: it is tracked and held no longer. */
    private fun forget(draft: VoiceDraft) {
        synchronized(lock) { open -= draft }
        files.release(draft.localFile)
    }

    /** Passes [source] through, and stops at the next read once [job] is cancelled. */
    private class Checked(source: InputStream, private val job: Job) : FilterInputStream(source) {
        override fun read(): Int {
            job.ensureActive()
            return super.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            job.ensureActive()
            return super.read(b, off, len)
        }
    }

    private companion object {
        const val TAG = "VoiceDrafts"
    }
}
