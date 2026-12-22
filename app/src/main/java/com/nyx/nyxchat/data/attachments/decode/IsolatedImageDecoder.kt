package com.nyx.nyxchat.data.attachments.decode

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton

/** A decoded image, or why there is none. */
sealed interface DecodeResult {
    class Decoded(val bitmap: Bitmap) : DecodeResult

    data class Failed(val failure: DecodeFailure) : DecodeResult
}

/** Encoded image bytes that sniff as JPEG or PNG, ready for [IsolatedImageDecoder.decode]. */
class ImageSource private constructor(internal val format: ImageFormat, internal val open: () -> InputStream) {
    companion object {
        /** [bytes], when their first bytes are JPEG or PNG; null otherwise. */
        fun of(bytes: ByteArray): ImageSource? = ImageFormat.of(MediaSniffer.sniff(bytes))?.let { format ->
            ImageSource(format) { ByteArrayInputStream(bytes) }
        }

        /** A stream whose first bytes the caller has already sniffed as [format]. The decoder checks them again. */
        fun sniffed(format: ImageFormat, open: () -> InputStream): ImageSource = ImageSource(format, open)
    }
}

/**
 * Decodes a peer's image or thumbnail in [IsolatedImageDecoderService]'s isolated process and
 * returns its pixels as a [Bitmap] in this one (`docs/protocols/attachments.md`, "On the device"). This process never runs a
 * platform image decoder on a peer's bytes: it writes them into a pipe, and reads back a header
 * and raw ARGB_8888 pixels, whose header it checks against the request before it allocates the
 * bitmap ([ReplyHeader.failureFor]).
 *
 * - **Binding.** The service is bound on the first decode and unbound [IDLE_RELEASE_MS] after the
 *   last one, which ends its process. Decodes run one at a time.
 * - **Failures.** A decode that has no whole reply after [DECODE_TIMEOUT_MS], from binding to the
 *   last pixel, fails with [DecodeFailure.TIMEOUT]; a process that dies ([DecoderLink.death], from
 *   `binderDied`) or a pipe that closes early fails it with [DecodeFailure.SERVICE_DIED]. Either
 *   unbinds the service, which ends a decoder stuck in a loop, and the next decode binds a fresh
 *   process. A refusal leaves the binding in place.
 * - **Cancellation.** A caller that stops waiting before its reply is whole closes the pipes and
 *   unbinds the service, as a timeout does: the service may still be decoding, and the next
 *   decode would wait behind it. The next decode binds a fresh process.
 *
 * It holds no key and reads no store, so it may be built at any time; nothing before the PIN
 * injects it.
 */
