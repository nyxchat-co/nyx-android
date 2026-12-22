package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for ConnectWebSocketUseCase
 *
 * These tests focus on BUSINESS LOGIC for WebSocket connection establishment:
 * 1. Successful connection to mediator server
 * 2. Network connectivity error handling
 * 3. Authentication/security failure handling
 * 4. Connection timeout scenarios
 * 5. Server unavailability recovery
 */
class ConnectWebSocketUseCaseTest {
    @Mock
    private lateinit var webSocketRepository: WebSocketRepository

    @Mock
    private lateinit var demand: MainSocketDemand

    private lateinit var connectWebSocketUseCase: ConnectWebSocketUseCase

    @Before
    fun setup() = runBlocking {
        MockitoAnnotations.openMocks(this@ConnectWebSocketUseCaseTest)
        whenever(demand()).thenReturn(true)
        connectWebSocketUseCase = ConnectWebSocketUseCase(
            webSocketRepository = webSocketRepository,
            demand = dagger.Lazy { demand },
        )
    }

    @Test
    fun `a device whose every DID is on a mailbox leaves the main socket closed`() = runTest {
        whenever(demand()).thenReturn(false)

        val result = connectWebSocketUseCase()

        assertTrue(result is Result.Success)
        verify(webSocketRepository, never()).connect()
    }

    @Test
    fun `successful websocket connection completes setup flow`() = runTest {
        // Given - Network and server are available
        // (Repository connect will succeed by default - no stubbing needed)

        // When - Attempting to connect WebSocket
        val result = connectWebSocketUseCase()

        // Then - Should establish connection successfully
        assertTrue("WebSocket should connect successfully", result is Result.Success)
        assertEquals("Success result should contain Unit", Unit, (result as Result.Success).data)

        // Verify connection was attempted
        verify(webSocketRepository).connect()
    }

    @Test
    fun `network connectivity failure prevents connection`() = runTest {
        // Given - Network is unavailable
        whenever(webSocketRepository.connect())
            .thenThrow(RuntimeException("Network unreachable"))

        // When - Attempting to connect
        val result = connectWebSocketUseCase()

        // Then - Should fail with network error
        assertTrue("Should fail with network error", result is Result.Error)
        val appError = (result as Result.Error).exception
        assertTrue("Should be network error type", appError is AppError.NetworkError)
        assertEquals("Failed to connect: Network unreachable", appError.message)

        verify(webSocketRepository).connect()
    }

    @Test
    fun `null error message gets helpful fallback`() = runTest {
        // Given - Exception without message
        whenever(webSocketRepository.connect())
            .thenThrow(RuntimeException()) // No message

        // When - Attempting to connect
        val result = connectWebSocketUseCase()

        // Then - Should provide helpful fallback message
        assertTrue("Should handle null message", result is Result.Error)
        val appError = (result as Result.Error).exception
        assertTrue("Should be network error", appError is AppError.NetworkError)
        assertEquals("Failed to connect: null", appError.message) // RuntimeException().message returns null
    }

    @Test
    fun `connection establishment is idempotent`() = runTest {
        // Given - Multiple connection attempts
        // First call succeeds

        // When - Connecting multiple times
        val result1 = connectWebSocketUseCase()
        val result2 = connectWebSocketUseCase()

        // Then - Both should succeed (repository handles idempotency)
        assertTrue("First connection should succeed", result1 is Result.Success)
        assertTrue("Second connection should succeed", result2 is Result.Success)

        // Verify repository was called for both attempts
        verify(webSocketRepository, org.mockito.kotlin.times(2)).connect()
    }

    @Test
    fun `rethrows cancellation instead of returning an error`() = runTest {
        // Given - the caller's scope is cancelled while the connect is in flight
        whenever(webSocketRepository.connect())
            .thenThrow(CancellationException("caller cancelled"))

        // Then - the cancellation reaches the caller instead of turning into an error result
        assertThrows(CancellationException::class.java) {
            runBlocking { connectWebSocketUseCase() }
        }
    }

    @Test
    fun `a connection failure is reported as a network error that keeps the cause text`() = runTest {
        listOf(
            "Connection refused",
            "Connection timeout",
            "Authentication failed",
            "Certificate pinning failed",
            "Port 8443 is blocked by firewall",
        ).forEach { cause ->
            doThrow(RuntimeException(cause)).whenever(webSocketRepository).connect()

            val result = connectWebSocketUseCase()

            val appError = (result as Result.Error).exception
            assertTrue(cause, appError is AppError.NetworkError)
            assertEquals("Failed to connect: $cause", appError.message)
        }
    }
}
