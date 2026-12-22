package com.nyx.nyxchat.data.directory

import java.net.URI
import java.net.URISyntaxException

/**
 * Derives the mediator's HTTP origin from the WebSocket URL the app is already configured with.
 *
 * There is deliberately only one host in the configuration. `BuildConfig.BASE_URL_WEBSOCKET`
 * (`wss://host[:port]/ws`) is already certificate-pinned and already the mediator, and the signed
 * directory plus every organisation logo are served from that same origin
 * (`docs/protocols/whistles.md`, "Signed directory"). Adding a second configurable base URL would let a build
 * point logos and directory at a host the pinning does not cover.
 *
 * The path is dropped on purpose: `/ws` is the socket endpoint, and the directory lives at
 * `/orgs` on the origin.
 */
object MediatorOrigin {

    /**
     * `wss://host[:port]/ws` → `https://host[:port]`, `ws://…` → `http://…`.
     *
     * The result never carries a trailing slash, so callers concatenate `"/orgs"` directly.
     *
     * @throws IllegalArgumentException when [webSocketUrl] is blank, has no host, or uses a
     * scheme other than ws/wss (http/https are accepted as-is so a misconfigured but harmless
     * value still resolves).
     */
    fun fromWebSocketUrl(webSocketUrl: String): String {
        val trimmed = webSocketUrl.trim()
        require(trimmed.isNotEmpty()) { "WebSocket URL is not configured" }

        val uri = try {
            URI(trimmed)
        } catch (e: URISyntaxException) {
            throw IllegalArgumentException("WebSocket URL is not a valid URI", e)
        }

        val scheme = when (uri.scheme?.lowercase()) {
            "wss", "https" -> "https"
            "ws", "http" -> "http"
            else -> throw IllegalArgumentException("Unsupported WebSocket scheme")
        }

        val host = uri.host?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("WebSocket URL has no host")

        return if (uri.port == -1) "$scheme://$host" else "$scheme://$host:${uri.port}"
    }

    /**
     * True when the origin of [endpoint], the service endpoint of a DID document, is [origin], the
     * mediator origin of this build: the same scheme, host and port, compared without case and with
     * a default port written out or left off alike. The path is not part of an origin and is
     * ignored, and a WebSocket scheme stands for its HTTP one (`ws` for `http`, `wss` for `https`),
     * as in [fromWebSocketUrl]: the organisation gateway writes its DIDs' endpoint as the
     * mediator's socket URL (`wss://host/ws`), Android and iOS as the bare `https://host`. An
     * endpoint with a query, a fragment or user info never matches, and neither does anything when
     * [origin] is null, a build whose mediator did not resolve.
     */
    fun matches(endpoint: String, origin: String?): Boolean {
        if (origin == null) return false
        val ours = originParts(origin) ?: return false
        val theirs = originParts(endpoint) ?: return false
        return ours == theirs
    }

    /** HTTP scheme, host and effective port of the origin of [value], or null when it names none a DID endpoint may. */
    private fun originParts(value: String): Triple<String, String, Int>? {
        val uri = try {
            URI(value.trim())
        } catch (e: URISyntaxException) {
            return null
        }
        val scheme = when (uri.scheme?.lowercase()) {
            "https", "wss" -> "https"
            "http", "ws" -> "http"
            else -> return null
        }
        val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        val port = when {
            uri.port != -1 -> uri.port
            scheme == "https" -> 443
            else -> 80
        }
        return Triple(scheme, host, port)
    }
}

/**
 * The mediator origin this build resolved, or null when it could not be resolved.
 *
 * A holder rather than a bare nullable `String` binding, and deliberately not something that
 * throws from a Hilt `@Provides`: `BASE_URL_WEBSOCKET` comes from a gitignored `.env`, so a
 * checkout without one would otherwise take down the whole dependency graph — every screen,
 * including the ones that have nothing to do with whistles — at the first injection. A null origin
 * degrades to "the directory is unavailable", which is a state the UI already handles.
 */
data class MediatorOriginConfig(val origin: String?)
