package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.websocket.usecase.ObserveWebSocketConnectionUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class AwaitInviteConnectionUseCaseTest {

    private val socket = MutableStateFlow(false)
    private val connection: ObserveWebSocketConnectionUseCase = mock {
        whenever(it.invoke()).thenReturn(socket)
        onBlocking { canSend() } doAnswer { socket.value }
    }
    private val rig = InviteConnectionRig(connection)
    private val waiting = mutableListOf<Boolean>()

    private suspend fun await() = rig.await { waiting += it }

    @Test
    fun `should go on as soon as a socket that was connecting is up`() = runTest {
        val outcome = async { await() }
        advanceTimeBy(3_000L)
        socket.value = true

        assertEquals(AwaitInviteConnectionUseCase.Outcome.CONNECTED, outcome.await())
        assertEquals(3_000L, currentTime)
        assertEquals(listOf(true, false), waiting)
    }

    @Test
    fun `should tell a phone with no network from one that Nyx cannot connect on, after the wait of its route`() = runTest {
        val usual = AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS
        val overTor = AppConstants.Whistle.CLOSE_WAIT_FOR_LINK_MS
        val cases = listOf(
            Triple(PrivacyLevel.STANDARD, NetworkStatus.NO_CONNECTION, usual) to AwaitInviteConnectionUseCase.Outcome.NO_NETWORK,
            Triple(PrivacyLevel.STANDARD, NetworkStatus.CONNECTED, usual) to AwaitInviteConnectionUseCase.Outcome.UNREACHABLE,
            Triple(PrivacyLevel.STANDARD, NetworkStatus.POOR_CONNECTION, usual) to AwaitInviteConnectionUseCase.Outcome.UNREACHABLE,
            Triple(PrivacyLevel.TOR, NetworkStatus.CONNECTED, overTor) to AwaitInviteConnectionUseCase.Outcome.UNREACHABLE,
            Triple(PrivacyLevel.MAXIMUM, NetworkStatus.CONNECTED, overTor) to AwaitInviteConnectionUseCase.Outcome.UNREACHABLE,
        )
        cases.forEach { (given, expected) ->
            val (level, network, waits) = given
            rig.level.value = level
            rig.network.value = network
            val from = currentTime

            assertEquals("$level, $network", expected, await())
            assertEquals("$level, $network", waits, currentTime - from)
        }
    }

    @Test
    fun `should end the wait at once when the app locks, and answer nothing`() = runTest {
        val outcome = async { await() }
        runCurrent()
        rig.locked.value = true
        runCurrent()

        assertTrue(outcome.isCancelled)
        assertEquals(0L, currentTime)
        assertEquals(listOf(true, false), waiting)
    }
}
