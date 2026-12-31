package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.AttachmentSources
import com.nyx.nyxchat.data.attachments.SourceGoneException
import com.nyx.nyxchat.data.attachments.crypto.BlobBuckets
import com.nyx.nyxchat.data.attachments.crypto.BlobChunkReader
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.BlobFormatException
import com.nyx.nyxchat.data.attachments.crypto.BlobRandomAccess
import com.nyx.nyxchat.data.attachments.crypto.ContentSizeMismatchException
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.data.attachments.media.AnimatedImageSanitizer
import com.nyx.nyxchat.data.attachments.media.AnimatedImages
import com.nyx.nyxchat.data.attachments.media.ContainerMetadataGuard
import com.nyx.nyxchat.data.attachments.media.EncodedImage
import com.nyx.nyxchat.data.attachments.media.GuardResult
import com.nyx.nyxchat.data.attachments.media.ImageCodec
import com.nyx.nyxchat.data.attachments.media.ImageGeometry
import com.nyx.nyxchat.data.attachments.media.ReencodeOutcome
import com.nyx.nyxchat.data.attachments.media.ReencodeRefusal
import com.nyx.nyxchat.data.attachments.media.SanitizedAnimation
import com.nyx.nyxchat.data.attachments.media.ThumbnailMaker
import com.nyx.nyxchat.data.attachments.media.ThumbnailOutcome
import com.nyx.nyxchat.data.attachments.media.TranscodeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoRefusal
import com.nyx.nyxchat.data.attachments.media.VideoTranscoder
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.AttachmentPreviewEntity
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.AnimatedImageTypes
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AutoDownloadSettings
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.repository.MediaQualityRepository
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.SecureRandom
import javax.inject.Inject
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/**
 * Step 2 of the send pipeline (`docs/protocols/attachments.md`, "On the device") for a plain file: the source is streamed from
 * its `content://` URI, or from this device's own copy (below), into `nyx-blob-1` and written to
 * the item's file, with no plaintext copy
 *. The size is enforced while streaming: a source that turns out longer or shorter than it
 * was measured fails. The first bytes are sniffed on the way through, for `sniffed_type`.
 *
 * The item's file is named in its row before the file is created, so the orphan sweep never takes
 * a live item's file for an orphan, and the row becomes `ENCRYPTED` with the key, the digest and the
 * padded size once the object is complete. Its source is then cleared from the row and its lasting
 * grant given back. Any failure deletes the partial file and clears its name again. Every
 * write goes by compare-and-set from `PREPARING` ([TransferStore.update]), so an item that a
 * permanent failure or a cancel moved meanwhile stays as it was moved.
 *
 * **Stopping.** The source is read in a blocking loop, so each read first checks that the pass
 * is still running and the session still usable: the app lock, a cancel or a logout stops
 * the read there, by a [CancellationException], rather than at the end of the item. The partial
 * file goes, and the key and the sniffed head are zeroed.
 *
 * **Failures.** A grant that is gone, a source that changed while it was read, and anything a
 * provider throws other than an [IOException] fail for good; an [IOException] is tried again.
 *
 * **Media quality**: a photo or video of a direct, group or note-to-self conversation is
 * prepared at the level Settings holds when its preparation starts ([qualityFor]); one of a whistle
 * thread always at [MediaQuality.STANDARD], so every source's media looks alike. Either level
 * re-encodes and strips; neither sends the source's bytes. A photo that [MediaQuality.HD] encodes
 * to more than the 10 MiB a photo may come to is encoded again at [MediaQuality.STANDARD], from its
 * source, so the level never fails an item the other level would have sent.
 *
 * **A picked photo** is re-encoded first ([ImageCodec]), in memory, read from its source
 * under the same checks; the output is checked by [ContainerMetadataGuard], its thumbnail made
 * ([ThumbnailMaker]) and stored with the `ENCRYPTED` row ([TransferStore.update]), and its dimensions
 * are the output's. Only that output is encrypted, as a file's content is, straight from memory:
 * it never rests on disk as plaintext, and its bytes are zeroed however preparing it ends.
 * An animated GIF, WebP or PNG of at most [AnimatedImageTypes.MAX_BYTES] is not re-encoded:
 * [AnimatedImageSanitizer] rewrites its bytes without metadata, the rewrite is checked to be what
 * it would rewrite to again, its first frame becomes the thumbnail, and it is sent as an `image`
 * under its animated media type. Whatever the reencoder refuses fails as "Couldn't prepare this item", and the item stays an image:
 * a source that is not an image, an animation over the cap, a header over 100 MP, a decode or encode failure, out of memory included. So
 * does a guard rejection of the photo or its thumbnail.
 *
 * **A picked video** is probed first ([VideoTranscoder.probe]): one over 15 minutes is
 * refused there with [SendFailure.TOO_LONG], before anything is transcoded. It is then transcoded
 * into a file under `noBackupFilesDir/tmp/` ([AttachmentFileStore.newTmpVideoFile]), the only place
 * a video exists as plaintext; the output is checked by [ContainerMetadataGuard] and by its
 * first bytes, its first frame made into the thumbnail ([ThumbnailMaker]), its dimensions and length
 * are the output's, and only the output is encrypted, streamed from `tmp/`. The file in `tmp/` is
 * deleted however preparing it ends: encrypted, refused, failed or stopped. The transcode runs the
 * pass's and the session's checks as it goes, so the app lock stops it as it stops a read; it runs
 * in the preparation pass only, under [PrepareService], never in an upload job. A refusal of the transcoder fails the item as "Couldn't prepare this item", or
 * "Source no longer available" for a source that is gone; so does a guard rejection. A voice note
 * is not prepared here (it is encrypted as a draft as soon as it is recorded): a picked item
 * of that kind fails the same way.
 *
 * **This device's own copy.** An item of a message sent again past its replay window
 * names, in place of a picked URI, the file this device kept of the item it replaces, with
 * that file's key. Its content is read back chunk by chunk, each chunk authenticated, and encrypted
 * again under a fresh key into the item's own file, whatever its kind: it was re-encoded before it
 * was first encrypted. Once the item is `ENCRYPTED` the copy is deleted, as a picked source's grant
 * is given back. A copy that is gone fails as "Source no longer available"; one that does not open
 * fails for good.
 *
 * **One source in several chats** ("Share to"). The `PREPARING` items of chats with people that name the same
 * picked source, of the same kind, are prepared once: when the first is `ENCRYPTED`, each of the others is given,
 * in the same transaction, a copy of its file to read in place of the source, as this device's own copy above
 * ([TransferStore.encrypted]). So the read grant is needed for one preparation alone, and each chat still gets a
 * key and a file of its own. An item that fails, or is stopped, leaves the others reading the source. The passes of two
 * lanes, or of two chats with a mailbox, run side by side, so one preparation at a time holds a picked source.
 *
 * No URI, file name, key or digest reaches a log, nor a photo's or a video's dimensions, length or
 * thumbnail.
 */
