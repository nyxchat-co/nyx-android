package com.nyx.nyxchat.data.network.security

import okhttp3.CertificatePinner
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Refuses a request to a host no pin names, before a connection is opened.
 *
 * OkHttp's [CertificatePinner] passes a host it holds no pin for, so on its own a client would be
 * fail-open: a host that is not in [CertificatePins], or an image URL a peer chose, would be
 * reached with the system trust store alone. As an application interceptor this runs ahead of the
 * connection, so no byte leaves for such a host. A client of a build that does not enforce pins
 * does not carry it.
 */
internal class PinnedHostGuard(private val pinner: CertificatePinner) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val host = chain.request().url.host
        if (pinner.findMatchingPins(host).isEmpty()) throw UnpinnedHostException()
        return chain.proceed(chain.request())
    }
}

/** [PinnedHostGuard] refused a request. The message names no host: it can reach a log line. */
internal class UnpinnedHostException : IOException("Request refused: no certificate pin names the host")
