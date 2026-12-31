package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.repository.NetworkConnectivityRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.websocket.usecase.ObserveWebSocketConnectionUseCase
import kotlinx.coroutines.flow.MutableStateFlow
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** The real [AwaitInviteConnectionUseCase] over the states it reads, for a test to move. The socket is whatever [connection] answers. */
class InviteConnectionRig(
    connection: ObserveWebSocketConnectionUseCase,
    val locked: MutableStateFlow<Boolean> = MutableStateFlow(false),
) {
    /** No network by default, as a test that takes the socket down means. */
    val network = MutableStateFlow(NetworkStatus.NO_CONNECTION)
    val level = MutableStateFlow(PrivacyLevel.STANDARD)

    private val routes: MediatorRouteRepository = mock { whenever(it.privacyLevel).thenReturn(level) }
    private val connectivity: NetworkConnectivityRepository = mock { whenever(it.networkStatus).thenReturn(network) }
    private val auth: AuthenticationStateManager = mock { whenever(it.isLocked).thenReturn(locked) }

    val await = AwaitInviteConnectionUseCase(connection, routes, connectivity, auth)
}
