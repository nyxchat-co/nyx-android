package com.nyx.nyxchat.data.security

import android.content.Context
import android.os.Build
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity.Finding
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Checks app integrity to detect tampering, repackaging, and other modifications.
 *
 * This class performs multiple security checks to ensure the app hasn't been:
 * - Repackaged under a different package name
 * - Running in a compromised environment
 *
 * Checks performed:
 * - Package name validation
 * - Debuggable flag detection
 * - Hooking framework detection
 * - Emulator detection
 * - Debugger detection
 *
 * There is no check of the APK's file names: "dispatch" holds "patch", so every build failed it.
 *
 * @property context Application context for accessing package information
 */
@Singleton
class AppIntegrityChecker
@Inject
constructor(
    private val context: Context,
) {
    companion object {
        private const val TAG = "AppIntegrityChecker"

        // Expected package name
        private const val EXPECTED_PACKAGE_NAME = AppConstants.Misc.PACKAGE_NAME

        // The checks whose failure alone shows the warning
        private const val HOOKS = "Hooking Frameworks"
        private const val DEBUGGER = "Debugger Detection"
        private const val DEBUGGABLE = "Debuggable Flag"
        private val WARNING_CHECKS = setOf(HOOKS, DEBUGGER, DEBUGGABLE)
    }

    /**
     * Performs a comprehensive integrity check of the application.
     *
     * Runs all available integrity checks and returns a detailed result
     * including which checks passed/failed and an overall risk assessment.
     *
     * @return [IntegrityCheckResult] containing check details and risk level
     */
    fun checkIntegrity(): IntegrityCheckResult {
        val checks = listOf(
            checkPackageName(),
            checkDebuggable(),
            checkForHooks(),
            checkForEmulator(),
            checkForDebugger(),
        )

        return IntegrityCheckResult(
            isCompromised = checks.any { !it.passed },
            checks = checks,
            riskLevel = calculateRiskLevel(checks),
        )
    }

    /**
     * Verifies that the package name hasn't been changed.
     *
     * Attackers may change the package name when repackaging an app.
     * This check ensures the app is running with its original package name.
     *
     * @return [IntegrityCheck] result for package name verification
     */
    private fun checkPackageName(): IntegrityCheck {
        val currentPackage = context.packageName
        return IntegrityCheck(
            name = "Package Name",
            finding = Finding.APP_CHANGED,
            passed = currentPackage == EXPECTED_PACKAGE_NAME,
            details = "Current: $currentPackage",
        )
    }

    /**
     * Check if app is debuggable
     */
    private fun checkDebuggable(): IntegrityCheck {
        val appInfo = context.applicationInfo
        val isDebuggable = (appInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

        return IntegrityCheck(
            name = DEBUGGABLE,
            finding = Finding.TEST_BUILD,
            passed = !isDebuggable || BuildConfig.DEBUG,
            details = if (isDebuggable) "App is debuggable" else "App is not debuggable",
        )
    }

    /**
     * Check for common hooking frameworks
     */
    private fun checkForHooks(): IntegrityCheck {
        val hookingLibraries =
            listOf(
                "de.robv.android.xposed.XposedBridge",
                "de.robv.android.xposed.XposedHelpers",
                "com.saurik.substrate.MS",
            )

        val detectedHooks = mutableListOf<String>()

        hookingLibraries.forEach { className ->
            try {
                Class.forName(className)
                detectedHooks.add(className)
            } catch (e: ClassNotFoundException) {
                // Class not found, which is good
            }
        }

        val stackTrace = Thread.currentThread().stackTrace
        val suspiciousPackages = listOf("xposed", "substrate", "frida", "hook")

        stackTrace.forEach { element ->
            suspiciousPackages.forEach { suspicious ->
                if (element.className.lowercase().contains(suspicious)) {
                    detectedHooks.add(element.className)
                }
            }
        }

        return IntegrityCheck(
            name = HOOKS,
            finding = Finding.INJECTED_TOOL,
            passed = detectedHooks.isEmpty(),
            details =
            if (detectedHooks.isEmpty()) {
                "No hooks detected"
            } else {
                "Detected: ${detectedHooks.joinToString(", ")}"
            },
        )
    }

    /**
     * Check if running on emulator
     */
    private fun checkForEmulator(): IntegrityCheck {
        val emulatorIndicators = mutableListOf<String>()

        if (Build.FINGERPRINT.contains("generic") ||
            Build.MODEL.contains("google_sdk") ||
            Build.MODEL.contains("Emulator") ||
            Build.MANUFACTURER.contains("Genymotion") ||
            Build.PRODUCT.contains("sdk") ||
            Build.HARDWARE.contains("goldfish") ||
            Build.HARDWARE.contains("ranchu")
        ) {
            emulatorIndicators.add("Build properties")
        }

        val emulatorFiles =
            listOf(
                "/dev/socket/qemud",
                "/dev/qemu_pipe",
                "/system/lib/libc_malloc_debug_qemu.so",
                "/sys/qemu_trace",
                "/system/bin/qemu-props",
            )

        emulatorFiles.forEach { path ->
            if (java.io.File(path).exists()) {
                emulatorIndicators.add("File: $path")
            }
        }

        return IntegrityCheck(
            name = "Emulator Detection",
            finding = Finding.EMULATOR,
            passed = emulatorIndicators.isEmpty() || BuildConfig.DEBUG,
            details =
            if (emulatorIndicators.isEmpty()) {
                "Not running on emulator"
            } else {
                "Emulator indicators: ${emulatorIndicators.joinToString(", ")}"
            },
        )
    }

    /**
     * Check if debugger is attached
     */
    private fun checkForDebugger(): IntegrityCheck {
        val isDebuggerConnected = android.os.Debug.isDebuggerConnected()

        return IntegrityCheck(
            name = DEBUGGER,
            finding = Finding.DEBUGGER,
            passed = !isDebuggerConnected || BuildConfig.DEBUG,
            details = if (isDebuggerConnected) "Debugger is attached" else "No debugger detected",
        )
    }

    /**
     * Calculate risk level based on failed checks. A hooking framework, a debugger or
     * a debuggable build is worth the warning on its own, so any of them is medium by itself.
     */
    internal fun calculateRiskLevel(checks: List<IntegrityCheck>): RiskLevel {
        val failedCritical =
            checks.filter {
                it.name == "Package Name" && !it.passed
            }.size

        val failedTotal = checks.count { !it.passed }
        val instrumented = checks.any { it.name in WARNING_CHECKS && !it.passed }

        return when {
            failedCritical > 0 -> RiskLevel.CRITICAL
            failedTotal >= AppConstants.Security.RiskLevel.HIGH_THRESHOLD -> RiskLevel.HIGH
            instrumented || failedTotal >= AppConstants.Security.RiskLevel.MEDIUM_THRESHOLD -> RiskLevel.MEDIUM
            failedTotal >= AppConstants.Security.RiskLevel.LOW_THRESHOLD -> RiskLevel.LOW
            else -> RiskLevel.NONE
        }
    }

    /**
     * Integrity check result
     */
    data class IntegrityCheckResult(
        val isCompromised: Boolean,
        val checks: List<IntegrityCheck>,
        val riskLevel: RiskLevel,
    )

    /**
     * Individual integrity check
     */
    data class IntegrityCheck(
        val name: String,
        val passed: Boolean,
        val details: String,
        val finding: Finding,
    )

    /**
     * Risk levels
     */
    enum class RiskLevel {
        NONE,
        LOW,
        MEDIUM,
        HIGH,
        CRITICAL,
    }
}
