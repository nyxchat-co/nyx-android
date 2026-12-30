package com.nyx.nyxchat.data.security

import com.nyx.nyxchat.data.local.preferences.SecurityPreferences
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity.Finding
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** What a release build lets through, over the checks' results and the stored acknowledgements. */
class SecurityAcknowledgementTest {
    private val store = FakeKeyValueStore()
    private val preferences = SecurityPreferences(store)
    private val rootDetector: RootDetector = mock()
    private val checker: AppIntegrityChecker = mock()
    private val manager = SecurityManager(mock(), rootDetector, checker, preferences)

    private fun check(
        rooted: Boolean = false,
        failed: List<Finding> = emptyList(),
        risk: AppIntegrityChecker.RiskLevel = AppIntegrityChecker.RiskLevel.NONE,
        force: Boolean = true,
    ) {
        whenever(rootDetector.isDeviceRooted()).thenReturn(RootDetector.RootDetectionResult(rooted, emptyList(), if (rooted) 0.6f else 0f))
        val checks = Finding.entries.filter { it != Finding.ROOTED }
            .map { AppIntegrityChecker.IntegrityCheck(it.name, passed = it !in failed, details = "", finding = it) }
        whenever(checker.checkIntegrity()).thenReturn(AppIntegrityChecker.IntegrityCheckResult(failed.isNotEmpty(), checks, risk))
        manager.performSecurityChecks(force)
    }

    @Test
    fun `root and each failed check become a finding, a passed check none`() = runTest {
        check(rooted = true, failed = listOf(Finding.DEBUGGER, Finding.EMULATOR))

        assertEquals(setOf(Finding.ROOTED, Finding.DEBUGGER, Finding.EMULATOR), manager.securityState.first().findings)
    }

    @Test
    fun `a medium result is let through only once each of its findings is accepted`() {
        check(failed = listOf(Finding.INJECTED_TOOL, Finding.DEBUGGER), risk = AppIntegrityChecker.RiskLevel.MEDIUM)
        preferences.acknowledge(Finding.INJECTED_TOOL)

        assertFalse(manager.releasePolicyAllows())
        assertEquals(setOf(Finding.INJECTED_TOOL), preferences.acknowledgedFindings())

        preferences.acknowledge(Finding.DEBUGGER)

        assertTrue(manager.releasePolicyAllows())
    }

    @Test
    fun `a high or critical result stays withheld with everything accepted`() {
        Finding.entries.forEach(preferences::acknowledge)

        for (risk in listOf(AppIntegrityChecker.RiskLevel.HIGH, AppIntegrityChecker.RiskLevel.CRITICAL)) {
            check(failed = listOf(Finding.DEBUGGER), risk = risk)

            assertFalse("$risk", manager.releasePolicyAllows())
        }
    }

    @Test
    fun `the old yes to everything accepts nothing and is removed`() {
        store.values["user_acknowledged_risk"] = true
        check(rooted = true)

        assertFalse(manager.releasePolicyAllows())
        assertFalse(store.values.containsKey("user_acknowledged_risk"))
    }

    @Test
    fun `the stored names are fixed, and one that is not known is ignored`() {
        store.values["acknowledged_findings"] = "rooted,app_changed,injected_tool,debugger,test_build,emulator,from_a_newer_version"

        assertEquals(setOf(Finding.ROOTED, Finding.APP_CHANGED, Finding.TEST_BUILD, Finding.EMULATOR), preferences.acknowledgedFindings())
    }

    @Test
    fun `a tool or a debugger is asked about again at the next start, a rooted phone is not`() {
        Finding.entries.forEach(preferences::acknowledge)

        assertEquals(Finding.entries.toSet(), preferences.acknowledgedFindings())
        assertEquals(
            setOf(Finding.ROOTED, Finding.APP_CHANGED, Finding.TEST_BUILD, Finding.EMULATOR),
            SecurityPreferences(store).acknowledgedFindings(),
        )
    }

    @Test
    fun `an acknowledgement that was not written holds for the run`() {
        store.readFails = true

        preferences.acknowledge(Finding.ROOTED)

        assertEquals(setOf(Finding.ROOTED), preferences.acknowledgedFindings())
    }

    @Test
    fun `a check soon after an insecure result runs, one soon after a secure result is skipped`() {
        check(rooted = true, force = false)
        check(rooted = false, force = false)
        check(rooted = true, force = false)

        verify(rootDetector, times(2)).isDeviceRooted()
    }

    @Test
    fun `a store that cannot be read accepts nothing from an earlier run`() {
        SecurityPreferences(store).acknowledge(Finding.ROOTED)
        check(rooted = true)
        store.readFails = true

        assertFalse(manager.releasePolicyAllows())
    }
}
