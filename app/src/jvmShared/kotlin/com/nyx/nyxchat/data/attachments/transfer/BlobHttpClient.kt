package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.network.security.ClearnetGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.buffer
import okio.source
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException

/**
 * The blob transports' HTTP calls (`docs/protocols/attachments.md`, "Mediator control frames and transport"): one PUT of a byte range of an upload,
 * the status query of an upload, and one GET of a download from an offset. Each call is a single
 * attempt; resuming, chunk sizes, retries and the attachments protocol checks belong to the transfer layer.
 *
 * Every call works out its URL before anything is sent: a relay URL is built from a handle that
 * matches its pattern, by [BlobRelayUrls]: on the pinned mediator origin ([BlobUrlPolicy]) for the
 * main account, on an onion host ([OnionBlobUrls]) for a whistle account, whose client is
 * [com.nyx.nyxchat.data.tor.TorHttp]'s ([TorBlobTransfers]). The main account's [OkHttpClient] is its own
 * ([BlobHttpClientFactory]): pinned, limited to the mediator origin by [BlobHostGuard], no logging interceptor, no redirects, no cookies, no cache. A download is cut off
 * the moment it would pass what was granted: the object's `ct_size`, or the range asked for.
 * Bodies travel as they are (`Accept-Encoding: identity`), so no decompression stands between the
 * bytes counted and the bytes written.
 *
 * Every failure comes back as a result, and only a [CancellationException] is thrown; cancelling
 * the caller cancels the HTTP call. Nothing here logs, and no result, exception message or
 * [toString] carries a URL, a handle or a token.
 */
