package com.nyx.nyxchat.domain.security

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.transfer.AppRestarter
import com.nyx.nyxchat.domain.transfer.DeviceWipe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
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
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

/**
 * The erase that follows a duress PIN: its order, that it never logs out (so makes no network
 * call of its own), that a failing step does not stop the ones after it, that the restart is
 * always last, and that nothing that ends its caller can cancel it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DuressWipeTest {
    private val steps = mutableListOf<String>()
    private val keyGate: KeyGate = mock()
    private val authState: AuthenticationStateManager = mock()
    private val traces = object : DeviceTraces {
        var clearFailure: Exception? = null
        var clearAppDataFailure: Exception? = null

        override fun clear() {
            steps += "traces"
            clearFailure?.let { throw it }
        }

        override fun clearAppData(): Boolean {
            steps += "clearAppData"
            clearAppDataFailure?.let { throw it }
            return true
        }
    }
    private val wipe = object : DeviceWipe {
        var failure: Exception? = null
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun wipe() {
            steps += "wipe"
            gate?.await()
            failure?.let { throw it }
        }
    }
    private val restarter = AppRestarter { steps += "restart" }

    /** What the stubs of the gate and the lock do: [lockClose] is what the wait for the lock's close runs. */
    private suspend fun stubSteps(
        locked: Boolean = true,
        gateFailure: Exception? = null,
        lockFailure: Exception? = null,
        lockClose: suspend () -> Unit = { steps += "lockClosed" },
    ) {
        doAnswer {
            steps += "gate"
            gateFailure?.let { throw it }
        }.whenever(keyGate).close()
        doAnswer {
            steps += "lock"
            lockFailure?.let { throw it }
            locked
        }.whenever(authState).onLocked()
        whenever(authState.awaitLockClose()).doSuspendableAnswer { lockClose() }
    }

    private fun TestScope.response() = DuressWipe(keyGate, LockedDuressSession(authState), traces, wipe, restarter, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))

    @Test
    fun `closes the gate, locks and waits for the close, clears the traces, wipes and restarts, in that order`() = runTest {
        stubSteps()

        response().run()

        assertEquals(listOf("gate", "lock", "lockClosed", "traces", "wipe", "restart"), steps)
    }

    @Test
    fun `never logs out, so it removes no push registration and makes no network call of its own`() = runTest {
        stubSteps()

        response().run()

        verify(authState, never()).onLogout()
        // Only the lock's local close is asked for
        verify(authState).onLocked()
        verify(authState).awaitLockClose()
        verifyNoMoreInteractions(authState)
    }

    @Test
    fun `at the login there is no session to lock, so it does not wait`() = runTest {
        stubSteps(locked = false)

        response().run()

        assertEquals(listOf("gate", "lock", "traces", "wipe", "restart"), steps)
        verify(authState, never()).awaitLockClose()
    }

    @Test
    fun `a lock close that never ends is waited for no longer than the inbound wait and a second, and the wipe still runs`() = runTest {
        stubSteps(lockClose = { awaitCancellation() })
        val started = testScheduler.currentTime

        response().run()

        assertEquals(AppConstants.WebSocket.SESSION_CLOSE_INBOUND_WAIT_MS + 1_000L, testScheduler.currentTime - started)
        assertEquals(listOf("gate", "lock", "traces", "wipe", "restart"), steps)
    }

    @Test
    fun `a step that throws does not stop the steps after it`() = runTest {
        stubSteps(gateFailure = IllegalStateException("gate"), lockClose = { throw IllegalStateException("close") })
        traces.clearFailure = IllegalStateException("traces")

        response().run()

        assertEquals(listOf("gate", "lock", "traces", "wipe", "restart"), steps)
    }

    @Test
    fun `a lock that throws does not stop the wipe`() = runTest {
        stubSteps(lockFailure = IllegalStateException("lock"))

        response().run()

        assertEquals(listOf("gate", "lock", "traces", "wipe", "restart"), steps)
    }

    @Test
    fun `a wipe that throws asks the system to clear the app data, and still restarts`() = runTest {
        stubSteps()
        wipe.failure = IllegalStateException("disk")

        response().run()

        assertEquals(listOf("gate", "lock", "lockClosed", "traces", "wipe", "clearAppData", "restart"), steps)
    }

    @Test
    fun `a wipe that works does not ask the system to clear the app data`() = runTest {
        stubSteps()

        response().run()

        assertFalse("clearAppData" in steps)
    }

    @Test
    fun `the restart is last even when the fallback throws too`() = runTest {
        stubSteps()
        wipe.failure = IllegalStateException("disk")
        traces.clearAppDataFailure = IllegalStateException("no activity manager")

        response().run()

        assertEquals("restart", steps.last())
        assertTrue("clearAppData" in steps)
    }

    @Test
    fun `a caller that is cancelled mid erase cannot stop it`() = runTest {
        stubSteps()
        val gate = CompletableDeferred<Unit>()
        wipe.gate = gate
        val caller = launch { response().run() }
        runCurrent()
        assertTrue("wipe" in steps)

        caller.cancel()
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("gate", "lock", "lockClosed", "traces", "wipe", "restart"), steps)
    }

    @Test
    fun `the caller does not return before the restart`() = runTest {
        stubSteps()
        var returned = false
        val gate = CompletableDeferred<Unit>()
        wipe.gate = gate

        val caller = launch {
            response().run()
            returned = true
        }
        runCurrent()
        assertFalse(returned)

        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(returned)
        assertEquals("restart", steps.last())
        caller.cancel()
    }
}
