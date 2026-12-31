package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.push.PushStateStore
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.call.DismissToken
import com.nyx.nyxchat.domain.call.RingDismisser
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `POST /ring/v1/dismiss` on the mediator origin (`docs/protocols/calls.md`, "Ring dismiss"): the token of a ring that was declined
 * before its offer was read, and nothing else. It runs before the PIN, so it is built from the pinned client, the level and the push
 * state alone: no database, no Navia, no socket.
 *
 * Nothing is looked up or sent unless, at that moment, the level reads as Standard, chosen, with no raise under way, and this
 * install still holds its push registration: a sign-out and an erase drop it first. The request goes on a connection of its own,
 * follows no redirect, is never sent again and its answer is not read.
 */
@Singleton
class RingDismissClient @Inject constructor(
    private val client: dagger.Lazy<OkHttpClient>,
    private val origin: MediatorOriginConfig,
    private val route: MediatorRouteStore,
    private val push: PushStateStore,
    @IoDispatcher private val io: CoroutineDispatcher,
) : RingDismisser {
    override suspend fun dismiss(token: DismissToken) {
        try {
            withContext(io) { post(token) }
        } finally {
            token.wipe()
        }
    }

    private fun post(token: DismissToken) {
        try {
            if (!mayPost()) return
            val url = origin.origin?.toHttpUrlOrNull()?.newBuilder()?.encodedPath(PATH)?.build() ?: return
            val body = Base64.getUrlEncoder().withoutPadding().encode(token.bytes)
            try {
                ownClient().newCall(Request.Builder().url(url).post(Once(body)).build()).execute().close()
            } finally {
                body.fill(0)
            }
        } catch (e: Exception) {
            Logger.d(TAG, "Ring dismiss not sent (${e.javaClass.simpleName})")
        }
    }

    private fun mayPost(): Boolean {
        if (!route.isLevelChosen || route.level.value != PrivacyLevel.STANDARD || route.isRaisePending) return false
        val state = push.read()
        return state.on && !state.pendingLogoutCleanUp && state.currentKey != null
    }

    /** The app's client, with its pins, its Tor gate and its fixed User-Agent, on a connection nothing else is on. */
    private fun ownClient(): OkHttpClient = client.get().newBuilder()
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .build()

    /** A one-shot body is never sent again, whatever the answer, and never logged. */
    private class Once(private val bytes: ByteArray) : RequestBody() {
        override fun contentType(): MediaType? = null

        override fun contentLength(): Long = bytes.size.toLong()

        override fun isOneShot(): Boolean = true

        override fun writeTo(sink: BufferedSink) {
            sink.write(bytes)
        }
    }

    private companion object {
        const val TAG = "RingDismiss"
        const val PATH = "/ring/v1/dismiss"
        const val TIMEOUT_SECONDS = 4L
    }
}