@Singleton
class BlobHttpClient internal constructor(
    private val client: OkHttpClient,
    private val urls: BlobRelayUrls,
) : BlobUploads,
    BlobDownloads {
    @Inject
    constructor(policy: BlobUrlPolicy, gate: ClearnetGate) : this(
        BlobHttpClientFactory.create(policy, BlobHttpClientFactory.pins(debug = BuildConfig.DEBUG), gate),
        policy,
    )

    /** The client, for tests that check how it is built. */
    internal val okHttpClient: OkHttpClient get() = client

    /**
     * Cancels every call in flight and closes the idle connections, as the route turns to Tor: a
     * transfer must not finish its range over the clearnet, nor a pooled connection stay open to it.
     */
    fun cancelInFlight() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }

    /**
     * PUTs bytes [offset] to `offset + length - 1` of the [ciphertextSize]-byte object, read from
     * the same range of [file], to the upload [target], with `Content-Range: bytes a-b/ct_size`.
     * A whole small object is one call with [offset] 0 and [length] [ciphertextSize].
     */
    override suspend fun put(target: BlobTarget, ciphertextSize: Long, file: File, offset: Long, length: Long): BlobPutResult {
        if (!isObjectSize(ciphertextSize) || offset < 0 || length < 1 || offset > ciphertextSize - length) {
            return BlobPutResult.Failed(BlobHttpFailure.BadRequest)
        }
        if (!file.isFile || file.length() < offset + length) return BlobPutResult.Failed(BlobHttpFailure.LocalIo)
        val url = relayUrl(target) ?: return BlobPutResult.Failed(BlobHttpFailure.Refused)
        val body = FileRangeBody(file, offset, length, OCTET_STREAM)
        val request = upload(url, target, body, "bytes $offset-${offset + length - 1}/$ciphertextSize")
        return execute(request, { BlobPutResult.Failed(it) }) { response -> putResult(response, ciphertextSize) }
            .also { result -> noteBlob(DiagCode.BLOB_UP, (result as? BlobPutResult.Failed)?.failure, length) }
    }

    /**
     * Asks the upload [target] how much of the [ciphertextSize]-byte object it holds: an empty
     * PUT with `Content-Range: bytes * /ct_size`.
     */
    override suspend fun queryUpload(target: BlobTarget, ciphertextSize: Long): BlobPutResult {
        if (!isObjectSize(ciphertextSize)) return BlobPutResult.Failed(BlobHttpFailure.BadRequest)
        val url = relayUrl(target) ?: return BlobPutResult.Failed(BlobHttpFailure.Refused)
        val request = upload(url, target, EMPTY_BODY, "bytes */$ciphertextSize")
        return execute(request, { BlobPutResult.Failed(it) }) { response -> putResult(response, ciphertextSize) }
    }

    /**
     * GETs the [ciphertextSize]-byte object [blobId] from the download [target], from [offset] on,
     * into [sink], and returns how many bytes it wrote.
     *
     * From offset 0 it asks for the whole object and takes a `200`. From any later offset it asks
     * for a range and takes only a `206` that starts there and names [ciphertextSize] as the total:
     * at most 8 MiB. A response longer than
     * what was asked for is refused by its `Content-Length` before a byte is read, and cut off the
     * moment it passes it otherwise; [sink] then holds at most what was asked for, and the result
     * is [BlobHttpFailure.TooLarge]. A shorter one is [BlobGetResult.Received] with what came.
     */
    override suspend fun get(target: BlobTarget, blobId: String, ciphertextSize: Long, offset: Long, sink: OutputStream): BlobGetResult {
        if (!isObjectSize(ciphertextSize) || offset < 0 || offset >= ciphertextSize) return BlobGetResult.Failed(BlobHttpFailure.BadRequest)
        val url = relayUrl(target) ?: return BlobGetResult.Failed(BlobHttpFailure.Refused)
        val end = minOf(offset + RELAY_MAX_RANGE_BYTES, ciphertextSize) - 1
        val ranged = offset > 0
        val request = Request.Builder()
            .url(url)
            .get()
            .header(HEADER_ACCEPT_ENCODING, IDENTITY)
            .apply {
                header(HEADER_AUTHORIZATION, bearer(target))
                if (ranged) header(HEADER_RANGE, "bytes=$offset-$end")
            }
            .build()
        return execute(request, { BlobGetResult.Failed(it) }) { response -> getResult(response, ciphertextSize, offset, end, ranged, sink) }
            .also { result -> noteBlob(DiagCode.BLOB_DOWN, (result as? BlobGetResult.Failed)?.failure, (result as? BlobGetResult.Received)?.bytes ?: 0L) }
    }

    /** The one diagnostic line of a blob call: how it ended, the status the relay answered, and the size's bucket. */
    private fun noteBlob(code: DiagCode, failure: BlobHttpFailure?, size: Long) {
        val outcome = when (failure) {
            null -> 0
            BlobHttpFailure.BadRequest -> 1
            BlobHttpFailure.Refused -> 2
            BlobHttpFailure.Tls -> 3
            BlobHttpFailure.Timeout -> 4
            BlobHttpFailure.Network -> 5
            BlobHttpFailure.LocalIo -> 6
            is BlobHttpFailure.Status -> 7
            BlobHttpFailure.TooLarge -> 8
            BlobHttpFailure.Malformed -> 9
        }
        DiagLog.event(code, DiagKey.OUTCOME to outcome, DiagKey.STATUS to ((failure as? BlobHttpFailure.Status)?.code ?: 0), DiagKey.SIZE to DiagLog.bucket(size))
    }

    /** The relay URL of [target], when its token can go into a header as it is. */
    private fun relayUrl(target: BlobTarget): HttpUrl? = when (target) {
        is BlobTarget.Relay -> urls.relayUrl(target.handle)?.takeIf { RELAY_TOKEN.matches(target.token) }
    }

    private fun bearer(target: BlobTarget): String = when (target) {
        is BlobTarget.Relay -> "Bearer ${target.token}"
    }

    private fun upload(url: HttpUrl, target: BlobTarget, body: RequestBody, contentRange: String): Request = Request.Builder()
        .url(url)
        .put(body)
        .header(HEADER_CONTENT_RANGE, contentRange)
        .header(HEADER_ACCEPT_ENCODING, IDENTITY)
        .header(HEADER_AUTHORIZATION, bearer(target))
        .build()

    /** `200` or `201` is complete; a `308` names what is stored by `Range: bytes=0-<last>`, or nothing by its absence. */
    private fun putResult(response: Response, ciphertextSize: Long): BlobPutResult = when (response.code) {
        HTTP_OK, HTTP_CREATED -> BlobPutResult.Complete
        HTTP_RESUME_INCOMPLETE -> {
            val range = response.header(HEADER_RANGE)
            if (range == null) {
                BlobPutResult.Incomplete(0)
            } else {
                val last = STORED_RANGE.matchEntire(range)?.groupValues?.get(1)?.toLongOrNull()
                if (last == null || last >= ciphertextSize) {
                    BlobPutResult.Failed(BlobHttpFailure.Malformed)
                } else {
                    BlobPutResult.Incomplete(last + 1)
                }
            }
        }
        else -> BlobPutResult.Failed(statusFailure(response))
    }

    private fun getResult(response: Response, ciphertextSize: Long, offset: Long, end: Long, ranged: Boolean, sink: OutputStream): BlobGetResult {
        val expected = if (ranged) HTTP_PARTIAL else HTTP_OK
        if (response.code != expected) {
            val misread = response.code == HTTP_OK || response.code == HTTP_PARTIAL
            return BlobGetResult.Failed(if (misread) BlobHttpFailure.Malformed else statusFailure(response))
        }
        val limit = if (ranged) {
            val served = SERVED_RANGE.matchEntire(response.header(HEADER_CONTENT_RANGE).orEmpty())?.groupValues
            val first = served?.get(1)?.toLongOrNull()
            val last = served?.get(2)?.toLongOrNull()
            val total = served?.get(3)?.toLongOrNull()
            if (first != offset || last == null || last < first || last > end || total != ciphertextSize) {
                return BlobGetResult.Failed(BlobHttpFailure.Malformed)
            }
            last - first + 1
        } else {
            ciphertextSize
        }
        if (response.body.contentLength() > limit) return BlobGetResult.Failed(BlobHttpFailure.TooLarge)
        return copyAtMost(response, limit, sink)
    }

    /** Copies at most [limit] bytes of the body into [sink], and fails as soon as one more byte is there. */
    private fun copyAtMost(response: Response, limit: Long, sink: OutputStream): BlobGetResult {
        val source = response.body.source()
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var written = 0L
        while (written < limit) {
            val read = source.read(buffer, 0, minOf(buffer.size.toLong(), limit - written).toInt())
            if (read == -1) break
            try {
                sink.write(buffer, 0, read)
            } catch (e: IOException) {
                throw SinkFailedException(e)
            }
            written += read
        }
        if (written == limit && !source.exhausted()) return BlobGetResult.Failed(BlobHttpFailure.TooLarge)
        return BlobGetResult.Received(written)
    }

    /**
     * Runs [request] on [Dispatchers.IO] and hands the response to [read]; maps every failure to
     * [failed]. Cancelling the caller cancels the call, which ends a read or a write in progress.
     */
    private suspend fun <T> execute(request: Request, failed: (BlobHttpFailure) -> T, read: (Response) -> T): T = coroutineScope {
        val call = client.newCall(request)
        // Unconfined and undispatched: it waits at once, and its cancellation runs on the cancelling
        // thread, whatever the caller's dispatcher is doing
        val canceller = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) {
                try {
                    call.execute().use(read)
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    failed(failureOf(e))
                }
            }
        } finally {
            canceller.cancel()
        }
    }

    /**
     * What [e] says went wrong. OkHttp tries a host's routes side by side and throws the first
     * route's failure with the others attached as suppressed exceptions, so a pin failure on the
     * IPv4 route can arrive behind a refused IPv6 one: the whole tree of causes and suppressed
     * exceptions is read, and a TLS failure anywhere in it wins.
     */
    private fun failureOf(e: IOException): BlobHttpFailure {
        val all = generateSequence(listOf<Throwable>(e)) { level -> level.flatMap { listOfNotNull(it.cause) + it.suppressed }.takeIf { it.isNotEmpty() } }
            .take(MAX_EXCEPTION_DEPTH)
            .flatten()
            .toList()
        return when {
            all.any { it is BlobHostRefusedException } -> BlobHttpFailure.Refused
            all.any { it is SinkFailedException || it is FileRangeBody.LocalReadException } -> BlobHttpFailure.LocalIo
            all.any { it is SSLException } -> BlobHttpFailure.Tls
            all.any { it is InterruptedIOException } -> BlobHttpFailure.Timeout
            else -> BlobHttpFailure.Network
        }
    }

    private fun statusFailure(response: Response) = BlobHttpFailure.Status(
        code = response.code,
        retryAfterSeconds = response.header(HEADER_RETRY_AFTER)?.takeIf { RETRY_AFTER.matches(it) }?.toLongOrNull(),
    )

    private fun isObjectSize(size: Long) = size in MIN_OBJECT_BYTES..MAX_OBJECT_BYTES

    /** A write to the caller's sink failed: the device, not the network. */
    private class SinkFailedException(cause: IOException) : IOException("Writing a download failed", cause)

    /** Bytes [offset] to `offset + length - 1` of [file], read as OkHttp writes the request. */
    private class FileRangeBody(
        private val file: File,
        private val offset: Long,
        private val length: Long,
        private val mediaType: MediaType?,
    ) : RequestBody() {
        override fun contentType(): MediaType? = mediaType

        override fun contentLength(): Long = length

        override fun writeTo(sink: BufferedSink) {
            val source = try {
                file.source().buffer().also { it.skip(offset) }
            } catch (e: IOException) {
                throw LocalReadException(e)
            }
            source.use {
                var remaining = length
                while (remaining > 0) {
                    val read = try {
                        it.read(sink.buffer, minOf(remaining, COPY_BUFFER_BYTES.toLong()))
                    } catch (e: IOException) {
                        throw LocalReadException(e)
                    }
                    if (read == -1L) throw LocalReadException(null)
                    remaining -= read
                    sink.emitCompleteSegments()
                }
            }
        }

        /** Reading the local file failed, or it ended early. */
        class LocalReadException(cause: IOException?) : IOException("Reading an upload failed", cause)
    }

    private companion object {
        const val HEADER_AUTHORIZATION = "Authorization"
        const val HEADER_CONTENT_RANGE = "Content-Range"
        const val HEADER_RANGE = "Range"
        const val HEADER_RETRY_AFTER = "Retry-After"
        const val HEADER_ACCEPT_ENCODING = "Accept-Encoding"
        const val IDENTITY = "identity"

        const val HTTP_OK = 200
        const val HTTP_CREATED = 201
        const val HTTP_PARTIAL = 206
        const val HTTP_RESUME_INCOMPLETE = 308

        /** The smallest object, an empty plaintext, and the largest, 100 MiB padded. */
        const val MIN_OBJECT_BYTES = 88L
        const val MAX_OBJECT_BYTES = 104_883_272L

        /** The largest range a relay GET asks for. */
        const val RELAY_MAX_RANGE_BYTES = 8L * 1024 * 1024

        const val COPY_BUFFER_BYTES = 64 * 1024

        /** How many levels of causes and suppressed exceptions [failureOf] reads; a cycle stops there. */
        const val MAX_EXCEPTION_DEPTH = 8

        val OCTET_STREAM = "application/octet-stream".toMediaType()
        val EMPTY_BODY = ByteArray(0).toRequestBody(null)

        /** A relay token: base64url of 32 bytes, 43 characters, safe in a header as it is. */
        val RELAY_TOKEN = Regex("[A-Za-z0-9_-]{43}")

        /** `Range: bytes=0-<last>` of a `308`. */
        val STORED_RANGE = Regex("bytes=0-([0-9]{1,15})")

        /** `Content-Range: bytes <first>-<last>/<total>` of a `206`. */
        val SERVED_RANGE = Regex("bytes ([0-9]{1,15})-([0-9]{1,15})/([0-9]{1,15})")

        /** `Retry-After` in whole seconds; an HTTP date is not read. */
        val RETRY_AFTER = Regex("[0-9]{1,9}")
    }
}

