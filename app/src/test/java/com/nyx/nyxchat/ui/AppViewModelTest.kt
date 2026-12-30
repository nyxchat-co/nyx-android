package com.nyx.nyxchat.ui

import com.nyx.nyxchat.domain.security.model.DeviceIntegrity
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity.Finding
import com.nyx.nyxchat.domain.security.repository.DeviceIntegrityRepository
import com.nyx.nyxchat.domain.security.usecase.AcknowledgeDeviceIntegrityRiskUseCase
import com.nyx.nyxchat.domain.security.usecase.CheckDeviceIntegrityUseCase
import com.nyx.nyxchat.domain.security.usecase.ObserveDeviceIntegrityUseCase
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Unit tests for the device integrity half of [AppViewModel]: when the security warning is raised,
 * which threat levels may dismiss it, and when a dismissal is remembered.
 *
 * The use cases are the real ones over [FakeDeviceIntegrityRepository], so the decision under test
 * runs from the repository's findings and policy answer all the way to the warning flag.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private val integrityRepository = FakeDeviceIntegrityRepository()

    private val medium = DeviceIntegrity(
        isSecure = false,
        isRooted = true,
        threatLevel = DeviceIntegrity.ThreatLevel.MEDIUM,
        rootDetails = listOf("SU_BINARY"),
        findings = setOf(Finding.ROOTED),
    )

    private var now = 0L

    private fun createViewModel() = AppViewModel(
        observeDeviceIntegrityUseCase = ObserveDeviceIntegrityUseCase(integrityRepository),
        checkDeviceIntegrityUseCase = CheckDeviceIntegrityUseCase(integrityRepository),
        acknowledgeDeviceIntegrityRiskUseCase = AcknowledgeDeviceIntegrityRiskUseCase(integrityRepository),
    ).also { it.elapsedMs = { now } }

    /** Lets the debounce on "I Understand" run out. */
    private fun readWarning() {
        now += AppViewModel.ACKNOWLEDGE_DEBOUNCE_MS
    }

    @Test
    fun `holds no integrity and no warning before the first check arrives`() {
        val viewModel = createViewModel()

        assertNull(viewModel.securityState.value)
        assertFalse(viewModel.showSecurityWarning.value)
    }

    @Test
    fun `raises the warning for an insecure device the policy withholds`() = runTest {
        integrityRepository.usageAllowed = false
        val viewModel = createViewModel()

        integrityRepository.results.emit(medium)

        assertEquals(medium, viewModel.securityState.value)
        assertTrue(viewModel.showSecurityWarning.value)
    }

    @Test
    fun `keeps the warning down for an insecure device the policy allows`() = runTest {
        // Debug builds, low threats, and medium threats the user acknowledged
        integrityRepository.usageAllowed = true
        val viewModel = createViewModel()

        integrityRepository.results.emit(medium)

        assertEquals(medium, viewModel.securityState.value)
        assertFalse(viewModel.showSecurityWarning.value)
    }

    @Test
    fun `keeps the warning down on a secure device`() = runTest {
        integrityRepository.usageAllowed = false
        val viewModel = createViewModel()

        integrityRepository.results.emit(DeviceIntegrity())

        assertEquals(DeviceIntegrity(), viewModel.securityState.value)
        assertFalse(viewModel.showSecurityWarning.value)
    }

    @Test
    fun `acknowledging records the acknowledgement and hides the warning`() = runTest {
        val viewModel = createViewModel()
        integrityRepository.results.emit(medium)

        readWarning()
        viewModel.acknowledgeSecurityRisk(Finding.ROOTED)

        assertEquals(setOf(Finding.ROOTED), integrityRepository.acknowledged)
        assertFalse(viewModel.showSecurityWarning.value)
    }

    @Test
    fun `two findings are shown one after the other, each accepted on its own`() = runTest {
        val viewModel = createViewModel()
        integrityRepository.results.emit(medium.copy(findings = setOf(Finding.DEBUGGER, Finding.INJECTED_TOOL)))
        assertEquals(listOf(Finding.INJECTED_TOOL, Finding.DEBUGGER), viewModel.pendingFindings.value)

        readWarning()
        viewModel.acknowledgeSecurityRisk(Finding.INJECTED_TOOL)

        assertTrue(viewModel.showSecurityWarning.value)
        assertEquals(listOf(Finding.DEBUGGER), viewModel.pendingFindings.value)
        assertEquals(setOf(Finding.INJECTED_TOOL), integrityRepository.acknowledged)

        readWarning()
        viewModel.acknowledgeSecurityRisk(Finding.DEBUGGER)

        assertFalse(viewModel.showSecurityWarning.value)
    }

    @Test
    fun `a tap right after an acknowledgement does not accept the next finding`() = runTest {
        val viewModel = createViewModel()
        integrityRepository.results.emit(medium.copy(findings = setOf(Finding.DEBUGGER, Finding.INJECTED_TOOL)))
        readWarning()
        viewModel.acknowledgeSecurityRisk(Finding.INJECTED_TOOL)

        now += AppViewModel.ACKNOWLEDGE_DEBOUNCE_MS - 1
        viewModel.acknowledgeSecurityRisk(Finding.DEBUGGER)

        assertEquals(setOf(Finding.INJECTED_TOOL), integrityRepository.acknowledged)
        assertTrue(viewModel.showSecurityWarning.value)

        now += 1
        viewModel.acknowledgeSecurityRisk(Finding.DEBUGGER)

        assertEquals(setOf(Finding.INJECTED_TOOL, Finding.DEBUGGER), integrityRepository.acknowledged)
    }

    @Test
    fun `a tap right after a check changes the finding on screen is ignored`() = runTest {
        val viewModel = createViewModel()
        integrityRepository.results.emit(medium.copy(findings = setOf(Finding.DEBUGGER)))
        readWarning()

        // The same finding again leaves the time running, another one restarts it
        integrityRepository.results.emit(medium.copy(findings = setOf(Finding.DEBUGGER)))
        integrityRepository.results.emit(medium.copy(findings = setOf(Finding.TEST_BUILD)))
        viewModel.acknowledgeSecurityRisk(Finding.TEST_BUILD)

        assertTrue(integrityRepository.acknowledged.isEmpty())

        readWarning()
        integrityRepository.results.emit(medium.copy(findings = setOf(Finding.TEST_BUILD)))
        viewModel.acknowledgeSecurityRisk(Finding.TEST_BUILD)

        assertEquals(setOf(Finding.TEST_BUILD), integrityRepository.acknowledged)
    }

    @Test
    fun `a check that needs no warning takes it down`() = runTest {
        val viewModel = createViewModel()
        integrityRepository.results.emit(medium)

        integrityRepository.results.emit(DeviceIntegrity())

        assertFalse(viewModel.showSecurityWarning.value)
    }

    @Test
    fun `accepting one finding does not silence another`() = runTest {
        val viewModel = createViewModel()
        integrityRepository.results.emit(medium)
        readWarning()
        viewModel.acknowledgeSecurityRisk(Finding.ROOTED)

        integrityRepository.results.emit(medium.copy(isRooted = false, findings = setOf(Finding.DEBUGGER)))

        assertTrue(viewModel.showSecurityWarning.value)
        assertEquals(listOf(Finding.DEBUGGER), viewModel.pendingFindings.value)
    }

    @Test
    fun `dismissing a medium warning hides it without recording an acknowledgement`() = runTest {
        val viewModel = createViewModel()
        integrityRepository.results.emit(medium)

        viewModel.dismissSecurityWarning()

        assertFalse(viewModel.showSecurityWarning.value)
        assertTrue(integrityRepository.acknowledged.isEmpty())
    }

    @Test
    fun `a high or critical warning cannot be dismissed`() = runTest {
        for (level in listOf(DeviceIntegrity.ThreatLevel.HIGH, DeviceIntegrity.ThreatLevel.CRITICAL)) {
            val viewModel = createViewModel()
            integrityRepository.results.emit(medium.copy(threatLevel = level))

            viewModel.dismissSecurityWarning()

            assertTrue("$level warning was dismissed", viewModel.showSecurityWarning.value)
        }
    }

    @Test
    fun `a dismissed warning comes back with the next check the policy still withholds`() = runTest {
        val viewModel = createViewModel()
        integrityRepository.results.emit(medium)
        viewModel.dismissSecurityWarning()

        // The next check finds the same thing: a dismissal is only remembered until then
        integrityRepository.results.emit(medium)

        assertTrue(viewModel.showSecurityWarning.value)
    }

    @Test
    fun `an acknowledged warning stays down on the next check the policy now allows`() = runTest {
        val viewModel = createViewModel()
        integrityRepository.results.emit(medium)
        readWarning()
        viewModel.acknowledgeSecurityRisk(Finding.ROOTED)

        integrityRepository.results.emit(medium)

        assertFalse(viewModel.showSecurityWarning.value)
    }

    @Test
    fun `checking security runs one device integrity check`() {
        val viewModel = createViewModel()

        viewModel.checkSecurity()

        assertEquals(1, integrityRepository.checkCount)
    }

    /**
     * Stands in for the data layer. [isAppUsageAllowed] models the release policy for a medium
     * threat: withheld until every finding of the last result is acknowledged, unless a test sets
     * [usageAllowed] itself.
     */
    private class FakeDeviceIntegrityRepository : DeviceIntegrityRepository {
        val results = MutableSharedFlow<DeviceIntegrity>()
        var usageAllowed = false
        val acknowledged = mutableSetOf<Finding>()
        var checkCount = 0
        private var latest = emptySet<Finding>()

        override fun observeDeviceIntegrity(): Flow<DeviceIntegrity> = results.onEach { latest = it.findings }

        override suspend fun checkDeviceIntegrity() {
            checkCount++
        }

        override fun isAppUsageAllowed(): Boolean = usageAllowed || acknowledged.containsAll(latest)

        override fun acknowledgedFindings(): Set<Finding> = acknowledged

        override fun acknowledgeRisk(finding: Finding) {
            acknowledged += finding
        }
    }
}
