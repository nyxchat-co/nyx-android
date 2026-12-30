package com.nyx.nyxchat.data.security

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity.Finding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Android holds the signing key of an update, so the check does not compare the signature or the installer, which blocked every release build. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class AppIntegrityCheckerTest {
    @Test
    fun `should check neither the signature nor the installer`() {
        val names = AppIntegrityChecker(ApplicationProvider.getApplicationContext()).checkIntegrity().checks.map { it.name }

        assertFalse(names.contains("App Signature"))
        assertFalse(names.contains("App Installer"))
    }

    @Test
    fun `should report each check as its own finding`() {
        val findings = AppIntegrityChecker(ApplicationProvider.getApplicationContext()).checkIntegrity().checks.associate { it.name to it.finding }

        assertEquals(
            mapOf(
                "Package Name" to Finding.APP_CHANGED,
                "Debuggable Flag" to Finding.TEST_BUILD,
                "Hooking Frameworks" to Finding.INJECTED_TOOL,
                "Emulator Detection" to Finding.EMULATOR,
                "Debugger Detection" to Finding.DEBUGGER,
            ),
            findings,
        )
    }

    @Test
    fun `should not take a class of Android itself for a hooking framework`() {
        Class.forName("com.android.internal.os.ZygoteInit")

        val hooks = AppIntegrityChecker(ApplicationProvider.getApplicationContext()).checkIntegrity().checks.single { it.name == "Hooking Frameworks" }

        assertTrue(hooks.details, hooks.passed)
    }

    @Test
    fun `should warn about a hook, a debugger or a debuggable build alone, and not about an emulator`() {
        val checker = AppIntegrityChecker(ApplicationProvider.getApplicationContext())
        val expected = mapOf(
            "Hooking Frameworks" to AppIntegrityChecker.RiskLevel.MEDIUM,
            "Debugger Detection" to AppIntegrityChecker.RiskLevel.MEDIUM,
            "Debuggable Flag" to AppIntegrityChecker.RiskLevel.MEDIUM,
            "Emulator Detection" to AppIntegrityChecker.RiskLevel.LOW,
        )

        val findings = checker.checkIntegrity().checks.associate { it.name to it.finding }
        val actual = expected.keys.associateWith {
            checker.calculateRiskLevel(listOf(AppIntegrityChecker.IntegrityCheck(it, passed = false, details = "", finding = findings.getValue(it))))
        }

        assertEquals(expected, actual)
    }
}
