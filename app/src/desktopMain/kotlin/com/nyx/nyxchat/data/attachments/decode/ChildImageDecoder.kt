package com.nyx.nyxchat.data.attachments.decode

import com.nyx.nyxchat.data.storage.AppDirs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** A decoded picture, or why there is none. */
internal sealed interface PictureDecode {
    /** `width × height × 4` bytes of the first frame, as Skia keeps them: premultiplied, in sRGB. */
    class Pixels(val width: Int, val height: Int, val bytes: ByteArray) : PictureDecode

    data class Failed(val failure: DecodeFailure) : PictureDecode
}

/**
 * Decodes a peer's image in a child process (`docs/protocols/attachments.md`, "On the device"), as the isolated service does
 * on a phone with a service of its own: this process never runs a platform decoder on a peer's bytes. Each decode starts a
 * short-lived child ([DecodeChildLauncher]), writes the request and the bytes into its input, and reads a [ReplyHeader] and
 * the pixels from its output, checking the header against the request before it allocates them. The limits are the
 * phone's ([DecodeLimits]), and a decode without a whole reply after [DECODE_TIMEOUT_MS] fails with [DecodeFailure.TIMEOUT].
 * A child that dies or closes its pipe early fails it with [DecodeFailure.SERVICE_DIED]; the child is killed whatever the
 * outcome, and the next decode starts a new one. At most [MAX_CHILDREN] run at once. It holds no key and reads no store.
 */
@Singleton
class ChildImageDecoder internal constructor(
    private val start: () -> Process,
    private val timeoutMillis: Long,
) {
    @Inject
    constructor(dirs: AppDirs) : this(DecodeChildLauncher(File(dirs.cache, "decode"))::start, DECODE_TIMEOUT_MS)

    private val slots = Semaphore(MAX_CHILDREN)

    /** Decodes [encoded] for [request]; the caller wipes [encoded]. */
    internal suspend fun decode(encoded: ByteArray, request: DecodeRequest): PictureDecode {
        request.problem()?.failure?.let { return PictureDecode.Failed(it) }
        return slots.withPermit { withContext(Dispatchers.IO) { exchange(encoded, request) } }
    }

    private suspend fun exchange(encoded: ByteArray, request: DecodeRequest): PictureDecode = coroutineScope {
        val child = try {
            start()
        } catch (e: IOException) {
            return@coroutineScope PictureDecode.Failed(DecodeFailure.UNAVAILABLE)
        }
        try {
            val transfer = async(Dispatchers.IO) { transfer(child, encoded, request) }
            withTimeoutOrNull(timeoutMillis) { transfer.await() } ?: PictureDecode.Failed(DecodeFailure.TIMEOUT)
        } finally {
            child.destroyForcibly()
            child.inputStream.close()
        }
    }

    private fun transfer(child: Process, encoded: ByteArray, request: DecodeRequest): PictureDecode {
        try {
            child.outputStream.use { pipe ->
                try {
                    request.writeTo(pipe)
                    pipe.write(encoded)
                } catch (e: IOException) {
                    // The child stopped reading at a cap or died; its reply, or the lack of one, says which.
                }
            }
            val header = ReplyHeader.readFrom(child.inputStream) ?: return PictureDecode.Failed(DecodeFailure.SERVICE_DIED)
            header.failureFor(request)?.let { return PictureDecode.Failed(it) }
            val pixels = ByteArray(header.byteCount)
            if (!child.inputStream.readFully(pixels)) return PictureDecode.Failed(DecodeFailure.SERVICE_DIED)
            return PictureDecode.Pixels(header.width, header.height, pixels)
        } catch (e: IOException) {
            return PictureDecode.Failed(DecodeFailure.SERVICE_DIED)
        }
    }

    companion object {
        /** How long one decode may take, from starting the child to the last pixel. */
        const val DECODE_TIMEOUT_MS = 10_000L

        const val MAX_CHILDREN = 2
    }
}

internal fun DecodeRequest.writeTo(output: OutputStream) {
    DataOutputStream(output).run {
        writeInt(kind.code)
        writeInt(format.code)
        writeInt(targetWidth)
        writeInt(targetHeight)
        flush()
    }
}

/** The request at the start of [input], or null when it is short or names a kind or format this build does not know. */
internal fun DecodeRequest.Companion.readFrom(input: InputStream): DecodeRequest? {
    val data = DataInputStream(input)
    return try {
        val kind = DecodeKind.of(data.readInt())
        val format = ImageFormat.of(data.readInt())
        val width = data.readInt()
        val height = data.readInt()
        if (kind == null || format == null) null else DecodeRequest(kind, format, width, height)
    } catch (e: IOException) {
        null
    }
}
