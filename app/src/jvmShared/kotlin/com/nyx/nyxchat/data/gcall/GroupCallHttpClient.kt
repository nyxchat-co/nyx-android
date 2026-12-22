package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.network.security.ClearnetGate
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The [OkHttpClient] LiveKit uses for the signalling WebSocket and its HTTP calls. It carries the [ClearnetGate], so
 * while the main account's route is Tor a group call sends nothing over the clearnet. It has no logging interceptor:
 * the grant's token travels in the signalling URL.
 */
@Singleton
class GroupCallHttpClient @Inject constructor(private val gate: ClearnetGate) {

    fun create(): OkHttpClient = OkHttpClient.Builder().addInterceptor(gate).build()
}
