package com.nyx.nyxchat.data.network.security

import com.nyx.nyxchat.data.tor.MediatorRouteStore
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import javax.inject.Inject

/**
 * Refuses every request of a clearnet client while the main account's route is Tor ("Use Tor for
 * all chats", `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"). As an application interceptor it runs ahead of the
 * connection and also ahead of a WebSocket upgrade, so no byte, and no DNS lookup, leaves for any
 * host. Each clearnet client of the app carries one: the shared client (the mediator socket and the
 * health probe), the blob client and the link-preview client. The client of a group call asks it too, unless the
 * person confirmed the IP sheet for that call ([com.nyx.nyxchat.data.gcall.GroupCallHttpClient]). The Tor clients of
 * [com.nyx.nyxchat.data.tor.TorHttp] do not, since they never leave except through Tor.
 *
 * It asks [MediatorRouteStore] at every request, so a client built before the person turned the
 * route on stops with the turning, and an unreadable setting counts as on ([MediatorRouteStore]).
 * A connection a client already holds open is not a request: the turning closes the pools of the
 * clients ([com.nyx.nyxchat.data.tor.MediatorRouteController]), so none stays open to a clearnet host.
 * A request it refuses is no reason to try another route: the socket waits for Tor, a transfer
 * stays queued, and nothing falls back.
 *
 * @param torRoute whether the route is Tor now
 */
class ClearnetGate(private val torRoute: () -> Boolean) : Interceptor {

    @Inject
    constructor(route: MediatorRouteStore) : this({ route.isTor })

    override fun intercept(chain: Interceptor.Chain): Response {
        if (torRoute()) throw ClearnetRefusedException()
        return chain.proceed(chain.request())
    }
}

/** [ClearnetGate] refused a request. The message names no host: it can reach a log line. */
class ClearnetRefusedException : IOException("Request refused: all chats go through Tor")
