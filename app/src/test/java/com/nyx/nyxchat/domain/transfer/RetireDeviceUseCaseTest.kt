package com.nyx.nyxchat.domain.transfer

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class RetireDeviceUseCaseTest {
    private val steps = mutableListOf<String>()
    private val authState: AuthenticationStateManager = mock()
    private val disconnect: DisconnectWebSocketUseCase = mock()
    private val wipe = object : DeviceWipe {
        var failure: Exception? = null
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun wipe() {
            steps += "wipe"
            gate?.await()
            failure?.let { throw it }
        }
    }
    private val notice = object : ErasedNoticeStore {
        override fun mark(notice: WipeNotice) {
            steps += "notice"
        }

        override fun consume(): WipeNotice? = null
    }
    private val restarter = AppRestarter { steps += "restart" }

    private suspend fun stubSteps() {
        whenever(authState.onLogout()).doSuspendableAnswer { steps += "logout" }
        whenever(disconnect.invoke()).doSuspendableAnswer {
            steps += "disconnect"
            Result.Success(Unit)
        }
    }

    private fun TestScope.useCase() = RetireDeviceUseCase(authState, disconnect, wipe, notice, restarter, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))

    @Test
    fun `runs the logout teardown first, then disconnects, wipes, leaves the note and restarts`() = runTest {
        stubSteps()

        useCase()()

        assertEquals(listOf("logout", "disconnect", "wipe", "notice", "restart"), steps)
    }

    @Test
    fun `a logout teardown that fails does not stop the erase`() = runTest {
        stubSteps()
        whenever(authState.onLogout()).doSuspendableAnswer { throw IllegalStateException("gate closed") }
        steps.clear()

        useCase()()

        assertEquals(listOf("disconnect", "wipe", "notice", "restart"), steps)
    }

    @Test
    fun `a socket that will not disconnect does not stop the erase`() = runTest {
        stubSteps()
        whenever(disconnect.invoke()).doSuspendableAnswer { throw IllegalStateException("gone") }
        steps.clear()

        useCase()()

        assertEquals(listOf("logout", "wipe", "notice", "restart"), steps)
    }

    @Test
    fun `a failing wipe reaches the caller, leaves no note and does not restart`() = runTest {
        stubSteps()
        wipe.failure = IllegalStateException("disk")

        val failure = runCatching { useCase()() }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)

        assertFalse("restart" in steps)
        assertFalse("notice" in steps)
    }

    @Test
    fun `a caller that is cancelled mid erase cannot stop it, so a lock cannot leave a half erased phone`() = runTest {
        stubSteps()
        val gate = CompletableDeferred<Unit>()
        wipe.gate = gate
        val caller = launch { useCase()() }
        runCurrent()
        assertTrue("wipe" in steps)

        caller.cancel()
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("logout", "disconnect", "wipe", "notice", "restart"), steps)
    }
}
