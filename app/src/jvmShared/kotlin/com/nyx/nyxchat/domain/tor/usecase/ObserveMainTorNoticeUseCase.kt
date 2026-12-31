package com.nyx.nyxchat.domain.tor.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.repository.NetworkConnectivityRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.model.MainTorNotice
import com.nyx.nyxchat.domain.tor.model.TorRouteState
import com.nyx.nyxchat.domain.tor.model.TorVia
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.tor.repository.TorRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the debt of the wait is stepped by, as read at one moment. [dialling] is
 * [WebSocketRepository.isDialling]: false once the dial loop has paused (the background, no usable
 * network) or nothing is wanted. [online] is false only while the phone has no network at all, and
 * [foreground] while the app is not visible: a dial under way keeps [dialling] true for a while
 * after either.
 */
internal data class TorWaitReading(
    val sessionOpen: Boolean,
    val torForAll: Boolean,
    val connected: Boolean,
    val dialling: Boolean,
    val online: Boolean,
    val foreground: Boolean,
)

/**
 * How long the person has been waiting for Tor, as a debt: it grows while an onion connection is
 * being attempted ([seeking]), is paid back one for one while the connection is up, and is forgotten
 * when the session closes or the route leaves Tor. It stands still while [paused], in the background
 * or with no network, and while nothing dials. So one drop says nothing and a connection that keeps
 * dropping does. It never exceeds [AppConstants.Mediator.ONION_STALLED_MS].
 *
 * Pure: [after] steps it with a reading and the time it was read at, on any clock that never runs
 * backwards.
 */
internal data class TorWait(
    val debtMs: Long = 0,
    val atMs: Long = 0,
    val connected: Boolean = false,
    /** An onion connection is being attempted and is not up: the wait the chats have words for. */
    val seeking: Boolean = false,
    /** The app is in the background or the phone has no network: nobody is kept waiting. */
    val paused: Boolean = false,
    /** An onion connection this wait led to came up in this session. */
    val connectedBefore: Boolean = false,
) {
    val growing: Boolean get() = seeking && !paused

    /** How much debt the chats say nothing about. */
    val quietMs: Long get() = if (connectedBefore) AppConstants.Mediator.ONION_QUIET_MS else AppConstants.Mediator.ONION_FIRST_QUIET_MS

    fun after(reading: TorWaitReading, nowMs: Long): TorWait {
        if (!reading.sessionOpen || !reading.torForAll) return TorWait(atMs = nowMs)
        val elapsed = nowMs - atMs
        val debt = when {
            paused -> debtMs
            seeking -> debtMs + elapsed
            connected -> debtMs - elapsed
            else -> debtMs
        }
        return TorWait(
            debtMs = debt.coerceIn(0, AppConstants.Mediator.ONION_STALLED_MS),
            atMs = nowMs,
            connected = reading.connected,
            seeking = reading.dialling && !reading.connected,
            paused = !reading.foreground || !reading.online,
            // Only a connection that was waited for: the clearnet socket can still be up for a moment after the route moved to Tor
            connectedBefore = connectedBefore || (seeking && reading.connected),
        )
    }
}

/**
 * Why the chats are not connected while all chats go through Tor, by the debt of the wait
 * ([TorWait]): [MainTorNotice.QUIET] while it is short, then [MainTorNotice.CONNECTING] (or
 * [MainTorNotice.BRIDGING] while Nyx runs a bridge it chose itself), then [MainTorNotice.STALLED]
 * from [AppConstants.Mediator.ONION_STALLED_MS]. Null on the clearnet route, once the connection is
 * up, and while no connection is being attempted: a locked session and a paused dial wait for
 * nothing.
 *
 * One state for the whole app, kept by the application scope from the first chat that asks, so the
 * debt is counted from then on and a chat opened late reads what the wait has come to.
 */
@Singleton
class ObserveMainTorNoticeUseCase internal constructor(
    routes: MediatorRouteRepository,
    connection: WebSocketRepository,
    torRoute: Flow<TorRouteState>,
    sessionOpen: Flow<Boolean>,
    network: Flow<NetworkStatus>,
    visibility: AppVisibility,
    scope: CoroutineScope,
    clock: () -> Long,
) {
    @Inject
    constructor(
        routes: MediatorRouteRepository,
        connection: WebSocketRepository,
        torRepository: TorRepository,
        authStateManager: AuthenticationStateManager,
        networkConnectivityRepository: NetworkConnectivityRepository,
        visibility: AppVisibility,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        routes,
        connection,
        torRepository.route,
        authStateManager.isAuthenticated,
        networkConnectivityRepository.networkStatus,
        visibility,
        scope,
        // Monotonic, and like the delays it does not run while the device sleeps (Doze included)
        clock = { System.nanoTime() / NANOS_PER_MS },
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    private val notice: StateFlow<MainTorNotice?> = combine(
        combine(
            sessionOpen,
            routes.torForAll,
            connection.isConnected,
            connection.isDialling,
            combine(network.map { it != NetworkStatus.NO_CONNECTION }, visibility.foreground(), ::Pair),
        ) { open, tor, connected, dialling, (online, foreground) -> TorWaitReading(open, tor, connected, dialling, online, foreground) }
            .distinctUntilChanged()
            .scan(TorWait(atMs = clock())) { wait, reading -> wait.after(reading, clock()) }
            .transformLatest { wait -> words(wait) },
        // Apart from the debt, so a switch of route during the wait does not disturb it
        torRoute.map { it.via != TorVia.DIRECT },
    ) { words, bridging ->
        if (words == MainTorNotice.CONNECTING && bridging) MainTorNotice.BRIDGING else words
    }.stateIn(scope, SharingStarted.Lazily, null)

    operator fun invoke(): StateFlow<MainTorNotice?> = notice

    /** What [wait] says now and, while its debt grows, at each point where that changes. */
    private suspend fun FlowCollector<MainTorNotice?>.words(wait: TorWait) {
        if (!wait.seeking) {
            emit(null)
            return
        }
        var debt = wait.debtMs
        while (true) {
            val (notice, until) = when {
                debt < wait.quietMs -> MainTorNotice.QUIET to wait.quietMs
                debt < AppConstants.Mediator.ONION_STALLED_MS -> MainTorNotice.CONNECTING to AppConstants.Mediator.ONION_STALLED_MS
                else -> MainTorNotice.STALLED to null
            }
            emit(notice)
            if (until == null || !wait.growing) return
            delay(until - debt)
            debt = until
        }
    }

    private companion object {
        const val NANOS_PER_MS = 1_000_000L
    }
}

/** Whether the app is visible, now and on each change. */
internal fun AppVisibility.foreground(): Flow<Boolean> = merge(flowOf(Unit), starts, stops).map { isVisible() }
