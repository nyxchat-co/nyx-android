package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.websocket.MainSocketSettler
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.random.Random

/**
 * The one main connection a day that a phone at Maximum makes for what only waits on it
 * ([MainSocketSettler.startDraining]). Its time is drawn at random and kept in the [WakeTagStore], so a
 * restart neither forgets nor repeats it. One that came due while the app was closed is made once
 * the app is open, a random while after that and so apart from the mailbox links. Below Maximum no
 * time is kept.
 */
class DailyMainDial(
    private val store: WakeTagStore,
    private val maxAnonymity: MaxAnonymityMode,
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
        settle: dagger.Lazy<MainSocketSettler>,
        webSocket: WebSocketRepository,
        routing: dagger.Lazy<MediatorRoutingRepository>,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(store, maxAnonymity, settle, webSocket, routing, io, System::currentTimeMillis, Random.Default)

    /** Runs until the caller cancels it. */
    suspend fun run() {
        while (true) {
            if (!maxAnonymity.isLevelChosen || !maxAnonymity.isOn()) {
                withContext(io) { store.update { it.copy(mainDialAt = 0L) } }
                delay(CHECK_MS)
                continue
            }
            val wait = dueAt() - clock()
            if (wait > 0) {
                delay(minOf(wait, CHECK_MS))
            } else {
                val late = routing.get().scansEndAt().any { it - clock() < AppConstants.Mailbox.MAIN_DIAL_LATE_MS }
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
        // Before the dial, so an app that closes in the middle of it does not dial at every start
        dueIn(AppConstants.Mailbox.MAIN_DIAL_RETRY_MS)
        try {
            if (!settle.get().startDraining()) {
                dueIn(gap())
            } else if (webSocket.awaitConnected(AppConstants.Mailbox.MAIN_DIAL_WAIT_MS)) {
                delay(AppConstants.Mailbox.MAIN_DIAL_HOLD_MS)
                dueIn(gap())
            }
        } finally {
            settle.get().stopDraining()
        }
    }

    private suspend fun dueIn(ms: Long): Long = withContext(io) { store.update { it.copy(mainDialAt = clock() + ms) }.mainDialAt }

    /** Never past the end of a scan that is further off than the shortest gap, so each scan has a dial in the last hours of its life. */
    private suspend fun gap(): Long {
        val least = AppConstants.Mailbox.MAIN_DIAL_GAP_MIN_MS
        val left = routing.get().scansEndAt().map { it - AppConstants.Mailbox.MAIN_DIAL_WAIT_MS - clock() }.filter { it > least }
        return random.nextLong(least, minOf(AppConstants.Mailbox.MAIN_DIAL_GAP_MAX_MS, left.minOrNull() ?: Long.MAX_VALUE))
    }

    private companion object {
        /** The clock is read this often: a phone that sleeps holds a longer delay back. */
        const val CHECK_MS = 15 * 60 * 1_000L
    }
}