class ItemPreparer internal constructor(
    private val store: TransferStore,
    private val sources: AttachmentSources,
    private val files: AttachmentFileStore,
    private val cipher: BlobCipher,
    private val reencoder: ImageCodec,
    private val thumbnailer: ThumbnailMaker,
    private val transcoder: VideoTranscoder,
    private val session: SessionUsableCheck,
    private val mediaQuality: MediaQualityRepository,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    /** Whether the copies of a file that goes to several chats are padded to classes of their own: at Maximum. */
    private val drawsClass: () -> Boolean = { false },
    private val random: Random = Random.Default,
) {
    @Inject
    constructor(
        store: TransferStore,
        sources: AttachmentSources,
        files: AttachmentFileStore,
        cipher: BlobCipher,
        reencoder: ImageCodec,
        thumbnailer: ThumbnailMaker,
        transcoder: VideoTranscoder,
        session: SessionUsableCheck,
        mediaQuality: MediaQualityRepository,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        spacing: ChatSpacing,
    ) : this(store, sources, files, cipher, reencoder, thumbnailer, transcoder, session, mediaQuality, ioDispatcher, { spacing.isMaximum }, SecureRandom().asKotlinRandom())

    /**
     * Prepares [item], a `PREPARING` row. A picked source is held by one preparation from the read of its row to its
     * release ([TransferStore.holdingSource]).
     */
    suspend fun prepare(item: AttachmentEntity): PrepareOutcome {
        val picked = TransferStore.pickedSourceOf(item) ?: return prepareRow(item.id)
        return store.holdingSource(picked) { prepareRow(item.id) }
    }

    private suspend fun prepareRow(itemId: String): PrepareOutcome {
        // The row as it now is: another chat's preparation of the same source may have given it a copy to read
        val row = store.item(itemId)?.takeIf { it.transferState == TransferState.PREPARING.name } ?: return PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
        val sourceUri = row.sourceUri
        val ownCopy = sourceUri != null && AttachmentFileStore.isLocalFileName(sourceUri)
        // This device's own copy was prepared once already, whatever its kind: it is only encrypted again
        if (!ownCopy && row.kind !in PICKED_KINDS) return PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
        if (sourceUri == null) return PrepareOutcome.Failed(SendFailure.SOURCE_GONE)

        val named = row.copy(localFile = row.localFile ?: files.newLocalFileName())
        if (named.localFile != row.localFile && !store.nameFile(row.id, named.localFile)) return PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
        val file = files.fileFor(named.localFile!!)
        val source = if (ownCopy) OwnCopy(sourceUri, named) else Picked(sourceUri)

        val outcome = try {
            withContext(ioDispatcher) {
                when {
                    !ownCopy && named.kind == AttachmentKind.IMAGE.name -> preparePhoto(sourceUri, file, named, coroutineContext.job)
                    !ownCopy && named.kind == AttachmentKind.VIDEO.name -> prepareVideo(sourceUri, file, named, coroutineContext.job)
                    else -> encrypt(source, file, named, coroutineContext.job)
                }
            }
        } catch (e: CancellationException) {
            // Stopped mid-read: the partial file goes, and the row keeps its name for the resume
            withContext(NonCancellable + ioDispatcher) { file.delete() }
            throw e
        } catch (e: SourceGoneException) {
            PrepareOutcome.Failed(SendFailure.SOURCE_GONE)
        } catch (e: ContentSizeMismatchException) {
            // The source changed while it was read
            PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
        } catch (e: SecurityException) {
            PrepareOutcome.Failed(SendFailure.SOURCE_GONE)
        } catch (e: DamagedCopyException) {
            Logger.w(TAG, "Own copy of an item does not open")
            PrepareOutcome.Failed(SendFailure.LOCAL_FILE)
        } catch (e: IOException) {
            // A provider or the storage failed for now; the type only: a message can name the file
            Logger.w(TAG, "Preparation failed for now: ${e.javaClass.simpleName}")
            PrepareOutcome.Retry(RETRY_AFTER_MS)
        } catch (e: RuntimeException) {
            // A provider that throws anything else (a document that is online only, a bug of its
            // own) does so again on the next try. The type only.
            Logger.w(TAG, "Preparation failed: ${e.javaClass.simpleName}")
            PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
        } catch (e: OutOfMemoryError) {
            // Out of memory past the decode and the encodes, which catch it themselves
            Logger.w(TAG, "Preparation ran out of memory")
            PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
        }
        if (outcome !is PrepareOutcome.Prepared) {
            withContext(NonCancellable + ioDispatcher) { file.delete() }
            store.nameFile(row.id, null)
        }
        return outcome
    }

    /**
     * Streams [source] into [file] as one object under a fresh key and stores the row `ENCRYPTED`,
     * with [preview] when there is one; each read first checks [job] and the session.
     */
    private suspend fun encrypt(source: Source, file: File, item: AttachmentEntity, job: Job, preview: AttachmentPreviewEntity? = null): PrepareOutcome {
        val beforeRead = { stopIfEnded(job) }
        val size = source.size(beforeRead)
        val exact = BlobBuckets.pad(size)
        if (exact > NyxBlob.MAX_PADDED_SIZE) return PrepareOutcome.Failed(SendFailure.TOO_LARGE)
        val paddedSize = paddedSizeOf(item, exact)

        file.parentFile?.mkdirs()
        val head = HeadRecorder(source.open(), beforeRead)
        val key = cipher.newKey()
        val (encrypted, sniffed) = try {
            val sealed = head.use { input -> file.outputStream().buffered().use { output -> cipher.encrypt(input, output, key, size, paddedSize) } }
            sealed to MediaSniffer.sniff(head.head, head.headLength)
        } catch (e: Throwable) {
            // Nothing will name the key: it goes with the partial file
            key.fill(0)
            throw e
        } finally {
            head.head.fill(0)
        }

        val prepared = item.copy(
            mediaType = mediaTypeOf(item.mediaType, sniffed),
            sniffedType = sniffed.mediaType,
            size = encrypted.size,
            paddedSize = encrypted.paddedSize,
            blobKey = key,
            digest = encrypted.digest,
            sourceUri = null,
            transferState = TransferState.ENCRYPTED.name,
            transferredBytes = 0,
        )
        if (!storeWithCopies(item, prepared, preview, job)) {
            // Cancelled, deleted or failed meanwhile: nothing will name the file or the key
            key.fill(0)
            file.delete()
            return PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
        }
        source.release()
        return PrepareOutcome.Prepared(prepared)
    }

    /**
     * The class [item] is padded to: the one of its size, [exact]. At Maximum a file that goes to several chats, one
     * whose source others still wait to read or that is encrypted again from this device's own copy, takes at random that
     * class or one of the two above it, so that the copies do not ask the mediator for the same size. A photo small enough
     * to download by itself stays small enough, and a whistle's item keeps its own class.
     */
    private suspend fun paddedSizeOf(item: AttachmentEntity, exact: Long): Long {
        if (!drawsClass() || store.conversationTypeOf(item.messageId) == ConversationType.WHISTLE) return exact
        val ownCopy = item.sourceUri?.let(AttachmentFileStore::isLocalFileName) == true
        if (!ownCopy && store.sameSourceAs(item).isEmpty()) return exact
        val ownDownload = item.kind == AttachmentKind.IMAGE.name && exact <= AutoDownloadSettings.DIRECT_IMAGE_MAX_BYTES
        val limit = if (ownDownload) AutoDownloadSettings.DIRECT_IMAGE_MAX_BYTES else NyxBlob.MAX_PADDED_SIZE
        return BlobBuckets.classesFrom(exact, limit).random(random)
    }

    /**
     * Stores [prepared], and gives each item that is still to read the source of [item] a copy of the file just
     * written ([TransferStore.encrypted]). A copy that cannot be made leaves its item reading the source.
     *
     * @return whether [prepared] itself was stored
     */
    private suspend fun storeWithCopies(item: AttachmentEntity, prepared: AttachmentEntity, preview: AttachmentPreviewEntity?, job: Job): Boolean {
        val copies = mutableMapOf<String, String>()
        var unused: List<String>? = null
        var stored = false
        try {
            for (id in store.sameSourceAs(item)) {
                stopIfEnded(job)
                files.copyOf(prepared.localFile!!)?.let { copies[id] = it }
            }
            // Copying a video for several chats takes a while: no row is written once the session has ended
            stopIfEnded(job)
            // Uncancellable: a commit that was not heard of would have its copies deleted from under their rows
            withContext(NonCancellable) {
                val result = store.encrypted(prepared, item.sourceUri, preview, copies)
                unused = result.unused
                stored = result.stored
            }
        } finally {
            withContext(NonCancellable) { files.deleteFiles(unused ?: copies.values) }
            copies.values.forEach(files::release)
        }
        return stored
    }

    /**
     * A picked photo: re-encoded in memory to the [ImageGeometry] of its conversation,
     * checked, given its thumbnail and dimensions, then encrypted from memory into [file]. The
     * re-encoded bytes are zeroed however this ends; nothing of the photo is written but the ciphertext. Whatever the reencoder refuses fails, and the item
     * stays an image: a pick that is not a still image is the caller's to send as a file.
     */
    private suspend fun preparePhoto(uri: String, file: File, item: AttachmentEntity, job: Job): PrepareOutcome {
        val beforeRead = { stopIfEnded(job) }
        if (!sources.isGranted(uri)) throw SourceGoneException()
        val sizeHint = sources.describe(uri).size
        // Sized for its conversation: whistle threads take one geometry only, and never an animation
        val conversation = store.conversationTypeOf(item.messageId)
        val geometry = ImageGeometry.forConversation(conversation)
        if (geometry != ImageGeometry.Whistle) {
            when (val animated = readAnimated(uri, beforeRead)) {
                is Animated.Ready -> return prepareAnimated(animated.image, uri, file, item, job)
                Animated.Broken -> return PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
                Animated.TooLarge -> return PrepareOutcome.Failed(SendFailure.TOO_LARGE)
                Animated.Still -> Unit
            }
        }
        val quality = qualityFor(conversation, job)
        var outcome = reencodePhoto(uri, sizeHint, geometry, quality, beforeRead)
        if (quality == MediaQuality.HD && outcome == ReencodeOutcome.Refused(ReencodeRefusal.OUTPUT_TOO_LARGE)) {
            // The finer encoding came to more than a photo may: the other level sends it
            stopIfEnded(job)
            outcome = reencodePhoto(uri, sizeHint, geometry, MediaQuality.STANDARD, beforeRead)
        }
        val reencoded = when (outcome) {
            is ReencodeOutcome.Reencoded -> outcome
            is ReencodeOutcome.Refused -> {
                // The reason only: it names no dimension
                Logger.w(TAG, "Photo not re-encoded: ${outcome.reason}")
                return PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
            }
        }
        reencoded.use { photo ->
            stopIfEnded(job)
            val check = photo.encoded.inputStream().use { ContainerMetadataGuard.checkImage(it) }
            if (check is GuardResult.Rejected) {
                Logger.e(TAG, "Re-encoded photo carries ${check.found}")
                return PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
            }
            val thumbnail = when (val made = thumbnailer.thumbnail(photo.raster)) {
                is ThumbnailOutcome.Made -> made.jpeg
                ThumbnailOutcome.None -> null
                is ThumbnailOutcome.Rejected -> {
                    Logger.e(TAG, "Photo thumbnail carries ${made.found}")
                    return PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
                }
            }
            // Only the encoded bytes are encrypted: the pixels go before the encryption starts
            photo.raster.close()
            stopIfEnded(job)
            val prepared = item.copy(mediaType = photo.mediaType, width = photo.width, height = photo.height)
            return encrypt(ReencodedPhoto(photo.encoded, uri), file, prepared, job, thumbnail?.let { AttachmentPreviewEntity(attachmentId = item.id, thumb = it) })
        }
    }

    /** What the picked image is for the preparer: a still to re-encode, an animation to sanitize, or one that cannot be sent. */
    private sealed interface Animated {
        data object Still : Animated

        data object Broken : Animated

        /** An animation over the cap, whose size the picker did not say: it fails rather than go as a still. */
        data object TooLarge : Animated

        class Ready(val image: SanitizedAnimation) : Animated
    }

    /** Reads a GIF, WebP or PNG source whole, up to the cap, to tell an animation from a still; any other source is read no further than its head. */
    private fun readAnimated(uri: String, beforeRead: () -> Unit): Animated = Checked(sources.open(uri), beforeRead).use { input ->
        val head = ByteArray(MediaSniffer.HEAD_SIZE)
        var filled = 0
        while (filled < head.size) {
            val read = input.read(head, filled, head.size - filled)
            if (read < 0) break
            filled += read
        }
        val format = MediaSniffer.sniff(head, filled)
        if (format != SniffedType.GIF && format != SniffedType.WEBP && format != SniffedType.PNG) {
            head.fill(0)
            return Animated.Still
        }
        val whole = readWhole(input, head, filled, AnimatedImageTypes.MAX_BYTES)
        head.fill(0)
        val bytes = whole.bytes
        try {
            if (!AnimatedImages.isAnimated(bytes, bytes.size, format)) return Animated.Still
            if (whole.overCap) return Animated.TooLarge
            AnimatedImageSanitizer.sanitize(bytes)?.let { Animated.Ready(it) } ?: Animated.Broken
        } finally {
            bytes.fill(0)
        }
    }

    /** [bytes] read from the source: all of it, or when it is over the cap ([overCap]) the first bytes past the cap, which still tell a still from an animation. */
    private class Whole(val bytes: ByteArray, val overCap: Boolean)

    /** [head] and the rest of [input], up to [cap] bytes in all. Every buffer it drops is zeroed. */
    private fun readWhole(input: InputStream, head: ByteArray, headLength: Int, cap: Int): Whole {
        var bytes = ByteArray(maxOf(headLength, READ_CHUNK))
        head.copyInto(bytes, 0, 0, headLength)
        var length = headLength
        while (true) {
            if (length == bytes.size) {
                if (bytes.size > cap) return Whole(bytes, overCap = true)
                bytes = bytes.copyOf(minOf(bytes.size * 2, cap + 1)).also { bytes.fill(0) }
            }
            val count = input.read(bytes, length, bytes.size - length)
            if (count < 0) break
            length += count
        }
        return Whole(bytes.copyOf(length).also { bytes.fill(0) }, overCap = length > cap)
    }

    /**
     * An animation rewritten by [AnimatedImageSanitizer]: its rewrite must come out unchanged when
     * rewritten again, its first frame becomes the thumbnail, and the bytes are encrypted from
     * memory under their animated media type. They are zeroed however this ends.
     */
    private suspend fun prepareAnimated(image: SanitizedAnimation, uri: String, file: File, item: AttachmentEntity, job: Job): PrepareOutcome {
        try {
            stopIfEnded(job)
            val again = AnimatedImageSanitizer.sanitize(image.bytes)
            val stable = again?.bytes?.contentEquals(image.bytes) == true
            again?.wipe()
            if (!stable) {
                Logger.e(TAG, "Sanitized animation is not stable")
                return PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
            }
            val thumbnail = when (val made = firstFrameThumbnail(image.bytes)) {
                is ThumbnailOutcome.Made -> made.jpeg
                ThumbnailOutcome.None -> null
                is ThumbnailOutcome.Rejected -> {
                    Logger.e(TAG, "Animation thumbnail carries ${made.found}")
                    return PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
                }
            }
            stopIfEnded(job)
            val prepared = item.copy(mediaType = image.mediaType, width = image.width, height = image.height)
            return encrypt(SanitizedBytes(image.bytes, uri), file, prepared, job, thumbnail?.let { AttachmentPreviewEntity(attachmentId = item.id, thumb = it) })
        } finally {
            image.wipe()
        }
    }

    /** The thumbnail of the first frame of [bytes], decoded at most [THUMBNAIL_SOURCE_EDGE] px on its long edge. */
    private fun firstFrameThumbnail(bytes: ByteArray): ThumbnailOutcome {
        val frame = thumbnailer.decodeFrame(bytes, THUMBNAIL_SOURCE_EDGE) ?: return ThumbnailOutcome.None
        return frame.use { thumbnailer.thumbnail(it) }
    }

    private fun reencodePhoto(uri: String, sizeHint: Long?, geometry: ImageGeometry, quality: MediaQuality, beforeRead: () -> Unit): ReencodeOutcome = Checked(sources.open(uri), beforeRead).use { reencoder.reencode(it, sizeHint, geometry, quality) }

    /**
     * The level a photo or video of a message in a [conversation] is prepared at: the user's choice
     * in a direct, group or note-to-self conversation, and [MediaQuality.STANDARD] in a whistle
     * thread or one that is not known. The setting is encrypted, so the session is checked first
     * ([stopIfEnded]).
     */
    private suspend fun qualityFor(conversation: ConversationType?, job: Job): MediaQuality {
        stopIfEnded(job)
        return when (conversation) {
            ConversationType.DIRECT, ConversationType.GROUP, ConversationType.NOTE_TO_SELF -> mediaQuality.quality()
            ConversationType.WHISTLE, null -> MediaQuality.STANDARD
        }
    }

    /**
     * A picked video: probed first, and refused over 15 minutes before anything is
     * transcoded; then transcoded into a fresh file under `tmp/`, and checked: by
     * [ContainerMetadataGuard], and by its first bytes, which must be the MP4 a receiver plays
     *. Its thumbnail is made from the output's first frame
     * ([ThumbnailMaker]); its dimensions and length are the output's. Only the output is encrypted,
     * streamed from `tmp/` like a file's content, and the file in `tmp/` is deleted however this
     * ends. The transcode checks the pass and the session as it runs and stops when they end
     * (the app lock, a cancel, a logout). Whatever the transcoder refuses fails, and the item stays
     * a video.
     */
    private suspend fun prepareVideo(uri: String, file: File, item: AttachmentEntity, job: Job): PrepareOutcome {
        stopIfEnded(job)
        if (!sources.isGranted(uri)) throw SourceGoneException()
        val video = when (val probed = transcoder.probe(uri)) {
            is VideoProbeOutcome.Probed -> probed.video
            is VideoProbeOutcome.Refused -> return refused(probed.reason)
        }
        val quality = qualityFor(store.conversationTypeOf(item.messageId), job)
        val transcoded = files.newTmpVideoFile()
        try {
            val output = when (val outcome = transcoder.transcode(uri, transcoded, video, quality) { stopIfEnded(job) }) {
                is TranscodeOutcome.Transcoded -> outcome
                is TranscodeOutcome.Failed -> return refused(outcome.reason)
            }
            stopIfEnded(job)
            val check = ContainerMetadataGuard.checkMp4(transcoded)
            if (check is GuardResult.Rejected) {
                Logger.e(TAG, "Transcoded video carries ${check.found}")
                return PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
            }
            if (!playsAsVideo(transcoded)) {
                Logger.e(TAG, "Transcoded video is not an MP4")
                return PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
            }
            val thumbnail = transcoder.firstFrame(transcoded)?.use { frame ->
                when (val made = thumbnailer.thumbnail(frame)) {
                    is ThumbnailOutcome.Made -> made.jpeg
                    ThumbnailOutcome.None -> null
                    is ThumbnailOutcome.Rejected -> {
                        Logger.e(TAG, "Video thumbnail carries ${made.found}")
                        return PrepareOutcome.Failed(SendFailure.PREPARE_FAILED)
                    }
                }
            }
            stopIfEnded(job)
            val prepared = item.copy(mediaType = VIDEO_MEDIA_TYPE, width = output.width, height = output.height, durationMs = output.durationMs)
            return encrypt(TranscodedVideo(transcoded, uri), file, prepared, job, thumbnail?.let { AttachmentPreviewEntity(attachmentId = item.id, thumb = it) })
        } finally {
            // The plaintext goes however this ended
            transcoded.delete()
        }
    }

    /** The failure a transcoder's refusal comes to; the reason, an enum's name, is all that is logged. */
    private fun refused(reason: VideoRefusal): PrepareOutcome.Failed {
        Logger.w(TAG, "Video not prepared: $reason")
        return PrepareOutcome.Failed(
            when (reason) {
                VideoRefusal.TOO_LONG -> SendFailure.TOO_LONG
                VideoRefusal.SOURCE_GONE -> SendFailure.SOURCE_GONE
                VideoRefusal.FAILED -> SendFailure.PREPARE_FAILED
            },
        )
    }

    /** Whether [video]'s first bytes sniff as the MP4 a receiver plays as a video; the head is zeroed after. */
    private fun playsAsVideo(video: File): Boolean {
        val head = ByteArray(MediaSniffer.HEAD_SIZE)
        return try {
            val length = video.inputStream().use { input ->
                var filled = 0
                while (filled < head.size) {
                    val read = input.read(head, filled, head.size - filled)
                    if (read < 0) break
                    filled += read
                }
                filled
            }
            MediaSniffer.fitsKind(AttachmentKind.VIDEO, VIDEO_MEDIA_TYPE, MediaSniffer.sniff(head, length))
        } finally {
            head.fill(0)
        }
    }

    /** What an item is encrypted from. */
    private interface Source {
        /** The content's length; [beforeRead] runs before each read this makes. */
        fun size(beforeRead: () -> Unit): Long

        /** The content, from its first byte. */
        fun open(): InputStream

        /** Gives the source back, once the item is `ENCRYPTED`. */
        suspend fun release()
    }

    /** A picked `content://` URI: its lasting grant is given back once the item is encrypted. */
    private inner class Picked(private val uri: String) : Source {
        override fun size(beforeRead: () -> Unit): Long {
            if (!sources.isGranted(uri)) throw SourceGoneException()
            return sources.describe(uri).size ?: countBytes(uri, beforeRead)
        }

        override fun open(): InputStream = sources.open(uri)

        override suspend fun release() = sources.releaseGrant(uri)
    }

    /** A picked photo re-encoded in memory, [photo]; the grant on [uri] is given back once the item is encrypted. */
    private inner class ReencodedPhoto(private val photo: EncodedImage, private val uri: String) : Source {
        override fun size(beforeRead: () -> Unit): Long = photo.size.toLong()

        override fun open(): InputStream = photo.inputStream()

        override suspend fun release() = sources.releaseGrant(uri)
    }

    /** A sanitized animation held in memory, [bytes]; the grant on [uri] is given back once the item is encrypted. */
    private inner class SanitizedBytes(private val bytes: ByteArray, private val uri: String) : Source {
        override fun size(beforeRead: () -> Unit): Long = bytes.size.toLong()

        override fun open(): InputStream = ByteArrayInputStream(bytes)

        override suspend fun release() = sources.releaseGrant(uri)
    }

    /** A picked video transcoded into [video] under `tmp/`; the grant on [uri] is given back once the item is encrypted. */
    private inner class TranscodedVideo(private val video: File, private val uri: String) : Source {
        override fun size(beforeRead: () -> Unit): Long = video.length()

        override fun open(): InputStream = video.inputStream()

        override suspend fun release() = sources.releaseGrant(uri)
    }

    /**
     * This device's own copy of the item that [item] replaces, the file [localFile] under the key
     * [item] holds: its content is read back
     * chunk by chunk ([CopyContent]) and encrypted again under a fresh key, never written out as
     * plaintext. The copy is deleted once the item is encrypted.
     */
    private inner class OwnCopy(private val localFile: String, private val item: AttachmentEntity) : Source {
        private val file = files.fileFor(localFile)

        override fun size(beforeRead: () -> Unit): Long {
            if (item.blobKey == null || !file.isFile) throw SourceGoneException()
            return item.size
        }

        override fun open(): InputStream = CopyContent(file, item.blobKey ?: throw SourceGoneException(), item.size, item.paddedSize, cipher)

        override suspend fun release() = files.deleteFiles(listOf(localFile))
    }

    /**
     * Throws a [CancellationException] once [job] is stopped (the app lock, a cancel) or the
     * session is no longer usable (a logout, the lock deadline): the blocking read goes no further.
     */
    private fun stopIfEnded(job: Job) {
        job.ensureActive()
        if (!session.checkSessionUsable()) throw CancellationException("Session not usable")
    }

    /** The length of [uri] when its provider does not say: one pass over it, keeping nothing. */
    private fun countBytes(uri: String, beforeRead: () -> Unit): Long = sources.open(uri).use { input ->
        val buffer = ByteArray(COUNT_BUFFER_BYTES)
        var total = 0L
        while (true) {
            beforeRead()
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > NyxBlob.MAX_PADDED_SIZE) break
        }
        total
    }

    /** The claim a file keeps: the provider's, or the sniffed type when the provider named none. */
    private fun mediaTypeOf(claimed: String, sniffed: SniffedType): String = if (claimed == OCTET_STREAM && sniffed != SniffedType.UNKNOWN) sniffed.mediaType else claimed

    /** Passes [source] through, and calls [beforeRead] before each read. */
    private class Checked(source: InputStream, private val beforeRead: () -> Unit) : FilterInputStream(source) {
        override fun read(): Int {
            beforeRead()
            return super.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            beforeRead()
            return super.read(b, off, len)
        }
    }

    /**
     * Passes [source] through, keeping a copy of its first [MediaSniffer.HEAD_SIZE] bytes for the
     * sniffer, and calls [beforeRead] before each read.
     */
    private class HeadRecorder(source: InputStream, private val beforeRead: () -> Unit) : FilterInputStream(source) {
        val head = ByteArray(MediaSniffer.HEAD_SIZE)
        var headLength = 0
            private set

        override fun read(): Int {
            beforeRead()
            val value = super.read()
            if (value >= 0 && headLength < head.size) head[headLength++] = value.toByte()
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            beforeRead()
            val read = super.read(b, off, len)
            if (read > 0 && headLength < head.size) {
                val kept = minOf(read, head.size - headLength)
                System.arraycopy(b, off, head, headLength, kept)
                headLength += kept
            }
            return read
        }
    }

    private companion object {
        const val TAG = "ItemPreparer"
        const val OCTET_STREAM = "application/octet-stream"
        const val COUNT_BUFFER_BYTES = 64 * 1024

        /** The first frame of an animation is decoded no larger than this before it is made a thumbnail. */
        const val THUMBNAIL_SOURCE_EDGE = 512
        private const val READ_CHUNK = 64 * 1024

        /** A provider or the storage that failed gets this long before the next try. */
        const val RETRY_AFTER_MS = 5_000L

        /** What a transcoded video is sent as. */
        const val VIDEO_MEDIA_TYPE = "video/mp4"

        /** The kinds a picked source is prepared as here: a voice note is recorded and encrypted as a draft instead. */
        val PICKED_KINDS = setOf(AttachmentKind.FILE.name, AttachmentKind.IMAGE.name, AttachmentKind.VIDEO.name)
    }
}

