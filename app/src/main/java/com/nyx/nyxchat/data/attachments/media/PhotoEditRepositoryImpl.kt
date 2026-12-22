package com.nyx.nyxchat.data.attachments.media

import android.graphics.Bitmap
import android.os.Build
import com.nyx.nyxchat.data.attachments.AttachmentSources
import com.nyx.nyxchat.data.attachments.CapturedFrames
import com.nyx.nyxchat.data.attachments.decode.DecodeKind
import com.nyx.nyxchat.data.attachments.decode.DecodeResult
import com.nyx.nyxchat.data.attachments.decode.ImageSource
import com.nyx.nyxchat.data.attachments.decode.IsolatedImageDecoder
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.editor.PhotoEdits
import com.nyx.nyxchat.domain.attachment.repository.PhotoEditRepository
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [PhotoEditRepository] over the isolated decoder and the camera's in-memory frames
 * (`docs/protocols/attachments.md`). A photo is read from its source (a provider's grant or a kept frame),
 * decoded in the isolated process at [WORKING_LONG_EDGE], and handed over as a bitmap; the edited
 * bitmap is written as a JPEG with no metadata ([CapturedPhotos.encode]) and staged in
 * [CapturedFrames], so the preparer re-encodes it like any photo ([ImageReencoder]) and its
 * metadata stays stripped. Nothing is written to disk and nothing here logs.
 */
@Singleton
class PhotoEditRepositoryImpl @Inject constructor(
    private val sources: AttachmentSources,
    private val decoder: IsolatedImageDecoder,
    private val frames: CapturedFrames,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : PhotoEditRepository,
    AppLockCleanup {

    private val lockEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    override val locks: Flow<Unit> = lockEvents

    override suspend fun onLocked() {
        lockEvents.tryEmit(Unit)
    }

    override suspend fun open(sourceUri: String): Bitmap? {
        val bytes = withContext(ioDispatcher) { readCapped(sourceUri) } ?: return null
        try {
            val source = ImageSource.of(bytes) ?: return null
            val result = decoder.decode(source, DecodeKind.IMAGE, WORKING_LONG_EDGE, WORKING_LONG_EDGE)
            val decoded = (result as? DecodeResult.Decoded)?.bitmap ?: return null
            // ImageDecoder, from API 28, turns the picture as it is shown; BitmapFactory does not
            return if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) PhotoEdits.oriented(decoded, PhotoEdits.exifOrientation(bytes)) else decoded
        } finally {
            bytes.fill(0)
        }
    }

    override suspend fun replace(edited: Bitmap): String? {
        val jpeg = withContext(ioDispatcher) { CapturedPhotos.encode(edited) } ?: return null
        return frames.stage(jpeg, CapturedFrames.MEDIA_TYPE)
    }

    private fun readCapped(sourceUri: String): ByteArray? = try {
        sources.open(sourceUri).use { input ->
            var bytes = ByteArray(INITIAL_BUFFER)
            var length = 0
            while (true) {
                if (length == bytes.size) {
                    if (bytes.size > MAX_SOURCE_BYTES) {
                        bytes.fill(0)
                        return@use null
                    }
                    bytes = bytes.copyOf(minOf(bytes.size * 2, MAX_SOURCE_BYTES + 1)).also { bytes.fill(0) }
                }
                val count = input.read(bytes, length, bytes.size - length)
                if (count < 0) break
                length += count
            }
            bytes.copyOf(length).also { bytes.fill(0) }
        }
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    }

    companion object {
        /** The long edge a photo is edited at; the preparer brings it to its quality class on send. */
        const val WORKING_LONG_EDGE = 2_048

        /** The most encoded bytes a photo may have to be edited: what the isolated decoder takes. */
        private const val MAX_SOURCE_BYTES = 16 * 1024 * 1024

        private const val INITIAL_BUFFER = 1 shl 20
    }
}
