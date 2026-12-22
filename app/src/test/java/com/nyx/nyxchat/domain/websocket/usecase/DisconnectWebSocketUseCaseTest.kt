package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for [DisconnectWebSocketUseCase]: a failed disconnect becomes an error result, and a
 * cancelled caller gets its cancellation back rather than an error.
 */
class DisconnectWebSocketUseCaseTest {

    private val webSocketRepository: WebSocketRepository = mock()
    private val receipts: DeliveredReceiptQueue = mock()
    private val disconnectWebSocketUseCase = DisconnectWebSocketUseCase(webSocketRepository, receipts)

    @Test
    fun `returns Success when the repository disconnects`() = runTest {
        // When
        val result = disconnectWebSocketUseCase()

        // Then
        assertEquals(Result.Success(Unit), result)
        verify(webSocketRepository).disconnect()
    }

    @Test
    fun `maps a failure to an error result`() = runTest {
        // Given
        whenever(webSocketRepository.disconnect()).thenThrow(IllegalStateException("socket gone"))

        // When
        val result = disconnectWebSocketUseCase()

        // Then
        assertTrue("A failed disconnect is an error result", result is Result.Error)
        val error = (result as Result.Error).exception
        assertTrue("The error is a general error", error is AppError.GeneralError)
        assertEquals("Failed to disconnect: socket gone", error.message)
    }

    @Test
    fun `sends the receipts owed before it takes the socket down`() = runTest {
        // When
        disconnectWebSocketUseCase()

        // Then the queue is flushed while the socket is still up
        val order = inOrder(receipts, webSocketRepository)
        order.verify(receipts).flushNow()
        order.verify(webSocketRepository).disconnect()
    }

    @Test
    fun `still disconnects when the receipts cannot be flushed`() = runTest {
        // Given a queue whose flush fails
        whenever(receipts.flushNow()).thenThrow(IllegalStateException("queue gone"))

        // When
        val result = disconnectWebSocketUseCase()

        // Then the disconnect, which a lock or a logout cannot do without, happens anyway
        assertEquals(Result.Success(Unit), result)
        verify(webSocketRepository).disconnect()
    }

    @Test
    fun `waits no longer than the bound for a flush that never ends`() = runTest {
        // Given a flush that hangs
        whenever(receipts.flushNow()).doSuspendableAnswer { awaitCancellation() }
        var disconnectedAt = -1L
        whenever(webSocketRepository.disconnect()).thenAnswer { disconnectedAt = testScheduler.currentTime }

        // When
        val result = disconnectWebSocketUseCase()

        // Then the disconnect came when the bound ran out, in virtual time
        assertEquals(Result.Success(Unit), result)
        assertEquals(DisconnectWebSocketUseCase.RECEIPT_FLUSH_WAIT_MS, disconnectedAt)
    }

    @Test
    fun `does not disconnect when the caller is cancelled during the flush`() = runTest {
        // Given
        whenever(receipts.flushNow()).thenAnswer { throw CancellationException("caller cancelled") }

        // Then the cancellation reaches the caller, and the socket is left alone
        assertThrows(CancellationException::class.java) {
            runBlocking { disconnectWebSocketUseCase() }
        }
        verify(webSocketRepository, never()).disconnect()
    }

    @Test
    fun `rethrows cancellation instead of returning an error`() = runTest {
        // Given - the caller's scope is cancelled while the disconnect is in flight
        whenever(webSocketRepository.disconnect()).thenThrow(CancellationException("caller cancelled"))

        // Then - the cancellation reaches the caller instead of turning into an error result
        assertThrows(CancellationException::class.java) {
            runBlocking { disconnectWebSocketUseCase() }
        }
    }
}
