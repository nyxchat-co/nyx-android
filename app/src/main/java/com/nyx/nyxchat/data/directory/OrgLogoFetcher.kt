@file:OptIn(ExperimentalCoilApi::class)

package com.nyx.nyxchat.data.directory

import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.model.OrgLogoRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.Buffer
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coil's fetcher factory for [OrgLogoRef]: an organisation's logo, fetched the way nothing else in
 * the app is fetched.
 *
 * The logo bytes are not signed (`docs/protocols/whistles.md`, "Signed directory"), so what arrives is untrusted, and
 * a request for one names the organisation the device is looking at. So:
 * - **Where.** The directory lists a logo as a URL, and only an `https` URL at the mediator origin
 *   ([MediatorOriginConfig]) is taken; any other URL fails the request before a connection opens.
 *   The request itself goes over Tor to the mediator's onion service ([DirectoryTransport]), by the
 *   path of that URL: never to the mediator's clearnet host from the phone's own address, which
 *   would show the mediator the organisation next to the address a whistle connects from.
 * - **No redirect.** None is followed; a `3xx` is a failure.
 * - **Size.** At most [MAX_BYTES]: a `Content-Length` over it is refused before a byte is read, and
 *   a body is read no further than one byte past it.
 * - **Format.** JPEG or PNG by the first bytes, whatever `Content-Type` says; anything else is
 *   refused before it reaches a decoder.
 * - **Nothing kept.** The result is never offered to Coil's disk cache, and the loader has none.
 * - **Missing logos.** The directory publishes a `logo_url` for every organisation, so a `404` is
 *   normal: the URL is remembered in memory ([OrgLogoMisses]) and asked for once, not once per
 *   appearance of its row, until the app lock or a refresh of the directory forgets it. Nothing about it is written anywhere.
 *
 * The transport is reached through [dagger.Lazy], so building this builds no client.
 */
@Singleton
class OrgLogoFetcher @Inject constructor(
    private val transport: dagger.Lazy<DirectoryTransport>,
    private val originConfig: MediatorOriginConfig,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val misses: OrgLogoMisses = OrgLogoMisses(),
) : Fetcher.Factory<OrgLogoRef> {

    override fun create(data: OrgLogoRef, options: Options, imageLoader: ImageLoader): Fetcher = object : Fetcher {
        override suspend fun fetch(): FetchResult = withContext(ioDispatcher) { fetchLogo(data.url, options) }
    }

    private suspend fun fetchLogo(url: String, options: Options): SourceFetchResult {
        val target = allowedUrl(url) ?: throw OrgLogoException(OrgLogoException.Reason.REFUSED)
        if (url in misses) throw OrgLogoException(OrgLogoException.Reason.STATUS)
        val path = target.encodedPath + (target.encodedQuery?.let { "?$it" } ?: "")
        return transport.get().get(path, mapOf(HEADER_ACCEPT to ACCEPTED)) { response ->
            if (response.code == HTTP_NOT_FOUND) misses.add(url)
            if (response.code != HTTP_OK) throw OrgLogoException(OrgLogoException.Reason.STATUS)
            val body = response.body
            if (body.contentLength() > MAX_BYTES) throw OrgLogoException(OrgLogoException.Reason.TOO_LARGE)
            val source = body.source()
            if (source.request(MAX_BYTES + 1)) throw OrgLogoException(OrgLogoException.Reason.TOO_LARGE)
            val bytes = source.readByteArray()
            val type = MediaSniffer.sniff(bytes)
            if (type != SniffedType.JPEG && type != SniffedType.PNG) throw OrgLogoException(OrgLogoException.Reason.FORMAT)
            SourceFetchResult(
                source = ImageSource(Buffer().write(bytes), options.fileSystem),
                mimeType = type.mediaType,
                dataSource = DataSource.NETWORK,
            )
        }
    }

    /** [url] as the directory wrote it when it is `https` on the mediator origin, host and port; null otherwise. */
    private fun allowedUrl(url: String): HttpUrl? {
        val origin = originConfig.origin?.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return null
        val parsed = url.toHttpUrlOrNull() ?: return null
        return parsed.takeIf { it.isHttps && it.host == origin.host && it.port == origin.port }
    }

    companion object {
        /** The most a logo may be: 256 KiB. */
        const val MAX_BYTES = 256L * 1024

        private const val HEADER_ACCEPT = "Accept"
        private const val ACCEPTED = "image/jpeg, image/png"
        private const val HTTP_OK = 200
        private const val HTTP_NOT_FOUND = 404
    }
}

/** Why a logo was not shown. The message is the reason only, never the URL. */
class OrgLogoException(val reason: Reason) : IOException(reason.name) {
    enum class Reason {
        /** The URL is not `https` on the mediator origin. */
        REFUSED,

        /** Anything but a `200`: a redirect included. */
        STATUS,

        /** More than [OrgLogoFetcher.MAX_BYTES]. */
        TOO_LARGE,

        /** Not a JPEG or a PNG. */
        FORMAT,
    }
}

/** The memory cache key of an organisation logo: its URL. */
internal object OrgLogoKeyer : Keyer<OrgLogoRef> {
    override fun key(data: OrgLogoRef, options: Options): String = "nyx-org-logo:${data.url}"
}
