package com.nyx.nyxchat.domain.usecase.navia

import android.util.Log
import com.nyx.nyxchat.domain.repository.NaviaRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Unit tests for [NaviaInitializer]: the auth-driven Navia lifecycle state machine, driven
 * entirely through the [NaviaRepository] interface.
 *
 * Robolectric records the log lines, which is how the type-only failure logs are asserted.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class NaviaInitializerTest {

    private companion object {
        const val TAG = "NaviaInitializer"
    }

    private val naviaRepository: NaviaRepository = mock()
    private val initializer = NaviaInitializer(naviaRepository)

    @Test
    fun `initialize success moves state to Initialized and returns true`() = runTest {
        val result = initializer.initializeForAuthenticatedUser()

        assertTrue(result)
        assertEquals(NaviaInitializer.NaviaState.Initialized, initializer.naviaState.value)
        assertTrue(initializer.isNaviaReady)
        verify(naviaRepository).initialize()
    }

    @Test
    fun `second initialize call is a no-op once Initialized`() = runTest {
        initializer.initializeForAuthenticatedUser()

        val second = initializer.initializeForAuthenticatedUser()

        assertTrue(second)
        verify(naviaRepository, times(1)).initialize()
    }

    @Test
    fun `native library failure from the real NaviaManager path lands in the generic error branch`() = runTest {
        // NaviaManager.initialize() wraps UnsatisfiedLinkError in a RuntimeException with this message,
        // so this is the error state users actually see when the native library fails to load.
        whenever(naviaRepository.initialize()).thenThrow(
            RuntimeException("Native library loading failed. This is likely a build configuration issue."),
        )

        val result = initializer.initializeForAuthenticatedUser()

        assertFalse(result)
        assertEquals(
            NaviaInitializer.NaviaState.Error(
                "Failed to initialize Navia: Native library loading failed. This is likely a build configuration issue.",
            ),
            initializer.naviaState.value,
        )
        assertFalse(initializer.isNaviaReady)
    }

    @Test
    fun `UnsatisfiedLinkError reaching the initializer maps to the JNA error state`() = runTest {
        // Contract test against the mock only: the production NaviaManager wraps this error before it
        // gets here. It pins the dedicated branch so the refactor stays behaviour-preserving.
        whenever(naviaRepository.initialize()).thenThrow(UnsatisfiedLinkError("jnidispatch"))

        val result = initializer.initializeForAuthenticatedUser()

        assertFalse(result)
        assertEquals(
            NaviaInitializer.NaviaState.Error("Native library loading failed. Please check JNA configuration."),
            initializer.naviaState.value,
        )
    }

    @Test
    fun `should log a failed initialise by its type only`() = runTest {
        // Given a failure whose message carries an identifier
        whenever(naviaRepository.initialize()).thenThrow(RuntimeException("open failed for did:peer:2.Ez6LSbysY2xFMRpGMhb7tFTLMpeuPRaqaWM1yECx2AtzE3KCc"))

        // When
        initializer.initializeForAuthenticatedUser()

        // Then the log names the type, with neither the message nor the throwable
        val errors = ShadowLog.getLogsForTag(TAG).filter { it.type == Log.ERROR }
        assertEquals(listOf("❌ Failed to initialize Navia: RuntimeException"), errors.map { it.msg })
        assertTrue("a throwable was logged", errors.all { it.throwable == null })
    }

    @Test
    fun `should log a native library failure by its type only`() = runTest {
        // Given
        whenever(naviaRepository.initialize()).thenThrow(UnsatisfiedLinkError("jnidispatch"))

        // When
        initializer.initializeForAuthenticatedUser()

        // Then
        val errors = ShadowLog.getLogsForTag(TAG).filter { it.type == Log.ERROR }
        assertEquals(
            listOf("❌ Native library loading failed: UnsatisfiedLinkError. Please check JNA configuration."),
            errors.map { it.msg },
        )
        assertTrue("a throwable was logged", errors.all { it.throwable == null })
    }

    @Test
    fun `initialize propagates cancellation and resets to Uninitialized instead of Error`() = runTest {
        // The caller's scope is cancelled mid-initialization (logout or app lock while warming up)
        whenever(naviaRepository.initialize()).thenThrow(CancellationException("auth scope cancelled"))

        assertThrows(CancellationException::class.java) {
            runBlocking { initializer.initializeForAuthenticatedUser() }
        }

        // Neither an Error for the UI to surface nor a stuck Initializing state
        assertEquals(NaviaInitializer.NaviaState.Uninitialized, initializer.naviaState.value)
        assertFalse(initializer.isNaviaReady)
    }

    @Test
    fun `cleanupOnLogout closes the repository when Initialized and resets to Uninitialized`() = runTest {
        initializer.initializeForAuthenticatedUser()

        initializer.cleanupOnLogout()

        verify(naviaRepository).close()
        assertEquals(NaviaInitializer.NaviaState.Uninitialized, initializer.naviaState.value)
    }

    @Test
    fun `cleanupOnLogout closes Navia even when it was never initialized`() = runTest {
        // Closing is idempotent, and the state is no proof that Navia is closed
        initializer.cleanupOnLogout()

        verify(naviaRepository).close()
        assertEquals(NaviaInitializer.NaviaState.Uninitialized, initializer.naviaState.value)
    }

    @Test
    fun `cleanupOnLogout closes Navia when the state is Error`() = runTest {
        // Given - the initialise failed, and the mediator dial may have opened Navia lazily since
        whenever(naviaRepository.initialize()).thenThrow(RuntimeException("initialise failed"))
        assertFalse(initializer.initializeForAuthenticatedUser())
        assertTrue(initializer.naviaState.value is NaviaInitializer.NaviaState.Error)

        // When - the app locks
        initializer.cleanupOnLogout()

        // Then - Navia is closed all the same
        verify(naviaRepository).close()
        assertEquals(NaviaInitializer.NaviaState.Uninitialized, initializer.naviaState.value)
    }

    @Test
    fun `cleanupOnLogout resets to Uninitialized even when close throws`() = runTest {
        initializer.initializeForAuthenticatedUser()
        whenever(naviaRepository.close()).thenThrow(RuntimeException("close failed"))

        initializer.cleanupOnLogout()

        assertEquals(NaviaInitializer.NaviaState.Uninitialized, initializer.naviaState.value)
    }

    @Test
    fun `cleanupOnLogout propagates cancellation and still resets to Uninitialized`() = runTest {
        initializer.initializeForAuthenticatedUser()
        // NaviaManager.close() rethrows cancellation deliberately, so it must not be swallowed here
        whenever(naviaRepository.close()).thenThrow(CancellationException("logout scope cancelled"))

        assertThrows(CancellationException::class.java) {
            runBlocking { initializer.cleanupOnLogout() }
        }

        assertEquals(NaviaInitializer.NaviaState.Uninitialized, initializer.naviaState.value)
    }

    @Test
    fun `retryInitialization re-runs initialize from the Error state`() = runTest {
        whenever(naviaRepository.initialize())
            .thenThrow(RuntimeException("first attempt failed"))
            .thenReturn(Unit)
        initializer.initializeForAuthenticatedUser()

        val retried = initializer.retryInitialization()

        assertTrue(retried)
        assertEquals(NaviaInitializer.NaviaState.Initialized, initializer.naviaState.value)
        verify(naviaRepository, times(2)).initialize()
    }

    @Test
    fun `retryInitialization returns false and skips initialize outside the Error state`() = runTest {
        val fromUninitialized = initializer.retryInitialization()

        initializer.initializeForAuthenticatedUser()
        val fromInitialized = initializer.retryInitialization()

        assertFalse(fromUninitialized)
        assertFalse(fromInitialized)
        verify(naviaRepository, times(1)).initialize()
    }
}
