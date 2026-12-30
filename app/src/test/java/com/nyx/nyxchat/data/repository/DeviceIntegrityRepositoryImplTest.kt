package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.SecurityPreferences
import com.nyx.nyxchat.data.security.SecurityManager
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity
import com.nyx.nyxchat.util.RecordingDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * Unit tests for [DeviceIntegrityRepositoryImpl]: [SecurityManager]'s state maps onto
 * [DeviceIntegrity] field for field, and the check, the policy and the acknowledgement go to the
 * same [SecurityManager] and [SecurityPreferences] calls the app-wide warning always made.
 *
 * The check forks processes, makes binder calls and reads the APK, so it has to run on the
 * injected IO dispatcher. [RecordingDispatcher] flags the stretch while one of its blocks runs,
 * and both dispatchers share one scheduler so `runTest` drives them together.
 */
class DeviceIntegrityRepositoryImplTest {

    private val securityManager: SecurityManager = mock()
    private val securityPreferences: SecurityPreferences = mock()
    private val scheduler = TestCoroutineScheduler()
    private val callerDispatcher = StandardTestDispatcher(scheduler, name = "caller")
    private val io = RecordingDispatcher(StandardTestDispatcher(scheduler, name = "integrity-io"))
    private val repository = DeviceIntegrityRepositoryImpl(securityManager, securityPreferences, io)

    @Test
    fun `maps every field of the security state`() = runTest {
        whenever(securityManager.securityState).thenReturn(
            flowOf(
                SecurityManager.SecurityState(
                    isSecure = false,
                    isRooted = true,
                    isCompromised = true,
                    threatLevel = SecurityManager.ThreatLevel.CRITICAL,
                    lastCheckTime = 1_234L,
                    rootDetails = listOf("SU_BINARY", "MAGISK"),
                    integrityDetails = listOf("SIGNATURE"),
                    findings = setOf(DeviceIntegrity.Finding.ROOTED),
                ),
            ),
        )

        val integrity = repository.observeDeviceIntegrity().first()

        assertEquals(
            DeviceIntegrity(
                isSecure = false,
                isRooted = true,
                isCompromised = true,
                threatLevel = DeviceIntegrity.ThreatLevel.CRITICAL,
                rootDetails = listOf("SU_BINARY", "MAGISK"),
                integrityDetails = listOf("SIGNATURE"),
                findings = setOf(DeviceIntegrity.Finding.ROOTED),
            ),
            integrity,
        )
    }

    @Test
    fun `maps every threat level onto the level of the same name and rank`() = runTest {
        val levels = SecurityManager.ThreatLevel.entries
        whenever(securityManager.securityState).thenReturn(
            flowOf(*levels.map { SecurityManager.SecurityState(threatLevel = it) }.toTypedArray()),
        )

        val mapped = repository.observeDeviceIntegrity().toList().map { it.threatLevel }

        assertEquals(levels.map { it.name }, mapped.map { it.name })
        assertEquals(levels.map { it.ordinal }, mapped.map { it.ordinal })
        assertEquals(DeviceIntegrity.ThreatLevel.entries, mapped)
    }

    @Test
    fun `passes on every check, including one whose findings match the previous check`() = runTest {
        // Two checks a few minutes apart differ only in their check time, which DeviceIntegrity drops
        val first = SecurityManager.SecurityState(isSecure = false, isRooted = true, lastCheckTime = 1L)
        val second = first.copy(lastCheckTime = 2L)
        whenever(securityManager.securityState).thenReturn(flowOf(first, second))

        val emitted = repository.observeDeviceIntegrity().toList()

        assertEquals(2, emitted.size)
        assertEquals(emitted[0], emitted[1])
    }

    @Test
    fun `runs the security checks without forcing them past the check interval`() = runTest(callerDispatcher) {
        repository.checkDeviceIntegrity()

        verify(securityManager).performSecurityChecks(force = false)
        verify(securityManager, never()).performSecurityChecks(force = true)
        verifyNoInteractions(securityPreferences)
    }

    @Test
    fun `runs the security checks on the injected IO dispatcher, never on the caller's`() = runTest(callerDispatcher) {
        var ranOnIo = false
        whenever(securityManager.performSecurityChecks(any())).thenAnswer {
            ranOnIo = io.isRunningHere
            SecurityManager.SecurityCheckResult(passed = true, rootDetection = null, integrityCheck = null, skipped = false)
        }

        repository.checkDeviceIntegrity()

        assertTrue("The security checks ran on the caller's dispatcher", ranOnIo)
    }

    @Test
    fun `a failing check reaches the caller unchanged`() = runTest(callerDispatcher) {
        val failure = IllegalStateException("integrity check failed")
        whenever(securityManager.performSecurityChecks(any())).thenThrow(failure)

        val thrown = try {
            repository.checkDeviceIntegrity()
            null
        } catch (e: IllegalStateException) {
            e
        }

        // With assertions on, as in unit tests, stack-trace recovery may hand the caller a copy that
        // carries the original as its cause once the exception crosses withContext. Release builds
        // hand over the original.
        assertNotNull("The failure was swallowed", thrown)
        assertEquals(failure.javaClass, thrown!!.javaClass)
        assertEquals(failure.message, thrown.message)
        assertTrue(
            "The original failure was lost",
            generateSequence<Throwable>(thrown) { it.cause }.any { it === failure },
        )
    }

    @Test
    fun `answers usage from the security manager's policy`() {
        whenever(securityManager.shouldAllowAppUsage()).thenReturn(false, true)

        assertFalse(repository.isAppUsageAllowed())
        assertTrue(repository.isAppUsageAllowed())
    }

    @Test
    fun `stores and reads the acknowledgements in the security preferences`() {
        whenever(securityPreferences.acknowledgedFindings()).thenReturn(setOf(DeviceIntegrity.Finding.ROOTED))

        repository.acknowledgeRisk(DeviceIntegrity.Finding.DEBUGGER)

        verify(securityPreferences).acknowledge(DeviceIntegrity.Finding.DEBUGGER)
        assertEquals(setOf(DeviceIntegrity.Finding.ROOTED), repository.acknowledgedFindings())
        verifyNoInteractions(securityManager)
    }
}
