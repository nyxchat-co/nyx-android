package com.nyx.nyxchat.ui.security

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity.Finding
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity.ThreatLevel
import com.nyx.nyxchat.domain.security.repository.DeviceIntegrityRepository
import com.nyx.nyxchat.domain.security.usecase.ObserveDeviceIntegrityUseCase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Which text the warning opens with for what a check found. */
class SecurityWarningTextTest {
    private val repository: DeviceIntegrityRepository = mock()

    @Test
    fun `the warning tells the most serious finding`() = runTest {
        val blocked = R.string.security_title_phone_blocked to R.string.security_msg_phone_blocked
        val rooted = R.string.security_title_phone_rooted to R.string.security_msg_phone_rooted
        val changed = R.string.security_title_app_changed to R.string.security_msg_app_changed
        val tool = R.string.security_title_injected_tool to R.string.security_msg_injected_tool
        val debugger = R.string.security_title_debugger to R.string.security_msg_debugger
        val testBuild = R.string.security_title_test_build to R.string.security_msg_test_build
        val emulator = R.string.security_title_emulator to R.string.security_msg_emulator

        val cases = listOf(
            Triple(setOf(Finding.ROOTED), ThreatLevel.MEDIUM, rooted),
            Triple(setOf(Finding.ROOTED), ThreatLevel.HIGH, blocked),
            Triple(setOf(Finding.APP_CHANGED), ThreatLevel.CRITICAL, changed),
            Triple(setOf(Finding.INJECTED_TOOL), ThreatLevel.MEDIUM, tool),
            Triple(setOf(Finding.INJECTED_TOOL), ThreatLevel.HIGH, tool),
            Triple(setOf(Finding.DEBUGGER), ThreatLevel.MEDIUM, debugger),
            Triple(setOf(Finding.DEBUGGER), ThreatLevel.HIGH, debugger),
            Triple(setOf(Finding.TEST_BUILD), ThreatLevel.MEDIUM, testBuild),
            Triple(setOf(Finding.TEST_BUILD), ThreatLevel.HIGH, testBuild),
            Triple(setOf(Finding.EMULATOR), ThreatLevel.MEDIUM, emulator),
            Triple(setOf(Finding.EMULATOR), ThreatLevel.HIGH, emulator),
            Triple(setOf(Finding.ROOTED, Finding.APP_CHANGED), ThreatLevel.CRITICAL, blocked),
            Triple(setOf(Finding.INJECTED_TOOL, Finding.ROOTED), ThreatLevel.CRITICAL, blocked),
            Triple(setOf(Finding.INJECTED_TOOL, Finding.APP_CHANGED), ThreatLevel.CRITICAL, changed),
            // High by the number of failed checks, with the package name right
            Triple(setOf(Finding.INJECTED_TOOL, Finding.EMULATOR, Finding.TEST_BUILD), ThreatLevel.HIGH, testBuild),
            Triple(setOf(Finding.DEBUGGER, Finding.TEST_BUILD, Finding.EMULATOR), ThreatLevel.HIGH, testBuild),
            Triple(setOf(Finding.EMULATOR, Finding.DEBUGGER, Finding.INJECTED_TOOL), ThreatLevel.HIGH, tool),
        )

        for ((findings, level, expected) in cases) {
            val integrity = DeviceIntegrity(isSecure = false, threatLevel = level, findings = findings)
            whenever(repository.observeDeviceIntegrity()).thenReturn(flowOf(integrity))

            val first = ObserveDeviceIntegrityUseCase(repository)().first().pendingFindings.first()
            val text = securityWarningText(first, exitOnly = level >= ThreatLevel.HIGH)

            assertEquals("$findings at $level", expected, text.title to text.message)
        }
    }
}
