package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** Where the relay object of a grant's [handle] is, for the one lane that asks. */
fun interface BlobRelayUrls {
    /** The URL of the relay object of [handle], or null when the lane gives none for it. */
    fun relayUrl(handle: String): HttpUrl?
}

/**
 * The URLs the app follows for a blob, and nothing else (`docs/protocols/attachments.md`, "Mediator control frames and transport", "Common client
 * rules", `relay`). A grant comes from the mediator, which the design does not trust with where the
 * app connects: the grant's `url` is only checked against `^/blob/v1/[A-Za-z0-9_-]{22}$`; its
 * handle is then resolved against the pinned mediator origin, so no host from a grant is ever used.
 * The one origin the app talks to for a blob is the mediator's, HTTPS and pinned; a mediator origin
 * that is not HTTPS gives no relay URL, so the relay is refused outright.
 *
 * @param mediatorOrigin the pinned mediator origin ([MediatorOriginConfig]), or null when the build
 *   could not resolve one
 */
@Singleton
class BlobUrlPolicy internal constructor(
    mediatorOrigin: String?,
) : BlobRelayUrls {
    @Inject
    constructor(originConfig: MediatorOriginConfig) : this(originConfig.origin)

    private val mediator: HttpUrl? = mediatorOrigin?.toHttpUrlOrNull()?.takeIf { it.isHttps }

    /**
     * `<mediator origin>/blob/v1/<handle>`, or null when [handle] breaks its pattern or the mediator
     * origin is missing or not HTTPS. The handle is checked before anything is built.
     */
    override fun relayUrl(handle: String): HttpUrl? {
        if (!isRelayHandle(handle)) return null
        val origin = mediator ?: return null
        return origin.newBuilder().encodedPath("$RELAY_PATH_PREFIX$handle").query(null).fragment(null).build()
    }

    /**
     * Whether a request to [url] may leave the app at all: HTTPS, to the mediator origin, by host
     * and port. The blob client's guard asks this before every request.
     */
    fun isAllowedOrigin(url: HttpUrl): Boolean = url.isHttps && mediator != null && url.host == mediator.host && url.port == mediator.port

    companion object {
        private const val RELAY_PATH_PREFIX = "/blob/v1/"

        private val RELAY_HANDLE = Regex("[A-Za-z0-9_-]{22}")
        private val RELAY_GRANT_URL = Regex("/blob/v1/([A-Za-z0-9_-]{22})")

        /** Whether [handle] is a relay handle: 22 characters of `[A-Za-z0-9_-]`. */
        fun isRelayHandle(handle: String): Boolean = RELAY_HANDLE.matches(handle)

        /** The handle a relay grant's `url` names, when the whole of it matches `^/blob/v1/[A-Za-z0-9_-]{22}$`; null otherwise. */
        fun relayHandleOf(grantUrl: String): String? = RELAY_GRANT_URL.matchEntire(grantUrl)?.groupValues?.get(1)
    }
}
