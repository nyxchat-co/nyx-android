package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorEngineException
import com.nyx.nyxchat.data.tor.TorHold
import com.nyx.nyxchat.data.tor.TorNotRunningException
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.domain.tor.LevelNotChosenException
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the wake stream open (`GET /wake/v1/stream` over Tor, isolation key `nyx-wake`) and hands
 * every piece of it to [WakeHits]: for the stay-connected service while the app is closed, and for the
 * open app, which hears the keys that hit through [hits] and dials those mailboxes.
 * It redials with a doubling backoff and never gives up until cancelled. Like [WakeLogPass] it
 * opens no database, Navia or key.
 */
@Singleton
class WakeLogFollower internal constructor(
    private val tor: TorController,
    private val bridges: TorBridgeStore,
    private val client: WakeLogClient,
    private val wakeHits: WakeHits,
    private val store: WakeTagStore,
    private val clock: () -> Long,
) {
    @Inject
    constructor(
        tor: TorController,
        bridges: TorBridgeStore,
        client: WakeLogClient,
        wakeHits: WakeHits,
        store: WakeTagStore,
    ) : this(tor, bridges, client, wakeHits, store, System::currentTimeMillis)

    private val running = AtomicBoolean(false)

    /** Whether [follow] runs in this process. */
    val isRunning: Boolean get() = running.get()

    private val streamOpen = AtomicBoolean(false)

    /** Whether the stream is open now, as opposed to [follow] waiting for Tor or for its next try. */
    val isStreaming: Boolean get() = streamOpen.get()

    private val _hits = MutableSharedFlow<Set<String>>(extraBufferCapacity = HIT_BUFFER)

    /** The keys that hit in each piece of the log, as they come. A key that hit with no one listening stays in [WakeState.pending]. */
    val hits: SharedFlow<Set<String>> = _hits.asSharedFlow()

    /** Follows the stream until cancelled; a second call while one runs returns at once. */
    suspend fun follow() {
        if (!running.compareAndSet(false, true)) return
        try {
            var failures = 0
            while (true) {
                try {
                    // Each try takes the hold again: a session that ended may have let go of Tor since
                    tor.start(bridges::choice, TorHold.WAKE_STREAM)
                    val ready = withTimeoutOrNull(AppConstants.Mailbox.WAKE_TOR_READY_MS) { tor.status.first { it == TorStatus.Ready } }
                    if (ready == null) {
                        Logger.w(TAG, "Wake stream waited for Tor and tries again")
                    } else {
                        val today = clock() / DAY_MS
                        val cursor = store.read().cursor?.takeIf { it.day <= today + 1 }
                        var day = cursor?.day ?: today
                        var next = WakeLogPage.askFrom(cursor?.index ?: 0L)
                        streamOpen.set(true)
                        client.stream(day, next, failures).collect { page ->
                            // The first piece is the one asked for, each later one follows the last or opens the next day
                            if (!page.answers(day, next) && !(page.day == day + 1 && page.firstIndex == 0L)) throw IOException("The wake stream sent a piece out of order")
                            day = page.day
                            next = page.endIndex
                            failures = 0
                            val hit = wakeHits.apply(page)
                            if (hit.isNotEmpty()) _hits.emit(hit)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    Logger.w(TAG, "Wake stream ended: ${e.javaClass.simpleName} (${e.cause?.javaClass?.simpleName ?: "no cause"})${if (e.message?.startsWith("The wake stream") == true) ": " + e.message else ""}")
                } catch (e: TorNotRunningException) {
                    Logger.w(TAG, "Wake stream waits for Tor")
                } catch (e: LevelNotChosenException) {
                    Logger.w(TAG, "Wake stream waits for the person to pick a level")
                } catch (e: TorEngineException) {
                    Logger.w(TAG, "Wake stream not opened: ${e.code}")
                }
                streamOpen.set(false)
                failures++
                delay(backoff(failures))
            }
        } finally {
            running.set(false)
            streamOpen.set(false)
            withContext(NonCancellable) { tor.release(TorHold.WAKE_STREAM) }
        }
    }

    private fun backoff(failures: Int): Long {
        val doubled = AppConstants.Mailbox.WAKE_REDIAL_FIRST_MS shl (failures - 1).coerceIn(0, MAX_DOUBLINGS)
        return doubled.coerceAtMost(AppConstants.Mailbox.WAKE_REDIAL_MAX_MS)
    }

    private companion object {
        const val TAG = "WakeLogFollower"
        const val DAY_MS = 86_400_000L
        const val MAX_DOUBLINGS = 10
        const val HIT_BUFFER = 16
    }
}
