package com.nyx.nyxchat.data.linkpreview

import android.graphics.Bitmap
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.data.attachments.decode.DecodeKind
import com.nyx.nyxchat.data.attachments.decode.DecodeResult
import com.nyx.nyxchat.data.attachments.decode.ImageFormat
import com.nyx.nyxchat.data.attachments.decode.ImageSource
import com.nyx.nyxchat.data.attachments.decode.IsolatedImageDecoder
import com.nyx.nyxchat.data.attachments.media.ThumbnailOutcome
import com.nyx.nyxchat.data.attachments.media.Thumbnailer
import com.nyx.nyxchat.data.network.ClearnetTraffic
import com.nyx.nyxchat.data.network.security.ClearnetGate
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSource
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.LinkPreviewCodec
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Proxy
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resumeWithException

/**
 * Where a link preview may be fetched from (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"): an https URL on port 443,
 * with no user info and a host name, never an address. A host whose last label does not start with
 * a letter (`127.0.0.1`, `2130706433`, `0x7f.1`, `[::1]`) is an address in some spelling, and one
 * with no dot is a name only a local network knows; both are refused here, and [GuardedDns] checks
 * what any other name resolves to.
 *
 * @param port the only port allowed; 443 outside tests.
 * @param allowSingleLabelHost whether `localhost` is a host; false outside tests.
 */
internal class LinkUrlPolicy(private val port: Int = HTTPS_PORT, private val allowSingleLabelHost: Boolean = false) {

    fun allows(url: HttpUrl): Boolean {
        if (url.scheme != "https" || url.port != port) return false
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        val host = url.host
        if (host.isEmpty() || host.contains(':')) return false
        val lastDot = host.lastIndexOf('.')
        if (lastDot < 0) return allowSingleLabelHost && host[0].isAsciiLetter()
        val tld = host.substring(lastDot + 1)
        return tld.isNotEmpty() && tld[0].isAsciiLetter()
    }

    private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'

    companion object {
        const val HTTPS_PORT = 443
    }
}

/**
 * Builds a link preview from a page: the sender's phone fetches it, once, when the user types a
 * link (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). Receivers never call this.
 *
 * Every error is a null: no preview, and the message goes as plain text. Nothing here logs a URL,
 * a title or any of the page.
 *
 * - **Its own client** ([newClient]): no redirect followed by OkHttp, no cookies, no cache, no
 *   logging, [GuardedDns] resolving, connect and read 5 s, the whole call 10 s. It shares nothing
 *   with the app's client, whose interceptors log URLs.
 * - **The URL**: [LinkUrlPolicy], for the page, for every redirect and for the image. At most
 *   [MAX_REDIRECTS] redirects are followed, by hand, each one re-checked; a fourth is refused.
 * - **The request**: a GET with [USER_AGENT], `Cache-Control: no-cache` for the page, and no other header of ours.
 * - **The page**: a 200 of `text/html` or `application/xhtml+xml`, read to at most
 *   [MAX_HTML_BYTES] while streaming (the rest is not read), decoded as the header says, else the
 *   `<meta charset>`, else UTF-8, and scanned by [HeadTagScanner].
 * - **The image**: the page's `og:image` and its kin, an absolute https URL under the same
 *   policy, a 200 whose type is an image, read to at most [MAX_IMAGE_BYTES] while streaming (one byte more
 *   drops the image, and the preview goes without one). Its bytes must sniff as JPEG, PNG or
 *   WebP, are decoded only in the isolated process, and come out as a [Thumbnailer.forLinkPreview] JPEG.
 */
