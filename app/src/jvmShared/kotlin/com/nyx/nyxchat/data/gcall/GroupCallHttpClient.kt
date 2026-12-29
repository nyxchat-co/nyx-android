package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.network.security.ClearnetGate
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The [OkHttpClient] LiveKit uses for the signalling WebSocket and its HTTP calls of one call. While the main account's
 * route is Tor the [ClearnetGate] refuses its requests, except those of a call whose IP sheet the person confirmed, for as
 * long as that call lasts (`docs/protocols/group-calls.md`, "Levels"). No connection is kept idle, so none outlives the
 * call. It has no logging interceptor: the grant's token travels in the signalling URL.
 */
@Singleton
class GroupCallHttpClient @Inject constructor(private val gate: ClearnetGate) {

    /** @param confirmed asked at every request: whether the call this client is for was confirmed and still lasts */
    fun create(confirmed: () -> Boolean): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain -> if (confirmed()) chain.proceed(chain.request()) else gate.intercept(chain) }
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .build()
}
