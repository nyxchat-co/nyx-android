package com.nyx.nyxchat.data.network.security

import okhttp3.CertificatePinner
import okhttp3.Request

/**
 * Whether the mediator socket may be dialled at [url] on a client that pins with a given
 * [CertificatePinner].
 *
 * OkHttp's pinner passes a host that no pin names, so on its own the socket would be fail-open: a
 * mediator host that lost its pins, or a build whose `BASE_URL_WEBSOCKET` names another one, would
 * be dialled with the system trust store alone. This rule closes that: the socket is dialled only
 * when the URL is `wss` (a `ws` URL carries the AUTH frame in the clear, pinned host or not) and
 * a pin names its host, as OkHttp matches a host against its pins. A URL that does not parse is
 * refused too.
 *
 * Debug builds pin nothing and may dial a local mediator, so [com.nyx.nyxchat.data.websocket.MediatorSocketDialer]
 * applies this rule only when it is told to require a pinned mediator, which a release build always does.
 */
internal object MediatorDialPolicy {

    /** Why [url] may not be dialled, or null when it may. The text names the host at most. */
    fun refusal(url: String, pinner: CertificatePinner): String? {
        // OkHttp reads a ws or wss URL as its http or https twin
        val parsed = try {
            Request.Builder().url(url).build().url
        } catch (e: IllegalArgumentException) {
            return "the URL is not valid"
        }
        if (!parsed.isHttps) return "${parsed.host} is not a wss URL"
        if (pinner.findMatchingPins(parsed.host).isEmpty()) return "no pin names ${parsed.host}"
        return null
    }
}