@Singleton
class LinkPreviewFetcher internal constructor(
    private val client: OkHttpClient,
    private val policy: LinkUrlPolicy,
    private val makeThumb: suspend (ByteArray) -> ByteArray?,
    private val ioDispatcher: CoroutineDispatcher,
) : LinkPreviewSource,
    ClearnetTraffic {

    @Inject
    constructor(
        decoder: Lazy<IsolatedImageDecoder>,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        gate: ClearnetGate,
    ) : this(
        client = newClient(gate),
        policy = LinkUrlPolicy(),
        makeThumb = { bytes -> thumbnailOf(bytes) { source -> decoder.get().decode(source, DecodeKind.IMAGE, THUMB_BOX, THUMB_BOX) } },
        ioDispatcher = ioDispatcher,
    )

    /**
     * Cancels the fetch in flight and closes the idle connections, as the route turns to Tor: a page
     * must not finish loading over the clearnet, nor a pooled connection stay open to it.
     */
    override fun cancelInFlight() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }

    /** The preview of [url], or null when there is none to make. */
    override suspend fun fetch(url: String): LinkPreview? {
        if (!LinkPreviewCodec.isPreviewableUrl(url)) return null
        val start = url.toHttpUrlOrNull()?.takeIf(policy::allows) ?: return null
        return try {
            withTimeoutOrNull(TOTAL_TIMEOUT_MS) { withContext(ioDispatcher) { build(url, start) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun build(url: String, start: HttpUrl): LinkPreview? {
        val html = get(start, page = true, ::readPage) ?: return null
        val meta = HeadTagScanner.scan(html)
        val title = meta.title ?: return null
        val thumb = meta.image?.toHttpUrlOrNull()?.takeIf(policy::allows)?.let { image ->
            try {
                get(image, page = false, ::readImage)?.let { makeThumb(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A picture that cannot be had is no reason to lose the title
                null
            }
        }
        return LinkPreview(url = url, title = title, description = meta.description, thumb = thumb)
    }

    /** GETs [start], following redirects by hand, and hands the 200's [read] result back; null for anything else. */
    private suspend fun <T : Any> get(start: HttpUrl, page: Boolean, read: (Response) -> T?): T? {
        var current = start
        var redirects = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val request = Request.Builder()
                .url(current)
                .get()
                .header("User-Agent", USER_AGENT)
                .apply { if (page) header("Cache-Control", "no-cache") }
                .build()
            val response = client.newCall(request).await()
            val next: HttpUrl? = response.use {
                if (it.code in REDIRECT_CODES) {
                    it.header("Location")?.let { location -> it.request.url.resolve(location) } ?: return null
                } else {
                    return read(it)
                }
            }
            if (next == null || redirects >= MAX_REDIRECTS || !policy.allows(next)) return null
            redirects++
            current = next
        }
    }

    private fun readPage(response: Response): String? {
        if (response.code != HTTP_OK) return null
        val type = response.body.contentType() ?: return null
        val isHtml = (type.type == "text" && type.subtype == "html") || (type.type == "application" && type.subtype == "xhtml+xml")
        if (!isHtml) return null
        val bytes = readAtMost(response.body.source(), MAX_HTML_BYTES, failOnMore = false) ?: return null
        val charset = type.charset() ?: HeadTagScanner.sniffCharset(bytes)?.let(::charsetOrNull) ?: Charsets.UTF_8
        return String(bytes, charset)
    }

    private fun readImage(response: Response): ByteArray? {
        if (response.code != HTTP_OK) return null
        val type = response.body.contentType() ?: return null
        if (type.type != "image") return null
        if (response.body.contentLength() > MAX_IMAGE_BYTES) return null
        return readAtMost(response.body.source(), MAX_IMAGE_BYTES, failOnMore = true)
    }

    private fun charsetOrNull(name: String): Charset? = try {
        Charset.forName(name)
    } catch (e: IllegalArgumentException) {
        null
    }

    companion object {
        /** Redirects followed, by hand. */
        const val MAX_REDIRECTS = 3

        /** The most of a page read: 512 KiB. The rest is never read. */
        const val MAX_HTML_BYTES = 512 * 1024

        /** The most of an image read: 2 MiB. One byte more drops the image. */
        const val MAX_IMAGE_BYTES = 2 * 1024 * 1024

        /** Longest a whole fetch, page, redirects and image, may take. */
        const val TOTAL_TIMEOUT_MS = 25_000L

        const val CONNECT_TIMEOUT_MS = 5_000L
        const val READ_TIMEOUT_MS = 5_000L
        const val CALL_TIMEOUT_MS = 10_000L

        private const val THUMB_BOX = 256
        private const val HTTP_OK = 200
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        /**
         * X, YouTube, TikTok and Reddit put their title and picture in the page only for a preview client
         * they know. Signal for Android sends the same headers, so the request does not single out Nyx.
         */
        private const val USER_AGENT = "WhatsApp/2"
        private const val COPY_BUFFER_BYTES = 8 * 1024

        /**
         * The fetcher's own client: [builder] with the rules above. Whatever interceptors
         * [builder] carries are dropped; tests pass one that trusts a local server. [gate] stops
         * every request while the main account's route is Tor.
         */
        internal fun newClient(gate: ClearnetGate, dns: Dns = GuardedDns(), builder: OkHttpClient.Builder = OkHttpClient.Builder()): OkHttpClient {
            builder.interceptors().clear()
            builder.networkInterceptors().clear()
            return builder
                .addInterceptor(gate)
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .cookieJar(CookieJar.NO_COOKIES)
                .cache(null)
                .dns(dns)
                .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .writeTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()
        }

        /**
         * Reads at most [limit] bytes of [source]. With [failOnMore], one byte past the limit makes
         * the result null; without it the rest is simply left unread.
         */
        internal fun readAtMost(source: BufferedSource, limit: Int, failOnMore: Boolean): ByteArray? {
            val out = ByteArrayOutputStream(minOf(limit, COPY_BUFFER_BYTES * 4))
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            var total = 0
            while (total < limit) {
                val read = source.read(buffer, 0, minOf(buffer.size, limit - total))
                if (read == -1) return out.toByteArray()
                out.write(buffer, 0, read)
                total += read
            }
            if (failOnMore && !source.exhausted()) return null
            return out.toByteArray()
        }

        /**
         * The JPEG thumbnail of a fetched picture: [bytes] must sniff as JPEG, PNG or WebP (the
         * photos of X), are decoded by [decode] (the isolated process) and re-encoded by [Thumbnailer.forLinkPreview]. Null when
         * any step refuses.
         */
        internal suspend fun thumbnailOf(bytes: ByteArray, decode: suspend (ImageSource) -> DecodeResult): ByteArray? {
            val source = when (MediaSniffer.sniff(bytes)) {
                SniffedType.WEBP -> ImageSource.sniffed(ImageFormat.WEBP) { ByteArrayInputStream(bytes) }
                else -> ImageSource.of(bytes) ?: return null
            }
            val bitmap: Bitmap = (decode(source) as? DecodeResult.Decoded)?.bitmap ?: return null
            return try {
                (Thumbnailer.forLinkPreview().thumbnail(bitmap) as? ThumbnailOutcome.Made)?.jpeg
            } finally {
                bitmap.recycle()
            }
        }
    }
}

/** The response of this call; cancelling the coroutine cancels the call. */
private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response) { response.close() }
            }
        },
    )
}
