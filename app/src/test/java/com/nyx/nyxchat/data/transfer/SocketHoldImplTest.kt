package com.nyx.nyxchat.data.transfer

import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for [SocketHoldImpl]: the old phone's hold on the socket is an intentional disconnect,
 * so the receipts still owed go out before the socket goes down.
 */
class SocketHoldImplTest {

    private val webSocketManager: WebSocketManager = mock()
    private val receipts: DeliveredReceiptQueue = mock()
    private val hold = SocketHoldImpl(webSocketManager, receipts)

    @Test
    fun `should send the receipts owed after the hold is set and before the socket goes down`() = runTest {
        // When
        hold.holdDown()

        // Then
        val order = inOrder(webSocketManager, receipts)
        order.verify(webSocketManager).setHeldDown(true)
        order.verify(receipts).flushNow()
        order.verify(webSocketManager).disconnect()
    }

    @Test
    fun `should take the socket down although the receipts cannot be flushed`() = runTest {
        // Given
        whenever(receipts.flushNow()).thenThrow(IllegalStateException("queue gone"))

        // When
        hold.holdDown()

        // Then
        verify(webSocketManager).disconnect()
    }
}