/** This device's own copy of an item does not open under its key, or ends early: another try cannot fix it. */
private class DamagedCopyException : RuntimeException("Own copy does not open")

/**
 * The content of a `nyx-blob-1` object of this device, [file] under [key], read chunk by chunk
 *: the header's commitment is checked when it opens, and each chunk is authenticated under
 * its index and final flag as it is read, the padding-only ones at the end included. Each chunk's
 * plaintext stays in memory and is zeroed once read. A copy that does not open, or ends early,
 * throws [DamagedCopyException].
 */
private class CopyContent(file: File, key: ByteArray, size: Long, paddedSize: Long, cipher: BlobCipher) : InputStream() {
    private val channel = RandomAccessFile(file, "r").channel
    private val reader: BlobChunkReader = try {
        damagedOn { cipher.openChunkReader(BlobRandomAccess.of(channel), key, size, paddedSize) }
    } catch (e: Throwable) {
        channel.close()
        throw e
    }
    private var chunk = ByteArray(0)
    private var position = 0
    private var next = 0

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (position == chunk.size) {
            if (next == reader.chunkCount) return -1
            chunk.fill(0)
            chunk = damagedOn { reader.readChunk(next) }
            next++
            position = 0
        }
        val count = minOf(len, chunk.size - position)
        System.arraycopy(chunk, position, b, off, count)
        position += count
        return count
    }

    override fun close() {
        chunk.fill(0)
        channel.close()
    }

    private inline fun <T> damagedOn(block: () -> T): T = try {
        block()
    } catch (e: BlobFormatException) {
        throw DamagedCopyException()
    } catch (e: EOFException) {
        throw DamagedCopyException()
    }
}