@Singleton
class IsolatedImageDecoder internal constructor(
    private val connector: DecoderConnector,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val timeoutMillis: Long = DECODE_TIMEOUT_MS,
    private val idleMillis: Long = IDLE_RELEASE_MS,
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        connector = ServiceDecoderConnector(context),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        ioDispatcher = ioDispatcher,
    )

    private val lock = Mutex()

    /** The bound service while it lives. Read and written under [lock]. */
    private var link: DecoderLink? = null

    /** The unbind that follows the last decode. Read and written under [lock]. */
    private var idleRelease: Job? = null

    /**
     * Decodes [source] as [kind] to fit [targetWidth] × [targetHeight], keeping its aspect ratio
     * and never enlarging it. An exception reading [source] reaches the caller.
     */
    suspend fun decode(source: ImageSource, kind: DecodeKind, targetWidth: Int, targetHeight: Int): DecodeResult {
        val request = DecodeRequest(kind, source.format, targetWidth, targetHeight)
        request.problem()?.failure?.let { return DecodeResult.Failed(it) }
        return lock.withLock {
            idleRelease?.cancel()
            try {
                val result = withTimeoutOrNull(timeoutMillis) { exchange(request, source) } ?: DecodeResult.Failed(DecodeFailure.TIMEOUT)
                if (result is DecodeResult.Failed && result.failure in LINK_FAILURES) releaseLink()
                result
            } finally {
                idleRelease = scope.launch {
                    delay(idleMillis)
                    lock.withLock { releaseLink() }
                }
            }
        }
    }

    /** One decode over the live link, binding one first when there is none. */
    private suspend fun exchange(request: DecodeRequest, source: ImageSource): DecodeResult {
        val current = liveLink() ?: return DecodeResult.Failed(DecodeFailure.UNAVAILABLE)
        val channel = try {
            current.start(request)
        } catch (e: IOException) {
            return DecodeResult.Failed(DecodeFailure.SERVICE_DIED)
        }
        // The pipe work blocks, so it runs outside this call's scope: a timeout or a death returns
        // at once, and closing the channel below ends the blocked read.
        val transfer = scope.async(ioDispatcher) { channel.use { transfer(it, request, source) } }
        try {
            return select {
                transfer.onAwait { it }
                current.death.onAwait { DecodeResult.Failed(DecodeFailure.SERVICE_DIED) }
            }
        } finally {
            if (!transfer.isCompleted) {
                // A timeout, a death or a caller that stopped waiting leaves the service with a
                // decode it may still be running, and only notices when it writes the reply.
                // One-way transactions to one Binder run one at a time, so the next decode would
                // wait behind it inside its own budget; unbinding ends that process instead.
                transfer.cancel()
                channel.close()
                releaseLink()
            }
        }
    }

    private suspend fun liveLink(): DecoderLink? {
        link?.let { current ->
            if (!current.death.isCompleted) return current
            releaseLink()
        }
        return connector.connect()?.also { link = it }
    }

    private fun releaseLink() {
        link?.release()
        link = null
    }

    /** Writes the encoded bytes, then reads and checks the reply. Blocks. */
    private fun transfer(channel: DecodeChannel, request: DecodeRequest, source: ImageSource): DecodeResult {
        send(source, channel.input)
        return try {
            receive(channel.output, request)
        } catch (e: IOException) {
            DecodeResult.Failed(DecodeFailure.SERVICE_DIED)
        }
    }

    /**
     * Copies [source] into [pipe] and closes it, which tells the service the input is complete.
     * The service stops reading at a cap and closes its end, which fails the write here; its
     * reply then says why, so that failure ends only the copy.
     */
    private fun send(source: ImageSource, pipe: OutputStream) {
        try {
            source.open().use { input ->
                val buffer = ByteArray(COPY_BUFFER)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) return
                    try {
                        pipe.write(buffer, 0, count)
                    } catch (e: IOException) {
                        return
                    }
                }
            }
        } finally {
            try {
                pipe.close()
            } catch (e: IOException) {
                // The service has closed its end already.
            }
        }
    }

    /** The reply in [reply], checked against [request] before the bitmap is allocated. */
    private fun receive(reply: InputStream, request: DecodeRequest): DecodeResult {
        val header = ReplyHeader.readFrom(reply) ?: return DecodeResult.Failed(DecodeFailure.SERVICE_DIED)
        header.failureFor(request)?.let { return DecodeResult.Failed(it) }
        val pixels = ByteArray(header.byteCount)
        if (!reply.readFully(pixels)) return DecodeResult.Failed(DecodeFailure.SERVICE_DIED)
        val bitmap = createBitmap(header.width, header.height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
        return DecodeResult.Decoded(bitmap)
    }

    companion object {
        /** How long one decode may take, from binding to the last pixel. */
        const val DECODE_TIMEOUT_MS = 5_000L

        /** How long the service stays bound after the last decode. */
        const val IDLE_RELEASE_MS = 30_000L

        private const val COPY_BUFFER = 64 * 1024

        /** Failures after which the bound process is not trusted again. */
        private val LINK_FAILURES = setOf(DecodeFailure.TIMEOUT, DecodeFailure.SERVICE_DIED, DecodeFailure.BAD_REPLY)
    }
}
