package com.nyx.nyxchat.domain.network.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.model.ConnectionIndicator
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.repository.AccountSupersededRepository
import com.nyx.nyxchat.domain.repository.NetworkConnectivityRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.model.MainTorNotice
import com.nyx.nyxchat.domain.tor.usecase.ObserveMainTorNoticeUseCase
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest
import javax.inject.Inject

/**
 * Observes what the connection strip shows.
 *
 * The strip answers one question: can the app reach the mediator right now. The authenticated
 * socket answers it ([WebSocketRepository.isConnected]); the system's network status
 * ([NetworkConnectivityRepository.networkStatus]) only picks the wording while the socket is down,
 * so a network the system calls dead never hides a socket that works, and a network it calls fine
 * never hides one that does not. On a network that works, a connection that goes through Tor says so
 * ([ObserveMainTorNoticeUseCase]), and after a long wait offers the Tor settings; a short wait for Tor shows nothing.
 * Nothing shows without an open session: a locked app holds no
 * socket on purpose. Nor does it show on a phone whose account moved to another
 * ([AccountSupersededRepository.isSuperseded]): that phone never dials again, so no connection is
 * coming.
 *
 * A strip that appears waits [showAfterMs] of an unbroken outage first, so a redial or a short drop
 * does not flash it; it goes the moment the socket is back, and a change of its wording while it
 * shows is not delayed. The wordings of a wait for Tor are not held back: the notice they come from
 * has waited longer already.
 */
class ObserveConnectionIndicatorUseCase
@Inject
constructor(
    private val webSocketRepository: WebSocketRepository,
    private val networkConnectivityRepository: NetworkConnectivityRepository,
    private val authStateManager: AuthenticationStateManager,
    private val accountSupersededRepository: AccountSupersededRepository,
    private val observeMainTorNoticeUseCase: ObserveMainTorNoticeUseCase,
) {
    operator fun invoke(showAfterMs: Long = AppConstants.WebSocket.CONNECTION_STRIP_DELAY_MS): Flow<ConnectionIndicator> = combine(
        combine(webSocketRepository.isConnected, webSocketRepository.isDialling, ::Pair),
        networkConnectivityRepository.networkStatus,
        authStateManager.isAuthenticated,
        accountSupersededRepository.isSuperseded,
        observeMainTorNoticeUseCase(),
        ::indicatorFor,
    ).distinctUntilChanged().delayedShow(showAfterMs).distinctUntilChanged()

    companion object {
        private val TIMED_BY_THE_NOTICE = setOf(
            ConnectionIndicator.CONNECTING_THROUGH_TOR,
            ConnectionIndicator.TOR_BRIDGING,
            ConnectionIndicator.TOR_STALLED,
        )

        /**
         * The wording for one reading of the states, before any delay. [socket] is whether the main
         * socket is authenticated and whether it is being dialled: a socket that is neither is down
         * on purpose (a maximum-level phone whose chats all ride mailbox links), so it shows
         * nothing while the network is there, and only the missing network is worth saying.
         */
        internal fun indicatorFor(
            socket: Pair<Boolean, Boolean>,
            network: NetworkStatus,
            sessionOpen: Boolean,
            superseded: Boolean,
            torNotice: MainTorNotice?,
        ): ConnectionIndicator = when {
            !sessionOpen || socket.first || superseded -> ConnectionIndicator.HIDDEN
            !socket.second && network != NetworkStatus.NO_CONNECTION -> ConnectionIndicator.HIDDEN
            network == NetworkStatus.NO_CONNECTION -> ConnectionIndicator.WAITING_FOR_NETWORK
            torNotice == MainTorNotice.QUIET -> ConnectionIndicator.HIDDEN
            torNotice == MainTorNotice.CONNECTING -> ConnectionIndicator.CONNECTING_THROUGH_TOR
            torNotice == MainTorNotice.BRIDGING -> ConnectionIndicator.TOR_BRIDGING
            torNotice == MainTorNotice.STALLED -> ConnectionIndicator.TOR_STALLED
            else -> ConnectionIndicator.CONNECTING
        }

        /**
         * Starts hidden. A reading other than [ConnectionIndicator.HIDDEN] that comes while hidden
         * is held for [showAfterMs] and dropped if the next reading arrives first; every other
         * reading passes at once, and so does one of [TIMED_BY_THE_NOTICE].
         */
        internal fun Flow<ConnectionIndicator>.delayedShow(showAfterMs: Long): Flow<ConnectionIndicator> = flow {
            var shown = ConnectionIndicator.HIDDEN
            emit(shown)
            transformLatest { reading ->
                if (reading != ConnectionIndicator.HIDDEN && shown == ConnectionIndicator.HIDDEN && reading !in TIMED_BY_THE_NOTICE) delay(showAfterMs)
                shown = reading
                emit(reading)
            }.collect { emit(it) }
        }
    }
}
