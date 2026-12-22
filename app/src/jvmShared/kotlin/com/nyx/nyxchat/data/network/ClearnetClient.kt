package com.nyx.nyxchat.data.network

import com.nyx.nyxchat.data.network.interceptor.FixedUserAgentInterceptor
import com.nyx.nyxchat.data.network.interceptor.LoggingInterceptor
import com.nyx.nyxchat.data.network.security.CertificatePins
import com.nyx.nyxchat.data.network.security.ClearnetGate
import com.nyx.nyxchat.data.network.security.PinnedHostGuard
import com.nyx.nyxchat.data.tor.NoOnionDns
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * The app's shared client. A release build pins every host of [CertificatePins] with all its
 * pins, whatever the device clock says, and [PinnedHostGuard] refuses any host no pin names, so
 * there is no unpinned way out of this client. A debug build pins only a config that asks for
 * it (`enforceInDebug`) and may dial a local mediator, and is the only build that logs
 * requests ([LoggingInterceptor]). The [gate] is the first interceptor: while the route is Tor
 * the client sends nothing, whatever the build.
 */
fun clearnetClient(debug: Boolean, gate: ClearnetGate): OkHttpClient {
    val builder =
        OkHttpClient.Builder()
            .connectTimeout(NetworkConfig.CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(NetworkConfig.READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(NetworkConfig.WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .pingInterval(30, TimeUnit.SECONDS) // Send ping every 30s to keep connection alive
            .retryOnConnectionFailure(true) // Automatically retry on connection failures
            // No .onion name goes to the system resolver: whistles reach their onion host through TorHttp only
            .dns(NoOnionDns())

    builder.addInterceptor(gate)

    val pinner = CertificatePins.pinnerFor(debug)
    builder.certificatePinner(pinner)
    if (!debug) builder.addInterceptor(PinnedHostGuard(pinner))

    if (debug) builder.addInterceptor(LoggingInterceptor())

    builder.addInterceptor(FixedUserAgentInterceptor())

    return builder.build()
}
