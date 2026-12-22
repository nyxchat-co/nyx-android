package com.nyx.nyxchat.data.network.interceptor

import com.nyx.nyxchat.data.tor.TorHttp
import okhttp3.Interceptor
import okhttp3.Response

/** Sends the same User-Agent on clearnet as through Tor, so a request does not name the app version or the platform. */
class FixedUserAgentInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(
        chain.request().newBuilder().header("User-Agent", TorHttp.USER_AGENT).build(),
    )
}