/** What one PUT of an upload came to (`docs/protocols/attachments.md`, "Mediator control frames and transport"). */
sealed interface BlobPutResult {
    /** The object is complete: `200` or `201`. */
    data object Complete : BlobPutResult

    /** The upload goes on from [persistedBytes], what a `308` says is stored. */
    data class Incomplete(val persistedBytes: Long) : BlobPutResult

    data class Failed(val failure: BlobHttpFailure) : BlobPutResult
}

/** What one GET of a download came to (`docs/protocols/attachments.md`, "Mediator control frames and transport"). */
sealed interface BlobGetResult {
    /** [bytes] were written to the sink, from the offset asked for; the response ended there. */
    data class Received(val bytes: Long) : BlobGetResult

    data class Failed(val failure: BlobHttpFailure) : BlobGetResult
}

/** Why a blob HTTP call failed. None of them names a URL, a handle or a token. */
sealed interface BlobHttpFailure {
    /** The arguments break the object's bounds; nothing was sent. */
    data object BadRequest : BlobHttpFailure

    /**
     * Nothing was sent: the URL is not one the app follows, the relay handle or token breaks its
     * pattern, the mediator origin is missing or not HTTPS, or the build enforces pins and the host
     * has none.
     */
    data object Refused : BlobHttpFailure

    /** TLS failed, a certificate chain that matched no pin included; no byte of the request was sent. */
    data object Tls : BlobHttpFailure

    /** A connect, read or write made no progress within its timeout. */
    data object Timeout : BlobHttpFailure

    /** Any other network failure. */
    data object Network : BlobHttpFailure

    /** Reading the upload's file, or writing the download to the sink, failed. */
    data object LocalIo : BlobHttpFailure

    /**
     * The host answered [code], which this call does not take as success: an error, or a redirect,
     * which is never followed. [retryAfterSeconds] is `Retry-After` in whole seconds, when it is one.
     */
    data class Status(val code: Int, val retryAfterSeconds: Long?) : BlobHttpFailure

    /** The response was longer than what was asked for, and was cut off. */
    data object TooLarge : BlobHttpFailure

    /**
     * A success the call cannot use: a `308` with a `Range` it cannot read, a `206` whose
     * `Content-Range` does not start at the offset or names another total, a `200` to a ranged GET.
     */
    data object Malformed : BlobHttpFailure
}
