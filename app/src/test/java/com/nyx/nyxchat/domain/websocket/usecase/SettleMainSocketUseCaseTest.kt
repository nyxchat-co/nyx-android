package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.domain.push.usecase.UnregisterPushOnMediatorUseCase
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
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
        whenever(demand.isWanted(any())).thenReturn(true, false)

        settle.bringUpIfUnwanted()
        verify(connect, never())(any())
        settle.bringUpIfUnwanted()

        verify(connect)(force = true)
    }

    @Test
    fun `a settle in the middle of an answer's dial leaves the socket alone until the answer has ended`() = runTest {
        val up = MutableStateFlow(false)
        val socket: WebSocketRepository = mock { on { isConnected }.thenReturn(up) }
        val settle = SettleMainSocketUseCase(demandOfAWaitingRequest(), connect, disconnect, unregisterPush, socket)

        val dial = launch { settle.bringUpIfUnwanted() }
        runCurrent()
        settle()
        up.value = true
        dial.join()
        settle()
        verify(disconnect, never())()

        settle.stopDraining()
        verify(disconnect)()
    }

    /** At Maximum, with a mailbox and one request on the main account that has waited for more than 26 hours. */
    private fun demandOfAWaitingRequest() = MainSocketDemand(
        mock {
            onBlocking { pendingInviteDids() } doReturn listOf(MAIN)
            onBlocking { waitingInviteDids() } doReturn listOf(MAIN)
        },
        mock {
            onBlocking { conversationReceiveDids() } doReturn emptyList()
            onBlocking { waitingReceiveDids(any()) } doReturn emptyList()
        },
        object : MailboxDids {
            override suspend fun isMailbox(did: String) = false
            override suspend fun withoutMailboxes(dids: List<String>) = dids
            override suspend fun hasAny() = true
        },
        mock { onBlocking { isUnregisterOwed() } doReturn false },
        maxAnonymity = object : MaxAnonymityMode {
            override fun isOn() = true

            override val isLevelChosen = true
        },
    )

    private companion object {
        const val MAIN = "did:peer:2.EzMain"
    }
}
