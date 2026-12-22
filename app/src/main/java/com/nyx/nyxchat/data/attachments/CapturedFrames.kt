package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.data.attachments.media.CapturedPhotos
import com.nyx.nyxchat.data.attachments.media.PhotoSizing
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.repository.CapturedPhotoRepository
import com.nyx.nyxchat.domain.attachment.repository.MediaQualityRepository
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The photos the in-app camera took, held in memory until each is encrypted (`docs/protocols/attachments.md`, "On the device":
 * no plaintext of a photo rests on disk).
 *
 * Each frame is kept upright ([CapturedPhotos]) under a source URI of the [SCHEME] scheme, which
 * [CapturedFrameSources] routes here, so the item's row, the preparer and the stale sweep treat it
 * like a picked source: [isKept] stands for its grant, [open] for its content, and [release] gives it
 * back once the item is `ENCRYPTED`. The app lock drops every frame ([onLocked]), as it drops the
 * voice-draft keys, and a process death drops them with the process; an item left `PREPARING` then
 * fails as "Source no longer available". Every drop zeroes the bytes. No URI reaches a log.
 *
 * A frame is decoded at the long edge of the media quality chosen when it is kept, so a large
 * sensor frame at Standard costs no more memory than it always did. A level changed before the send
 * reaches the preparer with the pixels the frame was kept with.
 */
@Singleton
class CapturedFrames @Inject constructor(
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val mediaQuality: MediaQualityRepository,
) : CapturedPhotoRepository,
    AppLockCleanup {

    private val lock = Any()
    private val frames = LinkedHashMap<String, ByteArray>()
    private val stagedTypes = HashMap<String, String>()

    override suspend fun keep(jpeg: ByteArray, rotationDegrees: Int): String? {
        val maxLongEdge = PhotoSizing.photo(mediaQuality.quality()).maxLongEdge
        val upright = withContext(ioDispatcher) { CapturedPhotos.upright(jpeg, rotationDegrees, maxLongEdge) } ?: return null
        val uri = SCHEME + UUID.randomUUID()
        synchronized(lock) { frames[uri] = upright }
        return uri
    }

    override fun stage(bytes: ByteArray, mediaType: String?): String {
        val uri = SCHEME + UUID.randomUUID()
        synchronized(lock) {
            frames[uri] = bytes
            mediaType?.let { stagedTypes[uri] = it }
        }
        return uri
    }

    override fun discard(sourceUri: String) {
        synchronized(lock) {
            stagedTypes.remove(sourceUri)
            frames.remove(sourceUri)
        }?.fill(0)
    }

    override suspend fun onLocked() {
        val dropped = synchronized(lock) {
            stagedTypes.clear()
            frames.values.toList().also { frames.clear() }
        }
        dropped.forEach { it.fill(0) }
    }

    /** Whether a frame is kept under [sourceUri]. */
    fun isKept(sourceUri: String): Boolean = synchronized(lock) { sourceUri in frames }

    /** The media type the frame under [sourceUri] has: the provider's for a staged image, else JPEG. */
    fun mediaTypeOf(sourceUri: String): String = synchronized(lock) { stagedTypes[sourceUri] } ?: MEDIA_TYPE

    /** The length of the frame under [sourceUri], or null when none is kept. */
    fun sizeOf(sourceUri: String): Long? = synchronized(lock) { frames[sourceUri]?.size?.toLong() }

    /**
     * The frame under [sourceUri], from its first byte.
     *
     * @throws SourceGoneException when no frame is kept under it
     */
    fun open(sourceUri: String): InputStream {
        val frame = synchronized(lock) { frames[sourceUri] } ?: throw SourceGoneException()
        return ByteArrayInputStream(frame)
    }

    /** Gives the frame under [sourceUri] back once its item is encrypted: [discard]. */
    fun release(sourceUri: String) = discard(sourceUri)

    /** How many frames are kept, for tests. */
    internal val count: Int
        get() = synchronized(lock) { frames.size }

    companion object {
        /** The scheme of a kept frame's source URI; no provider's URI starts with it. */
        const val SCHEME = "nyx-capture://"

        /** Whether [sourceUri] names a kept frame rather than a provider's item. */
        fun isCaptureUri(sourceUri: String): Boolean = sourceUri.startsWith(SCHEME)

        /** The media type every kept frame has: [CapturedPhotos] writes JPEG. */
        const val MEDIA_TYPE = "image/jpeg"
    }
}
