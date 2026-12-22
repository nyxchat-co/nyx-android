package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorEngineException
import com.nyx.nyxchat.data.tor.TorHold
import com.nyx.nyxchat.data.tor.TorNotRunningException
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One read of the wake log by the closed app (`docs/protocols/mailboxes.md`, "The wake log"): start Tor with the saved
 * bridges, read the log from the cursor on the isolation key `nyx-wake`, match, notify and store the
 * hits and the cursor ([WakeHits]), stop Tor. It never authenticates and never opens the database,
 * Navia or a key: it is built from the Tor controller, the bridge choice, the log reader and the wake
 * store alone (`PrePinInjectionGraphTest`, `KeyFreeProcessStartTest`). While the stream is open it has
 * nothing to do; a stream that is only waiting for Tor does not stop it.
 */
@Singleton
class WakeLogPass internal constructor(
    private val tor: TorController,
    private val bridges: TorBridgeStore,
    private val reader: WakeLogReader,
    private val hits: WakeHits,
    private val store: WakeTagStore,
    private val follower: WakeLogFollower,
    private val clock: () -> Long,
) {
    @Inject
    constructor(
        tor: TorController,
        bridges: TorBridgeStore,
        reader: WakeLogReader,
        hits: WakeHits,
        store: WakeTagStore,
        follower: WakeLogFollower,
    ) : this(tor, bridges, reader, hits, store, follower, System::currentTimeMillis)

    /** True when the pass is done or has nothing to do; false when it should be tried again. */
    suspend fun run(): Boolean {
        if (store.read().slots.isEmpty() || follower.isStreaming) return true
        try {
            tor.start(bridges::choice, TorHold.WAKE)
            // A stall is a step of the ladder, not the end; only a phone with no network, or a route that did not even launch, ends the wait
            val ready = withTimeoutOrNull(AppConstants.Mailbox.WAKE_TOR_READY_MS) {
                combine(tor.status, tor.route) { status, route ->
                    when {
                        status == TorStatus.Ready -> true
                        route.offline || (status is TorStatus.Failed && route.via == null) -> false
                        else -> null
                    }
                }.first { it != null }
            }
            if (ready != true) return false
            return withTimeoutOrNull(AppConstants.Mailbox.WAKE_PASS_MAX_MS) { readLog() } != null
        } catch (e: IOException) {
            Logger.w(TAG, "Wake log not read: ${e.javaClass.simpleName}")
            return false
        } catch (e: TorNotRunningException) {
            return false
        } catch (e: TorEngineException) {
            Logger.w(TAG, "Wake log not read: ${e.code}")
            return false
        } finally {
            withContext(NonCancellable) { tor.release(TorHold.WAKE) }
        }
    }

    private suspend fun readLog(): Boolean {
        // A new day is read only a minute after midnight, when its first entries can be in the log
        val today = (clock() - DAY_SWITCH_DELAY_MS) / DAY_MS
        val first = maxOf(store.read().cursor?.takeIf { it.day <= today }?.day ?: today, today - (AppConstants.Mailbox.WAKE_RETENTION_DAYS - 1))
        for (day in first..today) {
            var from = WakeLogPage.askFrom(store.read().cursor?.takeIf { it.day == day }?.index ?: 0L)
            while (true) {
                val page = reader.page(day, from) ?: break
                if (!page.answers(day, from)) throw IOException("The wake log answered another piece than the one asked for")
                hits.apply(page)
                if (page.entries.isEmpty()) break
                from = page.endIndex
            }
        }
        return true
    }

    private companion object {
        const val TAG = "WakeLogPass"
        const val DAY_MS = 86_400_000L
        const val DAY_SWITCH_DELAY_MS = 60_000L
    }
}
