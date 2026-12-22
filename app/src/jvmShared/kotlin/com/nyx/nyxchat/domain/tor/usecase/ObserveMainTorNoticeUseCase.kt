package com.nyx.nyxchat.domain.tor.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.di.ApplicationScope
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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Why the chats are not connected while all chats go through Tor: [MainTorNotice.CONNECTING] (or
 * [MainTorNotice.BRIDGING] while Nyx runs a bridge it chose itself) from
 * the moment a connection is being attempted with the route on Tor, and [MainTorNotice.STALLED] once
 * that has lasted [AppConstants.Mediator.ONION_STALLED_MS]. Null on the clearnet route, once the
 * connection is up (which ends the wait whatever its length), and while no connection is being
 * attempted: a locked session, an app in the background and a phone with no network wait for nothing.
 *
 * One state for the whole app, kept by the application scope from the first chat that asks, so the
 * wait is timed from when the attempt began and a chat opened late is stalled at once. An attempt
 * that is paused and starts again begins a new wait, so every unlock reads connecting first.
 */
@Singleton
class ObserveMainTorNoticeUseCase internal constructor(
    routes: MediatorRouteRepository,
    connection: WebSocketRepository,
    torRoute: Flow<TorRouteState>,
    scope: CoroutineScope,
    stalledAfterMs: Long,
) {
    @Inject
    constructor(
        routes: MediatorRouteRepository,
        connection: WebSocketRepository,
        torRepository: TorRepository,
        @ApplicationScope scope: CoroutineScope,
    ) : this(routes, connection, torRepository.route, scope, AppConstants.Mediator.ONION_STALLED_MS)

    // The wait is timed by whether a connection is being attempted alone: a switch of route during it does not restart the clock
    @OptIn(ExperimentalCoroutinesApi::class)
    private val notice: StateFlow<MainTorNotice?> = combine(
        combine(routes.torForAll, connection.isConnected, connection.isDialling) { tor, up, dialling -> tor && dialling && !up }
            .distinctUntilChanged()
            .transformLatest { waiting ->
                if (!waiting) {
                    emit(Wait.NONE)
                } else {
                    emit(Wait.YOUNG)
                    delay(stalledAfterMs)
                    emit(Wait.STALLED)
                }
            },
        torRoute.map { it.via != TorVia.DIRECT },
    ) { wait, bridging ->
        when (wait) {
            Wait.NONE -> null
            Wait.YOUNG -> if (bridging) MainTorNotice.BRIDGING else MainTorNotice.CONNECTING
            Wait.STALLED -> MainTorNotice.STALLED
        }
    }.stateIn(scope, SharingStarted.Lazily, null)

    operator fun invoke(): StateFlow<MainTorNotice?> = notice

    private enum class Wait { NONE, YOUNG, STALLED }
}
