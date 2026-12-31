package com.nyx.nyxchat.domain.onboarding.usecase

import com.nyx.nyxchat.domain.auth.PinProtector
import com.nyx.nyxchat.domain.devices.JoinStage
import com.nyx.nyxchat.domain.devices.MemoryJoinMarker
import com.nyx.nyxchat.domain.onboarding.model.StartDestination
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.domain.transfer.AppRestarter
import com.nyx.nyxchat.domain.transfer.DeviceWipe
import com.nyx.nyxchat.domain.transfer.OldInstallProbe
import com.nyx.nyxchat.domain.transfer.WipeMarker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * Unit tests for GetStartDestinationUseCase - critical navigation decision logic
 *
 * These tests focus on BUSINESS LOGIC for app entry point determination:
 * 1. First-time users → WELCOME (start setup flow)
 * 2. Returning users → LOGIN (skip setup, authenticate)
 * 3. App initialization success/failure handling
 * 4. Setup completion detection accuracy
 * 5. Error recovery with safe fallbacks
 */
class GetStartDestinationUseCaseTest {
    @Mock
    private lateinit var userRepository: UserRepository

    @Mock
    private lateinit var pinProtector: PinProtector

    @Mock
    private lateinit var oldInstallProbe: OldInstallProbe

    @Mock
    private lateinit var deviceWipe: DeviceWipe

    @Mock
    private lateinit var appRestarter: AppRestarter

    @Mock
    private lateinit var wipeMarker: WipeMarker

    private val presenceCheck: PresenceCheck = mock()
    private val joinMarker = MemoryJoinMarker()

