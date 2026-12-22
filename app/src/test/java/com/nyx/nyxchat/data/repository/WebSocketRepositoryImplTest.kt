package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.routed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for [WebSocketRepositoryImpl.awaitConnected], the bounded wait the send paths make
 * for an authenticated socket before they give up.
 *
 * The wait rides on `isConnected` itself, so these tests drive that flow directly and let the
 * test scheduler's virtual clock stand in for the reconnect window.
 *
 * The confirmed send ([WebSocketRepositoryImpl.sendRoutedAndConfirm]) is a straight delegation;
 * its behaviour is pinned in `WebSocketManagerConnectionTest`.
 */
class WebSocketRepositoryImplTest {

    private companion object {
        const val WAIT_MS = 10_000L
        const val REAUTH_MS = 500L
    }

    private val isConnected = MutableStateFlow(false)
    private val webSocketManager: WebSocketManager = mock<WebSocketManager>().also {
        whenever(it.isConnected).thenReturn(isConnected)
        whenever(it.updateRequired).thenReturn(MutableStateFlow(null))
        whenever(it.clockFault).thenReturn(MutableStateFlow(false))
    }
    private val repository = WebSocketRepositoryImpl(webSocketManager, dagger.Lazy { mock<MailboxLinks>() })

    @Test
    fun `should return true at once when the socket is already authenticated`() = runTest {
        // Given
        isConnected.value = true

        // When
        val connected = repository.awaitConnected(WAIT_MS)

        // Then no virtual time passed: an authenticated socket costs a send nothing
        assertTrue(connected)
        assertEquals(0L, currentTime)
    }

    @Test
    fun `should return true as soon as the socket authenticates within the wait`() = runTest {
        // Given a send that starts inside the reconnect window
        val waiting = async { repository.awaitConnected(WAIT_MS) }
        runCurrent()
        assertFalse(waiting.isCompleted)

        // When the mediator ACKs the new AUTH half a second later
        advanceTimeBy(REAUTH_MS)
        isConnected.value = true
        runCurrent()

        // Then the wait ends on that emission, not at the end of its budget
        assertTrue(waiting.isCompleted)
        assertTrue(waiting.await())
        assertEquals(REAUTH_MS, currentTime)
    }

    @Test
    fun `should return false once the wait runs out`() = runTest {
        // When the socket never authenticates
        val connected = repository.awaitConnected(WAIT_MS)

        // Then the caller hears false after exactly the budget
        assertFalse(connected)
        assertEquals(WAIT_MS, currentTime)
    }

    @Test
    fun `should not report a socket that authenticates only after the wait ran out`() = runTest {
        // Given
        val waiting = async { repository.awaitConnected(WAIT_MS) }

        // When the budget passes before the socket comes back
        advanceTimeBy(WAIT_MS + 1)
        isConnected.value = true
        runCurrent()

        // Then the send already failed; a late socket does not change that answer
        assertFalse(waiting.await())
    }

    @Test
    fun `should check once without waiting when the budget is zero`() = runTest {
        // When
        val connected = repository.awaitConnected(0L)

        // Then
        assertFalse(connected)
        assertEquals(0L, currentTime)
    }

    @Test
    fun `should rethrow the cancellation of the caller instead of reporting false`() = runTest {
        // Given a send waiting for the socket
        var answer: Boolean? = null
        var thrown: Throwable? = null
        val job = launch {
            try {
                answer = repository.awaitConnected(WAIT_MS)
            } catch (e: Throwable) {
                thrown = e
                throw e
            }
        }
        runCurrent()

        // When the caller is cancelled, as a closed chat cancels its send
        job.cancel()
        runCurrent()

        // Then the cancellation propagates and the wait is not turned into a "not connected"
        assertTrue(thrown is CancellationException)
        assertNull(answer)
        assertTrue(job.isCancelled)
        assertEquals(0L, currentTime)
    }

    @Test
    fun `should hand a confirmed send and its budget to the manager`() = runTest {
        // Given
        whenever(webSocketManager.sendRouted(listOf(routed("frame")), WAIT_MS)).thenReturn(listOf(AckResult.Acked))

        // When
        val result = repository.sendRoutedAndConfirm(routed("frame"), WAIT_MS)

        // Then
        assertEquals(AckResult.Acked, result)
    }

    @Test
    fun `should return from a plain send once the mediator ACKed the frame`() = runTest {
        whenever(webSocketManager.sendRouted(listOf(routed("frame")))).thenReturn(listOf(AckResult.Acked))

        repository.sendRouted(routed("frame"))
    }

    @Test
    fun `should throw the mediator's refusal from a plain send, with its code and wait`() = runTest {
        whenever(webSocketManager.sendRouted(listOf(routed("frame")))).thenReturn(listOf(AckResult.Nacked(NackCode.UPDATE_REQUIRED, null)))

        val thrown = runCatching { repository.sendRouted(routed("frame")) }.exceptionOrNull()

        assertTrue(thrown is MediatorNackedException)
        assertEquals(NackCode.UPDATE_REQUIRED, (thrown as MediatorNackedException).code)
    }

    @Test
    fun `should throw from a plain send when the mediator did not answer in time`() = runTest {
        whenever(webSocketManager.sendRouted(listOf(routed("frame")))).thenReturn(listOf(AckResult.TimedOut))

        val thrown = runCatching { repository.sendRouted(routed("frame")) }.exceptionOrNull()

        assertTrue(thrown is IllegalStateException)
    }

    @Test
    fun `should hand an unconfirmed send to the manager without waiting`() = runTest {
        repository.sendRoutedUnconfirmed(routed("frame"))

        verify(webSocketManager).sendRoutedUnconfirmed(routed("frame"))
    }
}
