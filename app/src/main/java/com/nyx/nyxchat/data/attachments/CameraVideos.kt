package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.model.CameraVideoTarget
import com.nyx.nyxchat.domain.attachment.repository.CameraVideoRepository
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The videos the in-app camera records (`docs/protocols/attachments.md`, "On the device"): each one raw, in
 * a fresh file under `noBackupFilesDir/tmp/` ([AttachmentFileStore.newTmpVideoFile]), the only
 * place a video exists as plaintext before it is transcoded. Never `MediaStore`.
 *
 * A recording is addressed by the `file://` URI of its file, which [CapturedFrameSources] routes
 * here, so the item's row, the preparer and the stale sweep treat it like a picked source, and the
 * transcoder reads it by that URI as it reads a picked one: [isKept] stands for its grant, [open]
 * for its content, and [release] deletes the file once the item is `ENCRYPTED`. Only a URI this
 * class handed out in this process counts: any other `file://` URI is a source that is gone, so
 * nothing but the camera's own recordings is ever read this way.
 *
 * The raw file goes when the user removes the item ([discard]), at the app lock ([onLocked], with
 * `tmp/` emptied beside it), and at every start, when `tmp/` is emptied before anything records
 * into it; a process death forgets the URIs with it, so an item left `PREPARING` then fails as
 * "Source no longer available". No URI or path reaches a log.
 */
@Singleton
class CameraVideos @Inject constructor(
    private val files: AttachmentFileStore,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : CameraVideoRepository,
    AppLockCleanup {

    private val lock = Any()
    private val recordings = HashMap<String, File>()

    override suspend fun newRecording(): CameraVideoTarget? = withContext(ioDispatcher) {
        val file = try {
            files.newTmpVideoFile()
        } catch (e: IOException) {
            return@withContext null
        } catch (e: SecurityException) {
            return@withContext null
        }
        val uri = SCHEME + file.absolutePath
        synchronized(lock) { recordings[uri] = file }
        CameraVideoTarget(uri, file.path)
    }

    override suspend fun finish(sourceUri: String): Long? = withContext(ioDispatcher) {
        val file = synchronized(lock) { recordings[sourceUri] } ?: return@withContext null
        val length = file.length()
        if (file.isFile && length > 0) {
            length
        } else {
            discard(sourceUri)
            null
        }
    }

    override fun discard(sourceUri: String) {
        synchronized(lock) { recordings.remove(sourceUri) }?.delete()
    }

    override suspend fun onLocked() {
        val dropped = synchronized(lock) { recordings.values.toList().also { recordings.clear() } }
        withContext(ioDispatcher) { dropped.forEach { it.delete() } }
    }

    /** Whether a recording is kept under [sourceUri]: one this class handed out, still on disk. */
    fun isKept(sourceUri: String): Boolean = synchronized(lock) { recordings[sourceUri] }?.isFile == true

    /** The length of the recording under [sourceUri], or null when none is kept. */
    fun sizeOf(sourceUri: String): Long? = synchronized(lock) { recordings[sourceUri] }?.takeIf { it.isFile }?.length()

    /**
     * The recording under [sourceUri], from its first byte.
     *
     * @throws SourceGoneException when no recording is kept under it
     */
    fun open(sourceUri: String): InputStream {
        val file = synchronized(lock) { recordings[sourceUri] } ?: throw SourceGoneException()
        return try {
            file.inputStream()
        } catch (e: FileNotFoundException) {
            throw SourceGoneException()
        }
    }

    /** Deletes the recording under [sourceUri] once its item is encrypted: [discard]. */
    fun release(sourceUri: String) = discard(sourceUri)

    /** How many recordings are kept, for tests. */
    internal val count: Int
        get() = synchronized(lock) { recordings.size }

    companion object {
        /** The scheme of a recording's source URI; no picker hands out one. */
        const val SCHEME = "file://"

        /** Whether [sourceUri] names a camera recording rather than a provider's item. */
        fun isCameraVideoUri(sourceUri: String): Boolean = sourceUri.startsWith(SCHEME)

        /** The media type CameraX's `Recorder` writes. */
        const val MEDIA_TYPE = "video/mp4"
    }
}