    private lateinit var getStartDestinationUseCase: GetStartDestinationUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        getStartDestinationUseCase = GetStartDestinationUseCase(
            userRepository = userRepository,
            pinProtector = pinProtector,
            oldInstallProbe = oldInstallProbe,
            deviceWipe = deviceWipe,
            appRestarter = appRestarter,
            wipeMarker = wipeMarker,
            presenceCheck = presenceCheck,
            joinMarker = joinMarker,
        )
        // The usual device has a vault; the old-install tests take it away
        // (unstubbed suspend mocks return null, which a Boolean cannot take)
        runBlocking {
            whenever(pinProtector.hasVault()).thenReturn(true)
            whenever(oldInstallProbe.hasOldData()).thenReturn(false)
            whenever(wipeMarker.isSet()).thenReturn(false)
            whenever(userRepository.isSetupComplete()).thenReturn(false)
        }
    }

    @Test
    fun `a join a main device answered opens the PIN and goes on to the join, whatever the setup flag says`() = runTest {
        for (stage in listOf(JoinStage.PAIRED, JoinStage.FILED)) {
            for (complete in listOf(false, true)) {
                joinMarker.mark(stage)
                whenever(userRepository.isSetupComplete()).thenReturn(complete)

                val result = getStartDestinationUseCase()

                assertEquals(StartDestination.LOGIN, result.destination)
                assertTrue(result.joinPending)
                assertEquals(stage, joinMarker.stage())
            }
        }
        verifyNoInteractions(deviceWipe)
    }

    @Test
    fun `a code nobody scanned is forgotten, and an install that is set up opens as ever`() = runTest {
        for (stage in listOf(JoinStage.CODE, null)) {
            for ((complete, destination) in listOf(false to StartDestination.WELCOME, true to StartDestination.LOGIN)) {
                joinMarker.clear()
                stage?.let(joinMarker::mark)
                whenever(userRepository.isSetupComplete()).thenReturn(complete)

                val result = getStartDestinationUseCase()

                assertEquals(destination, result.destination)
                assertFalse(result.joinPending)
                assertNull(joinMarker.stage())
            }
        }
        verifyNoInteractions(deviceWipe)
    }

    @Test
    fun `no vault but old data wipes the device, marks it, restarts and opens welcome`() = runTest {
        whenever(pinProtector.hasVault()).thenReturn(false)
        whenever(oldInstallProbe.hasOldData()).thenReturn(true)

        val result = getStartDestinationUseCase()

        assertEquals(StartDestination.WELCOME, result.destination)
        assertFalse(result.checkFailed)
        val order = inOrder(deviceWipe, wipeMarker, appRestarter)
        order.verify(deviceWipe).wipe()
        order.verify(wipeMarker).set()
        order.verify(appRestarter).restart()
    }

    @Test
    fun `no vault but a finished setup wipes the device as a fresh install`() = runTest {
        whenever(pinProtector.hasVault()).thenReturn(false)
        whenever(oldInstallProbe.hasOldData()).thenReturn(false)
        whenever(userRepository.isSetupComplete()).thenReturn(true)

        val result = getStartDestinationUseCase()

        assertEquals(StartDestination.WELCOME, result.destination)
        verify(deviceWipe).wipe()
        verify(appRestarter).restart()
    }

    @Test
    fun `a device with a vault is never wiped, whatever old data is also there`() = runTest {
        whenever(pinProtector.hasVault()).thenReturn(true)
        whenever(oldInstallProbe.hasOldData()).thenReturn(true)
        whenever(userRepository.isSetupComplete()).thenReturn(true)
        whenever(wipeMarker.isSet()).thenReturn(true)

        val result = getStartDestinationUseCase()

        assertEquals(StartDestination.LOGIN, result.destination)
        verifyNoInteractions(deviceWipe, appRestarter)
        verify(wipeMarker, never()).set()
        verifyNoInteractions(oldInstallProbe)
    }

    @Test
    fun `old data that is still there after the wipe and restart asks for the app data to be cleared`() = runTest {
        whenever(pinProtector.hasVault()).thenReturn(false)
        whenever(wipeMarker.isSet()).thenReturn(true)
        whenever(oldInstallProbe.hasOldData()).thenReturn(true)

        val result = getStartDestinationUseCase()

        assertEquals(StartDestination.CLEAR_APP_DATA, result.destination)
        verify(deviceWipe, never()).wipe()
        verify(appRestarter, never()).restart()
        verify(wipeMarker, never()).clear()
    }

    @Test
    fun `a finished setup still there after the wipe and restart asks for the app data to be cleared`() = runTest {
        whenever(pinProtector.hasVault()).thenReturn(false)
        whenever(wipeMarker.isSet()).thenReturn(true)
        whenever(oldInstallProbe.hasOldData()).thenReturn(false)
        whenever(userRepository.isSetupComplete()).thenReturn(true)

        assertEquals(StartDestination.CLEAR_APP_DATA, getStartDestinationUseCase().destination)
        verify(deviceWipe, never()).wipe()
    }

    @Test
    fun `a clean device after the wipe and restart clears the mark and opens welcome`() = runTest {
        whenever(pinProtector.hasVault()).thenReturn(false)
        whenever(wipeMarker.isSet()).thenReturn(true)
        whenever(oldInstallProbe.hasOldData()).thenReturn(false)
        whenever(userRepository.isSetupComplete()).thenReturn(false)

        val result = getStartDestinationUseCase()

        assertEquals(StartDestination.WELCOME, result.destination)
        assertFalse(result.checkFailed)
        verify(wipeMarker).clear()
        verify(deviceWipe, never()).wipe()
        verify(appRestarter, never()).restart()
    }

    @Test
    fun `a failing wipe opens welcome with the check failed, without a mark or a restart`() = runTest {
        whenever(pinProtector.hasVault()).thenReturn(false)
        whenever(oldInstallProbe.hasOldData()).thenReturn(true)
        whenever(deviceWipe.wipe()).thenThrow(IllegalStateException("disk"))

        val result = getStartDestinationUseCase()

        assertEquals(StartDestination.WELCOME, result.destination)
        assertTrue(result.checkFailed)
        verify(wipeMarker, never()).set()
        verify(appRestarter, never()).restart()
    }

    @Test
    fun `after an interrupted duress wipe, with no vault and the database files left, the next start wipes, restarts and ends on welcome with no mark left`() = runTest {
        // Given - the duress erase destroyed the vault, then the process died before the files went
        var databaseFilesLeft = true
        var marker = false
        var restarts = 0
        val probe = object : OldInstallProbe {
            override suspend fun hasOldData(): Boolean = databaseFilesLeft
        }
        val wipe = object : DeviceWipe {
            override suspend fun wipe() {
                databaseFilesLeft = false
            }
        }
        val markerStore = object : WipeMarker {
            override suspend fun isSet(): Boolean = marker

            override suspend fun set() {
                marker = true
            }

            override suspend fun clear() {
                marker = false
            }
        }
        val restarter = AppRestarter { restarts++ }
        whenever(pinProtector.hasVault()).thenReturn(false)
        fun start() = GetStartDestinationUseCase(userRepository, pinProtector, probe, wipe, restarter, markerStore, presenceCheck, joinMarker)

        // When - the first start after the interruption, then the one after the restart it asked for
        val first = start()()
        val second = start()()

        // Then
        assertEquals(StartDestination.WELCOME, first.destination)
        assertEquals(1, restarts)
        assertEquals(StartDestination.WELCOME, second.destination)
        assertFalse(second.checkFailed)
        assertFalse("no mark is left", marker)
        assertEquals("the second start restarts nothing", 1, restarts)
    }

    @Test
    fun `no vault during a presence erase wipes nothing`() = runTest {
        whenever(pinProtector.hasVault()).thenReturn(false)
        whenever(presenceCheck.isErasing).thenReturn(true)

        getStartDestinationUseCase()

        verifyNoInteractions(deviceWipe)
        verifyNoInteractions(appRestarter)
    }

    @Test
    fun `a fresh install with no vault and nothing stored wipes nothing`() = runTest {
        whenever(pinProtector.hasVault()).thenReturn(false)
        whenever(oldInstallProbe.hasOldData()).thenReturn(false)
        whenever(userRepository.isSetupComplete()).thenReturn(false)

        val result = getStartDestinationUseCase()

        assertEquals(StartDestination.WELCOME, result.destination)
        assertFalse(result.checkFailed)
        verifyNoInteractions(deviceWipe, appRestarter)
    }

    @Test
    fun `an unreadable setup flag with a committed vault opens login, never welcome`() = runTest {
        whenever(userRepository.isSetupComplete()).thenThrow(IllegalStateException("prefs unreadable"))
        whenever(pinProtector.hasCommittedVault()).thenReturn(true)

        val result = getStartDestinationUseCase()

        assertEquals(StartDestination.LOGIN, result.destination)
        assertTrue(result.checkFailed)
    }

    @Test
    fun `a lost setup flag with a committed vault opens login and leaves the setup state unclaimed`() = runTest {
        whenever(userRepository.isSetupComplete()).thenReturn(false)
        whenever(pinProtector.hasCommittedVault()).thenReturn(true)

        val result = getStartDestinationUseCase()

        assertEquals(StartDestination.LOGIN, result.destination)
        assertTrue(result.checkFailed)
    }

    @Test
    fun `an unreadable setup flag with no committed vault still falls back to welcome`() = runTest {
        whenever(userRepository.isSetupComplete()).thenThrow(IllegalStateException("prefs unreadable"))
        whenever(pinProtector.hasCommittedVault()).thenReturn(false)

        val result = getStartDestinationUseCase()

        assertEquals(StartDestination.WELCOME, result.destination)
        assertTrue(result.checkFailed)
    }

    @Test
    fun `a vault check that fails is no committed vault`() = runTest {
        whenever(userRepository.isSetupComplete()).thenThrow(IllegalStateException("prefs unreadable"))
        whenever(pinProtector.hasCommittedVault()).thenThrow(IllegalStateException("vault unreadable"))

        assertEquals(StartDestination.WELCOME, getStartDestinationUseCase().destination)
    }

    @Test
    fun `a finished setup commits a vault that an interrupted setup left uncommitted`() = runTest {
        whenever(userRepository.isSetupComplete()).thenReturn(true)

        val result = getStartDestinationUseCase()

        assertEquals(StartDestination.LOGIN, result.destination)
        assertFalse(result.checkFailed)
        verify(pinProtector).commit()
    }

    @Test
    fun `a commit that fails does not change the answer`() = runTest {
        whenever(userRepository.isSetupComplete()).thenReturn(true)
        whenever(pinProtector.commit()).thenThrow(IllegalStateException("disk"))

        assertEquals(StartDestination.LOGIN, getStartDestinationUseCase().destination)
    }

    @Test
    fun `first time user is directed to welcome screen for setup`() = runTest {
        // Given - Fresh app installation, no previous setup
        whenever(userRepository.isSetupComplete()).thenReturn(false)

        // When - Determining start destination
        val result = getStartDestinationUseCase()

        // Then - Should start setup flow
        assertEquals("First-time users need setup flow", StartDestination.WELCOME, result.destination)
        assertNull("No errors expected for first-time flow", result.error)
        assertFalse("The check itself succeeded", result.checkFailed)
    }

    @Test
    fun `returning user is directed to login screen`() = runTest {
        // Given - User has completed initial setup previously
        whenever(userRepository.isSetupComplete()).thenReturn(true)

        // When - Determining start destination
        val result = getStartDestinationUseCase()

        // Then - Should skip setup and go to authentication
        assertEquals("Returning users bypass setup", StartDestination.LOGIN, result.destination)
        assertNull("No errors expected for returning users", result.error)
        assertFalse("The check itself succeeded", result.checkFailed)
        verify(userRepository).isSetupComplete()
    }

    @Test
    fun `setup check failure falls back to welcome with error`() = runTest {
        // Given - App initializes but setup check fails
        whenever(userRepository.isSetupComplete())
            .thenThrow(RuntimeException("Preferences corrupted"))

        // When - Checking start destination
        val result = getStartDestinationUseCase()

        // Then - Should default to safe welcome screen
        assertEquals("Safe fallback on setup check failure", StartDestination.WELCOME, result.destination)
        assertEquals("Should report setup check error", "Preferences corrupted", result.error)
        assertTrue("A setup-read failure marks the check as failed", result.checkFailed)
    }

    @Test
    fun `should rethrow cancellation from isSetupComplete`() = runTest {
        // Given - the caller's scope is cancelled while the setup flag is read on the IO dispatcher
        whenever(userRepository.isSetupComplete()).doSuspendableAnswer { throw CancellationException("x") }

        // When / Then - the cancellation propagates instead of routing to WELCOME with an error
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking { getStartDestinationUseCase() }
        }
        assertEquals("x", thrown.message)
    }

    @Test
    fun `initialization success with setup complete goes to login`() = runTest {
        // Given - Everything works perfectly, user has completed setup
        whenever(userRepository.isSetupComplete()).thenReturn(true)

        // When - Getting destination
        val result = getStartDestinationUseCase()

        // Then - Should proceed to login
        assertEquals("Perfect scenario leads to login", StartDestination.LOGIN, result.destination)
        assertNull("No errors in perfect scenario", result.error)
    }

    @Test
    fun `initialization success with setup incomplete goes to welcome`() = runTest {
        // Given - App works but user hasn't finished setup
        whenever(userRepository.isSetupComplete()).thenReturn(false)

        // When - Getting destination
        val result = getStartDestinationUseCase()

        // Then - Should continue/restart setup
        assertEquals("Incomplete setup continues at welcome", StartDestination.WELCOME, result.destination)
        assertNull("No errors with incomplete setup", result.error)
    }

    @Test
    fun `null error message gets default fallback behavior`() = runTest {
        // Given - Exception with no message
        whenever(userRepository.isSetupComplete())
            .thenThrow(RuntimeException()) // No message

        // When - Getting start destination
        val result = getStartDestinationUseCase()

        // Then - Should handle gracefully with safe destination
        assertEquals("Null error still gets safe fallback", StartDestination.WELCOME, result.destination)
        assertNull("Null exception message handled gracefully", result.error)
        // error is null here too, so checkFailed is the only thing that tells this apart from success
        assertTrue("A message-less failure still marks the check as failed", result.checkFailed)
    }

    @Test
    fun `error recovery provides consistent safe destination`() = runTest {
        // Given - Different types of failures
        whenever(userRepository.isSetupComplete())
            .thenThrow(SecurityException("Security violation"))

        // When - Getting destination
        val result = getStartDestinationUseCase()

        // Then - All errors should fall back to welcome consistently
        assertEquals("Security errors fall back to welcome", StartDestination.WELCOME, result.destination)
        assertEquals("Error message preserved", "Security violation", result.error)
        assertTrue("Security errors mark the check as failed", result.checkFailed)
    }
}
