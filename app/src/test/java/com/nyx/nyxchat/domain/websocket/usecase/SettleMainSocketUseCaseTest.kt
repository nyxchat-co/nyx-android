package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.domain.push.usecase.UnregisterPushOnMediatorUseCase
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class SettleMainSocketUseCaseTest {

    private val demand: MainSocketDemand = mock()
    private val connect: ConnectWebSocketUseCase = mock()
    private val disconnect: DisconnectWebSocketUseCase = mock()
    private val unregisterPush: UnregisterPushOnMediatorUseCase = mock()

    private val webSocket: WebSocketRepository = mock { on { isConnected }.thenReturn(MutableStateFlow(true)) }

    private val settle = SettleMainSocketUseCase(demand, connect, disconnect, unregisterPush, webSocket)

    @Test
    fun `a main-bound DID keeps the socket up`() = runTest {
        whenever(demand()).thenReturn(true)

        settle()

        verify(connect)()
        verify(disconnect, never())()
        verify(unregisterPush, never())()
    }

    @Test
    fun `the last main-bound DID going takes the push registration away while the socket is up, then closes it`() = runTest {
        whenever(demand()).thenReturn(false)

        settle()

        inOrder(unregisterPush, disconnect) {
            verify(unregisterPush)()
            verify(disconnect)()
        }
        verify(connect, never())()
    }

    @Test
    fun `an answer that waited dials only when nothing else keeps the socket up`() = runTest {
        whenever(demand()).thenReturn(true, false)

        settle.bringUpIfUnwanted()
        verify(connect, never())(any())
        settle.bringUpIfUnwanted()

        verify(connect)(force = true)
    }
}
