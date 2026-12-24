package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.websocket.MainSocketSettler
import com.nyx.nyxchat.domain.websocket.usecase.MainSocketDemand
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.random.Random

/**
 * The one main connection a day that a phone at Maximum makes for what only waits on it
 * ([MainSocketDemand.draining]). Its time is drawn at random and kept in the [WakeTagStore], so a
 * restart neither forgets nor repeats it. One that came due while the app was closed is made once
 * the app is open, a random while after that and so apart from the mailbox links.
 */
class DailyMainDial(
    private val store: WakeTagStore,
    private val maxAnonymity: MaxAnonymityMode,
    private val demand: dagger.Lazy<MainSocketDemand>,
    private val settle: dagger.Lazy<MainSocketSettler>,
    private val webSocket: WebSocketRepository,
    private val routing: dagger.Lazy<MediatorRoutingRepository>,
    private val io: CoroutineDispatcher,
    private val clock: () -> Long,
    private val random: Random,
) {
    @Inject
    constructor(
        store: WakeTagStore,
        maxAnonymity: MaxAnonymityMode,
        demand: dagger.Lazy<MainSocketDemand>,
        settle: dagger.Lazy<MainSocketSettler>,
        webSocket: WebSocketRepository,
        routing: dagger.Lazy<MediatorRoutingRepository>,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(store, maxAnonymity, demand, settle, webSocket, routing, io, System::currentTimeMillis, Random.Default)

    /** Runs until the caller cancels it. */
    suspend fun run() {
        while (true) {
            val wait = if (maxAnonymity.isOn()) dueAt() - clock() else CHECK_MS
            if (wait > 0) {
                delay(minOf(wait, CHECK_MS))
            } else {
                val late = routing.get().waitingReceiveDids(AppConstants.Invite.PENDING_REQUEST_TTL_MS - AppConstants.Mailbox.MAIN_DIAL_LATE_MS).isNotEmpty()
                val most = if (late) AppConstants.Mailbox.MAIN_DIAL_APART_LATE_MS else AppConstants.Mailbox.MAIN_DIAL_APART_MAX_MS
                delay(random.nextLong(AppConstants.Mailbox.MAIN_DIAL_APART_MIN_MS, most))
                connectOnce()
            }
        }
    }

    /** The stored time, or a new one when there is none or the clock was set back past it. */
    private suspend fun dueAt(): Long {
        val stored = withContext(io) { store.read().mainDialAt }
        return if (stored in 1..clock() + AppConstants.Mailbox.MAIN_DIAL_GAP_MAX_MS) stored else dueIn(gap())
    }

    private suspend fun connectOnce() {
        // Before the dial, so an app that dies in the middle of it does not dial at every start
        dueIn(AppConstants.Mailbox.MAIN_DIAL_RETRY_MS)
        demand.get().draining = true
        try {
            if (!demand.get()()) {
                dueIn(gap())
                return
            }
            settle.get()()
            if (webSocket.awaitConnected(AppConstants.Mailbox.MAIN_DIAL_WAIT_MS)) {
                dueIn(gap())
                delay(AppConstants.Mailbox.MAIN_DIAL_HOLD_MS)
            }
        } finally {
            demand.get().draining = false
        }
        settle.get()()
    }

    private suspend fun dueIn(ms: Long): Long = withContext(io) { store.update { it.copy(mainDialAt = clock() + ms) }.mainDialAt }

    private fun gap(): Long = random.nextLong(AppConstants.Mailbox.MAIN_DIAL_GAP_MIN_MS, AppConstants.Mailbox.MAIN_DIAL_GAP_MAX_MS)

    private companion object {
        /** The clock is read this often: a phone that sleeps holds a longer delay back. */
        const val CHECK_MS = 15 * 60 * 1_000L
    }
}
