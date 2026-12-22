package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.constants.ErrorMessages
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class RequireConnectionUseCaseTest {

    private val webSocketRepository: WebSocketRepository = mock()
    private val receiveDids: ReceiveDidFactory = mock()
    private val useCase = RequireConnectionUseCase(webSocketRepository, receiveDids)

    @Test
    fun `should pass when the socket is authenticated`() = runTest {
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(true)

        assertTrue(useCase())
        verify(webSocketRepository).awaitConnected(AppConstants.WebSocket.NETWORK_ACTION_GRACE_MS)
    }

    @Test
    fun `should pass without a main socket while the mailbox mode is on`() = runTest {
        whenever(receiveDids.usesMailboxes()).thenReturn(true)
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)

        assertTrue(useCase())
    }

    @Test
    fun `should wait only the grace for a socket that stays down, not the send wait`() = runTest {
        whenever(webSocketRepository.awaitConnected(any())).doSuspendableAnswer {
            withTimeoutOrNull(it.getArgument<Long>(0)) { CompletableDeferred<Boolean>().await() } ?: false
        }

        val answer = async { useCase() }
        runCurrent()
        advanceTimeBy(AppConstants.WebSocket.NETWORK_ACTION_GRACE_MS)
        runCurrent()

        assertTrue(answer.isCompleted)
        assertFalse(answer.await())
        assertTrue(AppConstants.WebSocket.NETWORK_ACTION_GRACE_MS < AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS)
    }

    @Test
    fun `should word the refusal as the localized needs-a-connection message`() {
        val failure = useCase.failure()

        assertEquals(ErrorMessages.Network.NEEDS_CONNECTION, (failure as AppError.ActionFailed).messageResId)
    }
}
