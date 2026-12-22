package com.nyx.nyxchat.data.network

import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import dagger.Lazy
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether the mediator answers: `GET /health` on the mediator origin, over the app's pinned client
 * and nowhere else. This is the connectivity check's second opinion for a network the platform
 * has not validated; no third-party host is ever asked, so a probe names nothing but the server the
 * app talks to anyway. No redirect is followed, and only a `200` counts.
 *
 * A build with no mediator origin cannot probe: [isReachable] is false. While all chats go through
 * Tor the probe sends nothing and answers `true`: the mediator is not reached over the clearnet then,
 * so a `/health` answer would say nothing about the route in use, and the dial waits for Tor itself.
 */
@Singleton
class MediatorHealthProbe @Inject constructor(
    private val client: Lazy<OkHttpClient>,
    private val originConfig: MediatorOriginConfig,
    private val route: MediatorRouteStore,
) {
    /** `<mediator origin>/health`, or null when the build resolved no origin. */
    fun url(): HttpUrl? = originConfig.origin?.toHttpUrlOrNull()?.newBuilder()?.encodedPath(PATH_HEALTH)?.build()

    /** Blocking: one request on the calling thread, which a caller keeps off the main thread. */
    fun isReachable(timeoutMs: Int): Boolean {
        if (route.isTor) return true
        val url = url() ?: return false
        val call = client.get().newBuilder()
            .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
            .newCall(Request.Builder().url(url).get().build())
        return try {
            call.execute().use { it.code == HTTP_OK }
        } catch (e: IOException) {
            false
        }
    }

    private companion object {
        const val PATH_HEALTH = "/health"
        const val HTTP_OK = 200
    }
}
